#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""解除 32/64 位 ICCOA .so 对 `LIBC_N` 的符号版本绑定，让同一份 so 兼容 4.4 ~ Android 16。

背景（0.6.3 的历史教训，见 source/CHANGELOG-zh.md 与 android/ndk#126）：
  * `__aeabi_memcpy` / `__aeabi_memmove` / `__aeabi_memclr` / `__gnu_Unwind_Find_exidx`
    等符号在 Android 7.0+ (API>=24) 的 libc.so 里只以 `LIBC_N` 版本节点导出；
  * Android 6.0 (API 23) 的 libc 只有 `LIBC` 节点、4.4/5.1 更是无版本或缺少部分符号，
    凡把 undefined 符号钉在 `LIBC_N` 上的 so 都会 dlopen 失败：
    `cannot locate symbol "__aeabi_memcpy"`；
  * 0.6.3 曾把这 7 个符号的版本索引直接改成 `LIBC`，结果 Android 7.0+ 上失败
    （这些符号在 24+ 仅以 LIBC_N 导出），于是 0.6.7 回滚。
  也就是说「把 LIBC_N 换成 LIBC」在老/新系统之间是互斥的。

正确做法（本脚本）：不是改成另一个版本节点，而是**去掉版本绑定**，让引用变成未版本化的
undefined 符号（versym = VER_NDX_GLOBAL = 1），并从 DT_VERNEED 移除 `LIBC_N` 项。
这与用 `APP_PLATFORM=android-23` 重新编译产物等价（见 NDK issue #126）：
bionic 对未版本化的 undefined 符号按名字解析，不限定 libc 的版本节点：
  * API<=23 的 libc 以无版本 / LIBC 导出 -> 命中；
  * API>=24 的 libc 以 LIBC_N 导出 -> 同样命中。
因此 4.4 / 5.1 / 6.0 / 7.0 / 7.1 / 8+ **共用一份 so，不互斥**。

只改 `.gnu.version` 的若干 uint16 与 `.gnu.version_r` 的数十字节，不改 dynsym / hash，
因此 SysV DT_HASH 与 GNU hash 均保持原样有效。

用法：
  python tools/patch_libusbio_verneed.py <so>          # 原地修补并校验
  python tools/patch_libusbio_verneed.py --verify <so> # 只校验不修改
