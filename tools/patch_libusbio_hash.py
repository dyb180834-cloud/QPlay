#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""给 armeabi-v7a/libusbio.so(ELF32) 补 SysV DT_HASH，让 Android 4.4/5.1 bionic 能 dlopen。

背景：libusbio.so 原为 --hash-style=gnu 构建，只有 .gnu.hash、没有 DT_HASH。
Android 6.0 之前的 bionic 链接器只认 SysV hash（soinfo_elf_lookup），dlopen 直接报
"empty/missing DT_HASH"，4.4/5.1 车机上 USB 有线(AOA)不可用。

做法：在文件末尾追加标准 SysV hash 表（nbucket/nchain/buckets/chains），扩展最后一个
PT_LOAD 覆盖它，把 dynamic 段第一个 DT_NULL 槽改成 DT_HASH。不改任何已有字节。

SysV hash 约定（GNU ld 行为，bionic 依赖它做越界防护）：
  * 空 bucket 填 0（不是 0xFFFFFFFF），chain 链尾填 0；
  * 所有非空名字的符号（含 UND 符号，GNU ld 也收录）按倒序头插进 bucket 链；
  * nchain == .dynsym 符号数。

用法：python tools/patch_libusbio_hash.py <原始 libusbio.so> <输出路径>
脚本自带校验（模拟 bionic soinfo_elf_lookup 遍历全部符号，越界/漏查直接失败）。
"""
import struct
import sys

DT_NULL, DT_HASH, DT_STRTAB, DT_SYMTAB, DT_GNU_HASH = 0, 4, 5, 6, 0x6FFFFEF5
PT_LOAD, PT_DYNAMIC = 1, 2


def elf_hash(name: str) -> int:
    h = 0
    for ch in name.encode('latin1'):
        h = ((h << 4) + ch) & 0xFFFFFFFF
        g = h & 0xF0000000
        if g:
            h ^= g >> 24
        h &= (~g) & 0xFFFFFFFF
    return h


def parse_elf32(data: bytes):
    e_phoff, e_shoff = struct.unpack_from('<II', data, 0x1C)
    e_phentsize, e_phnum = struct.unpack_from('<HH', data, 0x2A)
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from('<HHH', data, 0x2E)
    phdrs = []
    for i in range(e_phnum):
        o = e_phoff + i * e_phentsize
        p_type, p_offset, p_vaddr, p_paddr, p_filesz, p_memsz, p_flags, p_align = \
            struct.unpack_from('<IIIIIIII', data, o)
        phdrs.append(dict(off=o, type=p_type, offset=p_offset, vaddr=p_vaddr,
                          filesz=p_filesz, memsz=p_memsz, flags=p_flags, align=p_align))
    secs = []
    for i in range(e_shnum):
        o = e_shoff + i * e_shentsize
        secs.append(struct.unpack_from('<10I', data, o))
    return phdrs, secs


def section_by_type(secs, stype, want=None):
    for s in secs:
        if s[1] == stype and (want is None or want(s)):
            return s
    return None


def patch(src_path: str, out_path: str):
    data = bytearray(open(src_path, 'rb').read())
    assert data[:4] == b'\x7fELF' and data[4] == 1, 'not an ELF32 file'

    phdrs, secs = parse_elf32(data)
    loads = [p for p in phdrs if p['type'] == PT_LOAD]
    assert loads, 'no PT_LOAD'
    dyn = next(p for p in phdrs if p['type'] == PT_DYNAMIC)

    def v2o(v):
        for p in loads:
            if p['vaddr'] <= v < p['vaddr'] + p['filesz']:
                return p['offset'] + (v - p['vaddr'])
        raise ValueError('vaddr 0x%x not mapped by any PT_LOAD' % v)

    tags, null_slots = {}, []
    for o in range(dyn['offset'], dyn['offset'] + dyn['filesz'], 8):
        tag, val = struct.unpack_from('<II', data, o)
        if tag == DT_NULL:
            null_slots.append(o)
        else:
            tags[tag] = val
    assert DT_SYMTAB in tags and DT_STRTAB in tags and DT_GNU_HASH in tags, 'missing dynamic tags'
    assert DT_HASH not in tags, 'DT_HASH already present'
    assert null_slots, 'no free DT_NULL slot in .dynamic'

    # 符号表：优先用 .dynsym 节头；同时用 GNU hash 独立推算符号数做交叉校验。
    dynsym = section_by_type(secs, 11)  # SHT_DYNSYM
    dynstr = section_by_type(secs, 3)   # SHT_STRTAB（第一个是 .dynstr）
    assert dynsym is not None and dynstr is not None, 'missing .dynsym/.dynstr sections'
    sym_off, sym_size = dynsym[4], dynsym[5]
    str_off = dynstr[4]
    nsym = sym_size // 16

    gnu_off = v2o(tags[DT_GNU_HASH])
    g_buckets, g_symoffset, g_bloom_size, _ = struct.unpack_from('<IIII', data, gnu_off)
    g_buckets_off = gnu_off + 16 + g_bloom_size * 4
    g_chain_off = g_buckets_off + g_buckets * 4
    max_sym = max(struct.unpack_from('<I', data, g_buckets_off + b * 4)[0] for b in range(g_buckets))
    last = max_sym
    while not (struct.unpack_from('<I', data, g_chain_off + (last - g_symoffset) * 4)[0] & 1):
        last = struct.unpack_from('<I', data, g_chain_off + (last - g_symoffset) * 4)[0]
    assert last + 1 == nsym, 'GNU hash symbol count %d != .dynsym %d' % (last + 1, nsym)

    names, shndx, bind = [], [], []
    for i in range(nsym):
        st_name, _st_value, _st_size, st_info, _st_other, st_shndx = \
            struct.unpack_from('<IIIBBH', data, sym_off + i * 16)
        end = data.index(b'\x00', str_off + st_name)
        names.append(bytes(data[str_off + st_name:end]).decode('latin1'))
        shndx.append(st_shndx)
        bind.append(st_info >> 4)

    nbucket = 1
    while nbucket < nsym * 2:
        nbucket <<= 1
    nchain = nsym
    bucket = [0] * nbucket
    chain = [0] * nchain
    # 倒序头插：与 GNU ld 一致；空槽与链尾都是 0（bionic 以 0 作为哨兵）。
    for i in range(nsym - 1, 0, -1):
        if not names[i]:
            continue
        b = elf_hash(names[i]) % nbucket
        chain[i] = bucket[b]
        bucket[b] = i

    hash_bytes = struct.pack('<II', nbucket, nchain)
    hash_bytes += struct.pack('<%dI' % nbucket, *bucket)
    hash_bytes += struct.pack('<%dI' % nchain, *chain)

    # 把 hash 表插在最后一个 PT_LOAD 文件内容之后、文件尾部非装载节（.comment/节头表等）之前。
    # 注意不能直接追加到 EOF：最后一个 PT_LOAD 的 p_filesz 结束处紧跟 .bss（SHT_NOBITS），
    # 文件末尾的节头表等数据若被线性映射进来会覆盖 .bss 的零初始化内容。
    # 因此插入 [bss 大小的零填充 + 4 字节对齐] + hash 表，并整体后移文件尾部的节头/节名表。
    last_load = max(loads, key=lambda p: p['offset'])
    insert_at = last_load['offset'] + last_load['filesz']
    assert last_load['offset'] + last_load['filesz'] <= len(data)
    bss_size = last_load['memsz'] - last_load['filesz']
    hash_vaddr = (last_load['vaddr'] + last_load['memsz'] + 3) & ~3
    zero_block = (hash_vaddr - (last_load['vaddr'] + last_load['filesz']))
    assert zero_block == bss_size + (hash_vaddr - (last_load['vaddr'] + last_load['memsz']))
    shift = zero_block + len(hash_bytes)

    # 节头表后移：更新 e_shoff 与每个节的 sh_offset（NOBITS 除外）。
    e_shoff_old = struct.unpack_from('<I', data, 0x20)[0]
    e_shentsize = struct.unpack_from('<H', data, 0x2E)[0]
    for i in range(len(secs)):
        so = e_shoff_old + i * e_shentsize
        sh_type, sh_offset = secs[i][1], secs[i][4]
        if sh_type != 8 and sh_offset >= insert_at:
            struct.pack_into('<I', data, so + 16, sh_offset + shift)
    struct.pack_into('<I', data, 0x20, e_shoff_old + shift)

    tail = bytes(data[insert_at:])
    data[insert_at:] = b'\x00' * zero_block + hash_bytes + tail
    struct.pack_into('<II', data, last_load['off'] + 16,
                     last_load['filesz'] + shift, last_load['memsz'] + shift)
    struct.pack_into('<II', data, null_slots[0], DT_HASH, hash_vaddr)

    out = bytes(data)
    verify(out, nsym, names, shndx, bind)
    open(out_path, 'wb').write(out)
    print('patched -> %s (%d B, DT_HASH vaddr=0x%x off=0x%x, nbucket=%d, nchain=%d)'
          % (out_path, len(out), hash_vaddr, insert_at + zero_block, nbucket, nchain))


def verify(data: bytes, nsym=None, names=None, shndx=None, bind=None):
    """按 bionic soinfo_elf_lookup 的语义做严格校验。"""
    phdrs, secs = parse_elf32(data)
    loads = [p for p in phdrs if p['type'] == PT_LOAD]
    dyn = next(p for p in phdrs if p['type'] == PT_DYNAMIC)
    tags = {}
    for o in range(dyn['offset'], dyn['offset'] + dyn['filesz'], 8):
        tag, val = struct.unpack_from('<II', data, o)
        if tag == DT_NULL:
            break
        tags[tag] = val
    assert DT_HASH in tags, 'DT_HASH missing'
    assert DT_GNU_HASH in tags, 'DT_GNU_HASH missing'
    if nsym is None:
        dynsym = section_by_type(secs, 11)
        dynstr = section_by_type(secs, 3)
        sym_off, str_off, nsym = dynsym[4], dynstr[4], dynsym[5] // 16
        names, shndx, bind = [], [], []
        for i in range(nsym):
            st_name, _, _, st_info, _, st_shndx = struct.unpack_from('<IIIBBH', data, sym_off + i * 16)
            end = data.index(b'\x00', str_off + st_name)
            names.append(bytes(data[str_off + st_name:end]).decode('latin1'))
            shndx.append(st_shndx)
            bind.append(st_info >> 4)

    # DT_HASH 必须完整落在某个 PT_LOAD 的可读范围内。
    hv = tags[DT_HASH]
    seg = next((p for p in loads if p['vaddr'] <= hv < p['vaddr'] + p['filesz']), None)
    assert seg is not None, 'DT_HASH vaddr 0x%x not in any PT_LOAD' % hv
    ho = seg['offset'] + (hv - seg['vaddr'])
    nbucket, nchain = struct.unpack_from('<II', data, ho)
    assert nchain == nsym, 'nchain %d != dynsym %d' % (nchain, nsym)
    table_end = ho + 8 + 4 * nbucket + 4 * nchain
    assert table_end <= seg['offset'] + seg['filesz'], 'hash table beyond PT_LOAD filesz'
    assert table_end <= seg['offset'] + seg['memsz'], 'hash table beyond PT_LOAD memsz'
    buckets = struct.unpack_from('<%dI' % nbucket, data, ho + 8)
    chains = struct.unpack_from('<%dI' % nchain, data, ho + 8 + 4 * nbucket)
    for i, b in enumerate(buckets):
        assert b < nchain, 'bucket[%d]=%d out of range' % (i, b)
    for i, c in enumerate(chains):
        assert c < nchain, 'chain[%d]=%d out of range' % (i, c)

    def lookup(name):
        n = buckets[elf_hash(name) % nbucket]
        steps = 0
        while n != 0:
            assert n < nchain, 'lookup %s: chain index %d out of range' % (name, n)
            if names[n] == name and shndx[n] != 0 and bind[n] in (1, 2):  # GLOBAL/WEAK defined
                return n
            n = chains[n]
            steps += 1
            assert steps <= nchain, 'lookup %s: chain cycle' % name
        return None

    checked = 0
    for i, n in enumerate(names):
        if not n:
            continue
        got = lookup(n)
        if shndx[i] != 0 and bind[i] in (1, 2):
            assert got == i, 'defined symbol %s not resolvable (got %r, want %d)' % (n, got, i)
        else:
            # 未定义/非导出符号也必须能安全走完整条链（不能越界），且解析不到。
            assert got is None, 'symbol %s unexpectedly resolvable' % n
        checked += 1
    print('verify OK: %d symbols looked up safely (nbucket=%d, nchain=%d, empty_buckets=%d)'
          % (checked, nbucket, nchain, sum(1 for b in buckets if b == 0)))


if __name__ == '__main__':
    if len(sys.argv) == 3 and sys.argv[1] == '--verify':
        verify(open(sys.argv[2], 'rb').read())
    elif len(sys.argv) == 3:
        patch(sys.argv[1], sys.argv[2])
    else:
        sys.exit('usage: patch_libusbio_hash.py <orig libusbio.so> <out.so> | --verify <patched.so>')
