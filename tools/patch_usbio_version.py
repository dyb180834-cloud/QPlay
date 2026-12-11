#!/usr/bin/env python3
"""
[已废弃 —— 请勿再运行]（2026-12-10 核查，0.6.6/88 已回滚本脚本的改动）

本脚本的前提是错的：__aeabi_memcpy 等 7 个符号是 Android 7.0（API 24）才加入
libc 的（见 AOSP nougat-release libc/libc.map.txt 的 LIBC_N 节点）。Android 6
的 libc 没有符号版本机制、也根本没有这些符号 —— 把版本索引从 LIBC_N 改成
LIBC 救不了 Android 6（GitHub issue #1 依旧崩）。
反而在 Android 7+ 上，libc 只把这些符号定义在 LIBC_N 版本下，按 LIBC 引用会
版本精确匹配失败 → 所有 32 位 Android 7+ 设备启动必崩（GitHub issue #2，
0.6.3/0.6.4 引入的回归；0.6.2 及以前正常）。

Android ≤6 的正确修法：在 SDK dex 的 AOA 初始化处（ShareLinkService.
startAOAConnectManager / UsbNative 加载）捕获 UnsatisfiedLinkError 降级为
纯无线，或重编 so 静态链接 compiler-rt builtins。详见 HANDOFF.md §7。

用法（仅历史参考，不要再对 jniLibs 执行）:
    python tools/patch_usbio_version.py <so-path> [--dry-run]
"""
import struct
import sys
from pathlib import Path

CLASS_ELF32 = 1
CLASS_ELF64 = 2


def cstr(blob: bytes, off: int) -> str:
    end = blob.find(b"\0", off)
    return blob[off:end].decode("utf-8", "replace")


def read_elf(path: Path):
    data = bytearray(path.read_bytes())
    assert data[:4] == b"\x7fELF", "not ELF"
    elf_class = data[4]
    assert elf_class in (CLASS_ELF32, CLASS_ELF64), "bad ELF class"

    if elf_class == CLASS_ELF32:
        e_shoff = struct.unpack_from("<I", data, 32)[0]
        e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", data, 46)
        fmt_section = "<IIIIIIIIII"  # 10 x u32
    else:
        e_shoff = struct.unpack_from("<Q", data, 40)[0]
        e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", data, 58)
        fmt_section = "<IIQQQQIIQQ"  # name,type,flags,addr,offset,size,link,info,align,entsize

    secs = []
    for i in range(e_shnum):
        off = e_shoff + i * e_shentsize
        vals = struct.unpack_from(fmt_section, data, off)
        secs.append(dict(
            name=vals[0], typ=vals[1], offset=vals[4], size=vals[5],
            link=vals[6], entsize=vals[9], index=i, header_off=off,
        ))

    shstr = secs[e_shstrndx]
    shnames = data[shstr["offset"]:shstr["offset"] + shstr["size"]]
    for s in secs:
        s["sname"] = cstr(shnames, s["name"])

    return data, elf_class, secs


def get_verneed_map(data, secs):
    """verneed 索引 -> (文件名, 版本名)"""
    sec = next((s for s in secs if s["sname"] == ".gnu.version_r"), None)
    if sec is None:
        return {}
    vb = data[sec["offset"]:sec["offset"] + sec["size"]]
    strsec = secs[sec["link"]]
    sb = data[strsec["offset"]:strsec["offset"] + strsec["size"]]
    result = {}
    off = 0
    while off < len(vb):
        vn_version, vn_cnt, vn_file, vn_aux, vn_next = struct.unpack_from("<HHIII", vb, off)
        ao = off + vn_aux
        for _ in range(vn_cnt):
            vna_hash, vna_flags, vna_other, vna_name, vna_next = struct.unpack_from("<IHHII", vb, ao)
            result[vna_other & 0x7fff] = (cstr(sb, vn_file), cstr(sb, vna_name))
            if vna_next == 0:
                break
            ao += vna_next
        if vn_next == 0:
            break
        off += vn_next
    return result


def patch(path: Path, dry_run=False) -> bool:
    data, elf_class, secs = read_elf(path)
    verneed = get_verneed_map(data, secs)
    versym = next((s for s in secs if s["sname"] == ".gnu.version"), None)
    if versym is None:
        print(f"  {path.name}: no .gnu.version, skip")
        return False

    # 找 libc.so 的 LIBC_N 与 LIBC 索引
    libc_n_idx = None
    libc_idx = None
    for idx, (file, ver) in verneed.items():
        if file != "libc.so":
            continue
        if ver == "LIBC_N":
            libc_n_idx = idx
        elif ver == "LIBC" and libc_idx is None:
            libc_idx = idx
    if libc_n_idx is None or libc_idx is None:
        print(f"  {path.name}: LIBC_N idx={libc_n_idx} LIBC idx={libc_idx}, nothing to do")
        return False

    dynsym = next((s for s in secs if s["sname"] == ".dynsym"), None)
    strsec = secs[dynsym["link"]]
    sb = data[strsec["offset"]:strsec["offset"] + strsec["size"]]
    n = versym["size"] // 2
    patched = []

    for i in range(n):
        vo = versym["offset"] + i * 2
        raw = struct.unpack_from("<H", data, vo)[0]
        idx = raw & 0x7fff
        hidden = raw & 0x8000
        if idx != libc_n_idx:
            continue
        # 符号名
        so = dynsym["offset"] + i * dynsym["entsize"]
        st_name = struct.unpack_from("<I", data, so)[0]
        name = cstr(sb, st_name)
        patched.append(name)
        if not dry_run:
            struct.pack_into("<H", data, vo, libc_idx | hidden)

    print(f"  {path.name}: ELF{64 if elf_class == CLASS_ELF64 else 32}, "
          f"LIBC_N={libc_n_idx} -> LIBC={libc_idx}, symbols: {', '.join(patched) or '(none)'}")
    if patched and not dry_run:
        path.write_bytes(data)
        print(f"    patched -> {path}")
    return bool(patched)


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    dry_run = "--dry-run" in sys.argv
    if not args:
        print(__doc__)
        sys.exit(1)
    for p in args:
        path = Path(p)
        if not path.exists():
            print(f"  MISSING: {path}")
            continue
        patch(path, dry_run)


if __name__ == "__main__":
    main()
