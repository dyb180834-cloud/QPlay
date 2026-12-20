#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 libqatfork.so —— 给 Android 5.x（API<23）车机用的 __register_atfork no-op shim。

背景：ICCOA SDK 的 libovmsink.so / libusbio.so 都 import __register_atfork
（bionic API 23 才有），Android 5.x 上 dlopen 必然失败，SDK init 整个被跳过。
本脚本手工构造一个极小的 ELF 共享库，导出 GLOBAL 函数 __register_atfork
（mov r0,#0; bx lr —— 直接返回 0，不注册任何 fork 处理器）。App 在
SDK_INT < 23 时先 System.loadLibrary("qatfork")，之后 SDK 加载原生库时这条
未定义符号就解析到 shim 上 —— 车机进程不会 fork，no-op 无副作用。

无 NDK 环境也能跑：纯 Python 拼 ELF（段头 + 动态段 + dynsym + sysv hash），
dlopen 不依赖节头。生成后自检一遍结构。
"""
import struct, sys
from pathlib import Path

SYM_NAME = b"__register_atfork\x00"   # 含前导 \0 共 18+1? 见下
STR_TAB = b"\x00" + b"__register_atfork" + b"\x00"   # 1 + 16 + 1 = 18 字节
STRSZ = len(STR_TAB)


def build_elf(is64: bool) -> bytes:
    if is64:
        # ---- 布局常量（64 位）----
        ehsize, phentsize = 64, 56
        text_code = bytes.fromhex("000080D2") + bytes.fromhex("C0035FD6")  # mov w0,#0; ret
        eh = b""
        eh += b"\x7fELF\x02\x01\x01\x00" + b"\x00" * 8
        eh += struct.pack("<HHIQQQIHHHHHH", 3, 183, 1, 0, 64, 0, 0, 64, 56, 3, 0, 0, 0)
        phnum_off = 64
        body_off = 64 + 3 * 56                      # 0xE8
        sym_off = body_off
        str_off = sym_off + 2 * 24
        hash_off = str_off + STRSZ
        text_off = hash_off + 20                    # nbucket+nchain+bucket+chain = 4+4+4+8
        dyn_off = text_off + len(text_code)
        total = dyn_off + 6 * 16
        sym_ent = struct.pack("<IBBHQQ", 1, 0x12, 0, 0xFFF1, text_off, len(text_code))
        sym_ent0 = struct.pack("<IBBHQQ", 0, 0, 0, 0, 0, 0)
        dyn = b"".join(struct.pack("<QQ", tag, val) for tag, val in [
            (4, hash_off), (5, str_off), (6, sym_off), (10, STRSZ), (11, 16), (0, 0)])
    else:
        # ---- 布局常量（32 位 ARM）----
        ehsize, phentsize = 52, 32
        text_code = bytes.fromhex("0000A0E3") + bytes.fromhex("1EFF2FE1")  # mov r0,#0; bx lr
        eh = b""
        eh += b"\x7fELF\x01\x01\x01\x00" + b"\x00" * 8
        eh += struct.pack("<HHIIIIIHHHHHH", 3, 40, 1, 0, 52, 0, 0x05000002,
                          52, 32, 3, 0, 0, 0)
        body_off = 52 + 3 * 32                      # 0x94
        sym_off = body_off
        str_off = sym_off + 2 * 16
        hash_off = str_off + STRSZ
        text_off = hash_off + 20
        dyn_off = text_off + len(text_code)
        total = dyn_off + 6 * 8
        sym_ent = struct.pack("<IIIBBH", 1, text_off, len(text_code), 0x12, 0, 0xFFF1)
        sym_ent0 = struct.pack("<IIIBBH", 0, 0, 0, 0, 0, 0)
        dyn = b"".join(struct.pack("<II", tag, val) for tag, val in [
            (4, hash_off), (5, str_off), (6, sym_off), (10, STRSZ), (11, 16), (0, 0)])

    # sysv hash：1 个桶，符号 1（__register_atfork）从桶 0 起，链尾 0xFFFFFFFF
    hashtab = struct.pack("<II", 1, 2) + struct.pack("<I", 1) + struct.pack("<II", 0xFFFFFFFF, 0xFFFFFFFF)

    # phdr 字段顺序按 ELF 规范：p_type,p_flags,p_offset,p_vaddr,p_paddr,p_filesz,p_memsz,p_align
    def phdr2(ptype, off, vaddr, size, flags, align):
        if is64:
            return struct.pack("<IIQQQQQQ", ptype, flags, off, vaddr, vaddr, size, size, align)
        return struct.pack("<IIIIIIII", ptype, flags, off, vaddr, vaddr, size, size, align)

    phdrs = b""
    phdrs += phdr2(1, 0, 0, total, 0x7, 0x1000)          # PT_LOAD RWX 覆盖全文件
    phdrs += phdr2(2, dyn_off, dyn_off, len(dyn), 0x6, 0x8)  # PT_DYNAMIC
    phdrs += phdr2(0x6474E551, 0, 0, 0, 0x6, 0x10)       # PT_GNU_STACK RW

    out = eh + phdrs
    assert len(out) == body_off, (len(out), body_off)
    out += sym_ent0 + sym_ent
    assert len(out) == str_off
    out += STR_TAB
    assert len(out) == hash_off
    out += hashtab
    assert len(out) == text_off
    out += text_code
    assert len(out) == dyn_off
    out += dyn
    assert len(out) == total
    return out


def verify(blob: bytes, is64: bool) -> None:
    assert blob[:4] == b"\x7fELF"
    assert blob[4] == (2 if is64 else 1)
    if is64:
        e_phoff = struct.unpack_from("<Q", blob, 0x20)[0]
        e_phentsize, e_phnum = struct.unpack_from("<HH", blob, 0x36)
        fmt = "<IIQQQQQQ"
    else:
        e_phoff = struct.unpack_from("<I", blob, 0x1C)[0]
        e_phentsize, e_phnum = struct.unpack_from("<HH", blob, 0x2A)
        fmt = "<IIIIIIII"
    secs = []
    for i in range(e_phnum):
        v = struct.unpack_from(fmt, blob, e_phoff + i * e_phentsize)
        secs.append(dict(type=v[0], flags=v[1], off=v[2], va=v[3], fsz=v[5]))
    dyn = next(s for s in secs if s["type"] == 2)
    tags = {}
    es = 16 if is64 else 8
    for i in range(dyn["fsz"] // es):
        if is64:
            tag, val = struct.unpack_from("<QQ", blob, dyn["off"] + i * es)
        else:
            tag, val = struct.unpack_from("<II", blob, dyn["off"] + i * es)
        if tag == 0:
            break
        tags[tag] = val
    assert 4 in tags and 5 in tags and 6 in tags and 10 in tags, tags  # HASH/STRTAB/SYMTAB/STRSZ
    symtab, strtab, hash_off = tags[6], tags[5], tags[4]
    ent = 24 if is64 else 16
    st_name, = struct.unpack_from("<I", blob, symtab + ent)   # 符号 1
    if is64:
        st_info, st_shndx = struct.unpack_from("<BH", blob, symtab + ent + 4)
    else:
        st_name_v, st_val, st_size, st_info, st_other, st_shndx = struct.unpack_from("<IIIBBH", blob, symtab + ent)
    name = blob[strtab + st_name:blob.index(b"\x00", strtab + st_name)].decode()
    assert name == "__register_atfork", name
    nbucket, nchain = struct.unpack_from("<II", blob, hash_off)
    bucket = struct.unpack_from("<I", blob, hash_off + 8)[0]
    chain = struct.unpack_from("<I", blob, hash_off + 12)[0]
    assert (nbucket, nchain, bucket, chain) == (1, 2, 1, 0xFFFFFFFF), (nbucket, nchain, bucket, chain)
    print(f"  OK: dynsym[1]={name}, 动态段齐全, hash 链可查")


def main():
    targets = [
        (Path(sys.argv[1]) / "armeabi-v7a" / "libqatfork.so", False),
        (Path(sys.argv[1]) / "arm64-v8a" / "libqatfork.so", True),
    ]
    for path, is64 in targets:
        path.parent.mkdir(parents=True, exist_ok=True)
        blob = build_elf(is64)
        verify(blob, is64)
        path.write_bytes(blob)
        print(f"written: {path} ({len(blob)} B)")


if __name__ == "__main__":
    main()