"""
import struct
import sys

PT_LOAD, PT_DYNAMIC = 1, 2
DT_NULL, DT_HASH, DT_STRTAB, DT_SYMTAB = 0, 4, 5, 6
DT_VERSYM, DT_VERNEED, DT_VERNEEDNUM = 0x6FFFFFF0, 0x6FFFFFFE, 0x6FFFFFFF
VER_NDX_GLOBAL = 1


def parse(data):
    is64 = data[4] == 2
    assert data[:4] == b'\x7fELF' and data[4] in (1, 2), 'not an ELF file'
    if is64:
        e_phoff = struct.unpack_from('<Q', data, 0x20)[0]
        e_phentsize, e_phnum = struct.unpack_from('<HH', data, 0x36)
    else:
        e_phoff = struct.unpack_from('<I', data, 0x1C)[0]
        e_phentsize, e_phnum = struct.unpack_from('<HH', data, 0x2A)
    loads, dyn = [], None
    for i in range(e_phnum):
        o = e_phoff + i * e_phentsize
        if is64:
            p_type, _flags, p_offset, p_vaddr, _pa, p_filesz, p_memsz, _al = \
                struct.unpack_from('<IIQQQQQQ', data, o)
        else:
            p_type, p_offset, p_vaddr, _pa, p_filesz, p_memsz, _fl, _al = \
                struct.unpack_from('<8I', data, o)
        if p_type == PT_LOAD:
            loads.append((p_offset, p_vaddr, p_filesz, p_memsz))
        elif p_type == PT_DYNAMIC:
            dyn = (p_offset, p_filesz)
    assert loads and dyn is not None, 'missing PT_LOAD/PT_DYNAMIC'

    def v2o(v):
        for off, va, filesz, _memsz in loads:
            if va <= v < va + filesz:
                return off + (v - va)
        raise ValueError('vaddr 0x%x not in any PT_LOAD' % v)

    tags = {}
    for o in range(dyn[0], dyn[0] + dyn[1], 16 if is64 else 8):
        tag, val = struct.unpack_from('<QQ' if is64 else '<II', data, o)
        if tag == DT_NULL:
            break
        tags[tag] = val
    return is64, v2o, tags


def symbol_count(data, is64, v2o, tags):
    if DT_HASH in tags:
        return struct.unpack_from('<II', data, v2o(tags[DT_HASH]))[1]
    # 无 SysV hash 时从 .dynsym 节头读符号数
    e_shoff = struct.unpack_from('<Q' if is64 else '<I', data, 0x28 if is64 else 0x20)[0]
    e_shentsize, e_shnum = struct.unpack_from('<HH', data, 0x3A if is64 else 0x2E)
    esz = 24 if is64 else 16
    for i in range(e_shnum):
        s = struct.unpack_from('<IIQQQQIIQQ' if is64 else '<10I',
                               data, e_shoff + i * e_shentsize)
        if s[1] == 11:  # SHT_DYNSYM
            return s[5] // esz
    raise ValueError('cannot determine dynsym count')


def shndx_of(data, is64, sym_off, i):
    if is64:
        return struct.unpack_from('<H', data, sym_off + i * 24 + 6)[0]
    return struct.unpack_from('<H', data, sym_off + i * 16 + 14)[0]


def verneed_tables(data, v2o, tags):
    """返回 (verneed 表信息, versym 偏移, 版本名->索引映射)。"""
    str_off = v2o(tags[DT_STRTAB])
    def s(off):
        end = data.index(b'\x00', str_off + off)
        return bytes(data[str_off + off:end]).decode('latin1')

    entries = []
    idx_to_name = {}
    if DT_VERNEED in tags:
        o = v2o(tags[DT_VERNEED])
        remaining = tags.get(DT_VERNEEDNUM, 0)
        while remaining > 0:
            remaining -= 1
            _ver, cnt, file_off, aux_off, next_off = struct.unpack_from('<HHIII', data, o)
            file_name = s(file_off)
            aux = []
            a = o + aux_off
            for _ in range(cnt):
                _hash, _flags, other, name_off, aux_next = struct.unpack_from('<IHHII', data, a)
                aux.append(dict(off=a, idx=other, name=s(name_off), next=aux_next))
                idx_to_name[other] = (file_name, s(name_off))
                if aux_next == 0:
                    break
                a += aux_next
            entries.append(dict(off=o, file=file_name, cnt=cnt, aux=aux, next=next_off))
            if next_off == 0:
                break
            o += next_off
    vs_off = v2o(tags[DT_VERSYM]) if DT_VERSYM in tags else None
    return entries, vs_off, idx_to_name


def inspect(data):
    is64, v2o, tags = parse(data)
    entries, vs_off, idx_to_name = verneed_tables(data, v2o, tags)
    str_off = v2o(tags[DT_STRTAB])
    sym_off = v2o(tags[DT_SYMTAB])
    nsym = symbol_count(data, is64, v2o, tags)
    bound = []
    for i in range(nsym):
        st_name = struct.unpack_from('<I', data, sym_off + i * (24 if is64 else 16))[0]
        v = struct.unpack_from('<H', data, vs_off + i * 2)[0] if vs_off else 0
        idx = v & 0x7FFF
        if shndx_of(data, is64, sym_off, i) == 0 and idx in idx_to_name \
                and idx_to_name[idx][1] == 'LIBC_N':
            end = data.index(b'\x00', str_off + st_name)
            bound.append((i, bytes(data[str_off + st_name:end]).decode('latin1'), v))
    return entries, vs_off, idx_to_name, bound, nsym


def verify(data):
    is64, v2o, tags = parse(data)
    entries, vs_off, idx_to_name, bound, nsym = inspect(data)
    assert vs_off is not None, 'DT_VERSYM missing'
    assert not bound, 'still has undefined symbols bound to LIBC_N: %s' % bound
    for lib, ver in idx_to_name.values():
        assert ver != 'LIBC_N', 'DT_VERNEED still requires LIBC_N'
    sym_off = v2o(tags[DT_SYMTAB])
    for i in range(nsym):
        if shndx_of(data, is64, sym_off, i) == 0:
            idx = struct.unpack_from('<H', data, vs_off + i * 2)[0] & 0x7FFF
            assert idx in (0, 1) or idx in idx_to_name, \
                'undefined symbol #%d references missing version index %d' % (i, idx)
    for e in entries:
        assert not e['aux'] or e['aux'][-1]['next'] == 0, 'aux chain not terminated'
    return entries, nsym


def patch(path):
    data = bytearray(open(path, 'rb').read())
    entries, vs_off, idx_to_name, bound, nsym = inspect(bytes(data))
    assert vs_off is not None, 'DT_VERSYM missing'
    libc_n_idx = next((idx for idx, (lib, ver) in idx_to_name.items()
                       if lib == 'libc.so' and ver == 'LIBC_N'), None)
    assert libc_n_idx is not None, 'no LIBC_N verneed found (already patched?)'
    assert bound, 'no undefined symbols bound to LIBC_N'

    # 1) 所有钉在 LIBC_N 上的 undefined 符号改成未版本化（VER_NDX_GLOBAL=1），保留隐藏位
    for i, name, v in bound:
        hidden = v & 0x8000
        struct.pack_into('<H', data, vs_off + i * 2, hidden | VER_NDX_GLOBAL)

    # 2) 从 libc.so 的 Verneed 里摘掉 LIBC_N 项，重排 aux 链（保留项在内存中连续，无需搬移）
    libc_entry = next(e for e in entries if e['file'] == 'libc.so')
    aux_all = libc_entry['aux']
    kept = [a for a in aux_all if a['idx'] != libc_n_idx]
    dropped = [a for a in aux_all if a['idx'] == libc_n_idx]
    assert kept and dropped and all(a['next'] == 16 for a in aux_all[:-1]) \
        and aux_all[-1]['next'] == 0, 'unexpected libc.so verneed aux chain'
    struct.pack_into('<H', data, libc_entry['off'] + 2, len(kept))          # vn_cnt
    struct.pack_into('<I', data, libc_entry['off'] + 8, kept[0]['off'] - libc_entry['off'])   # vn_aux
    for i, a in enumerate(kept):
        struct.pack_into('<I', data, a['off'] + 12, 16 if i < len(kept) - 1 else 0)
    for a in dropped:
        data[a['off']:a['off'] + 16] = b'\x00' * 16

    out = bytes(data)
    e, _n = verify(out)
    open(path, 'wb').write(out)
    print('patched %s: %d symbols unversioned, %d verneed entries now -> %d B'
          % (path, len(bound), len(e), len(out)))
    for i, name, _v in bound:
        print('  #%d %s -> VER_NDX_GLOBAL' % (i, name))


if __name__ == '__main__':
    if len(sys.argv) == 3 and sys.argv[1] == '--verify':
        e, n = verify(open(sys.argv[2], 'rb').read())
        print('verify OK: %d symbols, verneed=%s' % (n, [x['file'] for x in e]))
    elif len(sys.argv) == 2:
        patch(sys.argv[1])
    else:
        sys.exit('usage: patch_libusbio_verneed.py <so> | --verify <so>')
