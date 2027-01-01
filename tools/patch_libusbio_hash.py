#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""给 libusbio.so（ELF32 armeabi-v7a / ELF64 arm64-v8a）补 SysV DT_HASH，
让 Android 4.4/5.1（API < 23）的 bionic 链接器能 dlopen。

背景：libusbio.so 原为 --hash-style=gnu 构建，只有 .gnu.hash、没有 DT_HASH。
Android 6.0 之前的 bionic 只认 SysV hash（soinfo_elf_lookup），dlopen 直接报
"empty/missing DT_HASH" —— 4.4/5.1 车机上 USB 有线(AOA)不可用。
2026-12-28 实测 arm64-v8a 版本同样缺 DT_HASH（E01 / Android 5.1 / 64 位进程），
故本脚本同时支持 ELF32 与 ELF64。

做法：在最后一个 PT_LOAD 的文件内容之后插入标准 SysV hash 表
（nbucket/nchain/buckets/chains），扩展该 PT_LOAD 的 p_filesz/p_memsz 覆盖它，
把 dynamic 段第一个 DT_NULL 槽改成 DT_HASH，并后移文件尾部的节头/节名表。
不改任何已有字节。

SysV hash 约定（GNU ld 行为，bionic 依赖它做越界防护）：
  * 空 bucket 填 0（不是 0xFFFFFFFF），chain 链尾填 0；
  * 所有非空名字的符号（含 UND 符号，GNU ld 也收录）按倒序头插进 bucket 链；
  * nchain == .dynsym 符号数。

用法：
  python tools/patch_libusbio_hash.py <原始 libusbio.so> <输出路径>
  python tools/patch_libusbio_hash.py --verify <patched.so>
脚本自带校验（模拟 bionic soinfo_elf_lookup 遍历全部符号，越界/漏查直接失败）。
"""
import struct
import sys

DT_NULL, DT_HASH, DT_STRTAB, DT_SYMTAB, DT_GNU_HASH = 0, 4, 5, 6, 0x6FFFFEF5
PT_LOAD, PT_DYNAMIC = 1, 2
SHT_STRTAB, SHT_DYNSYM, SHT_NOBITS = 3, 11, 8


def elf_hash(name: str) -> int:
    h = 0
    for ch in name.encode('latin1'):
        h = ((h << 4) + ch) & 0xFFFFFFFF
        g = h & 0xF0000000
        if g:
            h ^= g >> 24
        h &= (~g) & 0xFFFFFFFF
    return h


def parse_elf(data: bytes):
    assert data[:4] == b'\x7fELF' and data[4] in (1, 2) and data[5] == 1, \
        'not a little-endian ELF32/ELF64 file'
    is64 = data[4] == 2
    if is64:
        e_phoff, e_shoff = struct.unpack_from('<QQ', data, 0x20)
        e_phentsize, e_phnum, e_shentsize, e_shnum, e_shstrndx = \
            struct.unpack_from('<HHHHH', data, 0x36)
        ph_fmt, ph_size = '<IIQQQQQQ', 56
        dyn_step, dyn_fmt = 16, '<QQ'
        sh_fmt, sh_size = '<IIQQQQIIQQ', 64
        sh_off_idx, e_shoff_off, e_shentsize_off = 4, 0x28, 0x3A
    else:
        e_phoff, e_shoff = struct.unpack_from('<II', data, 0x1C)
        e_phentsize, e_phnum, e_shentsize, e_shnum, e_shstrndx = \
            struct.unpack_from('<HHHHH', data, 0x2A)
        ph_fmt, ph_size = '<IIIIIIII', 32
        dyn_step, dyn_fmt = 8, '<II'
        sh_fmt, sh_size = '<10I', 40
        sh_off_idx, e_shoff_off, e_shentsize_off = 4, 0x20, 0x2E

    phdrs = []
    for i in range(e_phnum):
        o = e_phoff + i * e_phentsize
        vals = struct.unpack_from(ph_fmt, data, o)
        if is64:
            p_type, _flags, offset, vaddr, _paddr, filesz, memsz, align = vals
        else:
            p_type, offset, vaddr, _paddr, filesz, memsz, _flags, align = vals
        phdrs.append(dict(off=o, type=p_type, offset=offset, vaddr=vaddr,
                          filesz=filesz, memsz=memsz, align=align))
    secs = [struct.unpack_from(sh_fmt, data, e_shoff + i * e_shentsize)
            for i in range(e_shnum)]
    return dict(is64=is64, phdrs=phdrs, secs=secs, e_shoff=e_shoff,
                e_shentsize=e_shentsize, e_shoff_off=e_shoff_off,
                e_shentsize_off=e_shentsize_off, dyn_step=dyn_step,
                dyn_fmt=dyn_fmt, sh_off_idx=sh_off_idx, ph_size=ph_size,
                sh_size=sh_size)


def section_by_type(secs, stype):
    for s in secs:
        if s[1] == stype:
            return s
    return None


def dynamic_tags(data: bytes, dyn, step: int, fmt: str, collect_null: bool = False):
    tags, null_slots = {}, []
    for o in range(dyn['offset'], dyn['offset'] + dyn['filesz'], step):
        tag, val = struct.unpack_from(fmt, data, o)
        if tag == DT_NULL:
            null_slots.append(o)
            if not collect_null:
                break
        else:
            tags[tag] = val
    return tags, null_slots


def read_syms(data: bytes, elf, dynsym, str_off: int):
    is64 = elf['is64']
    sym_size = 24 if is64 else 16
    nsym = dynsym[5] // sym_size
    names, shndx, bind = [], [], []
    for i in range(nsym):
        o = dynsym[4] + i * sym_size
        if is64:
            st_name, st_info, _other, st_shndx = struct.unpack_from('<IBBH', data, o)
        else:
            st_name, _v, _s, st_info, _other, st_shndx = struct.unpack_from('<IIIBBH', data, o)
        end = data.index(b'\x00', str_off + st_name)
        names.append(bytes(data[str_off + st_name:end]).decode('latin1'))
        shndx.append(st_shndx)
        bind.append(st_info >> 4)
    return nsym, names, shndx, bind


def gnu_hash_symcount(data: bytes, gnu_off: int, is64: bool, nsym: int) -> int:
    """从 GNU hash 独立推算 .dynsym 符号数，用来交叉校验节头。

    注意 GNU hash 的 bucket 存符号下标、chain 存哈希值（最低位标记链尾），
    链在符号下标上是连续的：从 max(bucket) 起逐个下标递增，直到 chain 的 bit0 为 1。
    bloom 单位是 Elf64_Xword(8B) / Elf32_Word(4B)；bucket/chain 都是 32 位字。
    """
    g_buckets, g_symoffset, g_bloom_size, _ = struct.unpack_from('<IIII', data, gnu_off)
    g_buckets_off = gnu_off + 16 + g_bloom_size * (8 if is64 else 4)
    g_chain_off = g_buckets_off + g_buckets * 4
    max_sym = max(struct.unpack_from('<I', data, g_buckets_off + b * 4)[0]
                  for b in range(g_buckets))
    last = max_sym
    while not (struct.unpack_from('<I', data, g_chain_off + (last - g_symoffset) * 4)[0] & 1):
        last += 1
        assert last < nsym, 'GNU hash chain does not terminate within .dynsym'
    return last + 1


def patch(src_path: str, out_path: str):
    data = bytearray(open(src_path, 'rb').read())
    elf = parse_elf(data)
    phdrs, secs = elf['phdrs'], elf['secs']
    loads = [p for p in phdrs if p['type'] == PT_LOAD]
    assert loads, 'no PT_LOAD'
    dyn = next(p for p in phdrs if p['type'] == PT_DYNAMIC)

    def v2o(v):
        for p in loads:
            if p['vaddr'] <= v < p['vaddr'] + p['filesz']:
                return p['offset'] + (v - p['vaddr'])
        raise ValueError('vaddr 0x%x not mapped by any PT_LOAD' % v)

    tags, null_slots = dynamic_tags(data, dyn, elf['dyn_step'], elf['dyn_fmt'],
                                    collect_null=True)
    assert DT_SYMTAB in tags and DT_STRTAB in tags and DT_GNU_HASH in tags, 'missing dynamic tags'
    assert DT_HASH not in tags, 'DT_HASH already present'
    assert null_slots, 'no free DT_NULL slot in .dynamic'

    # 符号表：优先用 .dynsym 节头；同时用 GNU hash 独立推算符号数做交叉校验。
    dynsym = section_by_type(secs, SHT_DYNSYM)
    dynstr = section_by_type(secs, SHT_STRTAB)
    assert dynsym is not None and dynstr is not None, 'missing .dynsym/.dynstr sections'
    str_off = dynstr[4]
    nsym, names, shndx, bind = read_syms(data, elf, dynsym, str_off)
    gnu_symcount = gnu_hash_symcount(data, v2o(tags[DT_GNU_HASH]), elf['is64'], nsym)
    assert gnu_symcount == nsym, 'GNU hash symbol count %d != .dynsym %d' % (gnu_symcount, nsym)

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
    # 不能直接追加到 EOF：最后一个 PT_LOAD 的 filesz 之后紧跟着 .bss（SHT_NOBITS），
    # 文件末尾的节头表若被线性映射进来会覆盖 .bss 的零初始化内容。
    # 因此先补齐 bss 大小（并对齐 4 字节），再放 hash 表，并整体后移文件尾部的节头/节名表。
    last_load = max(loads, key=lambda p: p['offset'])
    insert_at = last_load['offset'] + last_load['filesz']
    assert insert_at <= len(data)
    bss_size = last_load['memsz'] - last_load['filesz']
    shdr_align = 8 if elf['is64'] else 4
    hash_vaddr = (last_load['vaddr'] + last_load['memsz'] + shdr_align - 1) & ~(shdr_align - 1)
    zero_block = hash_vaddr - (last_load['vaddr'] + last_load['filesz'])
    assert zero_block >= bss_size
    # 插入总字节数必须同时满足 ELF 节头表对齐（ELF64=8）以及所有被后移节的对齐，
    # 否则 e_shoff 变成 4 mod 8 会被 Android linker 判为 invalid shdr offset/size。
    tail_aligns = [shdr_align] + [s[8] for s in secs
                                 if s[1] != SHT_NOBITS and s[4] >= insert_at and s[8]]
    align_lcm = max(tail_aligns)
    shift = (zero_block + len(hash_bytes) + align_lcm - 1) & ~(align_lcm - 1)
    end_pad = shift - zero_block - len(hash_bytes)

    # 节头表后移：更新 e_shoff 与每个节的 sh_offset（NOBITS 除外）。
    # 注意 ELF64 的 sh_offset / e_shoff 都是 8 字节（以前按 4 字节写，把偏移写进了 sh_addr
    # 且 sh_offset 没更新 → Android 10 链接器报 invalid shdr offset/size 直接拒绝 dlopen）。
    e_shoff_old = elf['e_shoff']
    e_shentsize = elf['e_shentsize']
    sh_off_idx = elf['sh_off_idx']
    word = '<Q' if elf['is64'] else '<I'
    # sh_offset 在节头里的字节偏移：ELF64 = 4+4+8+8 = 24；ELF32 = 4+4+4+4 = 16。
    sh_off_field = 24 if elf['is64'] else 16
    for i, s in enumerate(secs):
        so = e_shoff_old + i * e_shentsize
        if s[1] != SHT_NOBITS and s[sh_off_idx] >= insert_at:
            struct.pack_into(word, data, so + sh_off_field, s[sh_off_idx] + shift)
    struct.pack_into(word, data, elf['e_shoff_off'], e_shoff_old + shift)

    tail = bytes(data[insert_at:])
    data[insert_at:] = b'\x00' * zero_block + hash_bytes + b'\x00' * end_pad + tail
    # 扩展最后一个 PT_LOAD：p_filesz 与 p_memsz 同增 shift（原 bss 已补零，无残留 NOBITS）。
    p_filesz_off = 32 if elf['is64'] else 16
    struct.pack_into('<QQ' if elf['is64'] else '<II', data,
                     last_load['off'] + p_filesz_off,
                     last_load['filesz'] + shift, last_load['memsz'] + shift)
    dyn_pair_fmt = '<QQ' if elf['is64'] else '<II'
    struct.pack_into(dyn_pair_fmt, data, null_slots[0],
                     DT_HASH, hash_vaddr)

    out = bytes(data)
    verify(out, nsym, names, shndx, bind)
    open(out_path, 'wb').write(out)
    print('patched -> %s (%d B, %s, DT_HASH vaddr=0x%x off=0x%x, nbucket=%d, nchain=%d)'
          % (out_path, len(out), 'ELF64' if elf['is64'] else 'ELF32',
             hash_vaddr, insert_at + zero_block, nbucket, nchain))


def check_layout(data: bytes, elf):
    """校验 ELF 节头表与节偏移对齐/越界（模拟 Android linker 的 shdr 检查）。"""
    e_shoff, e_shentsize, secs = elf['e_shoff'], elf['e_shentsize'], elf['secs']
    shdr_align = 8 if elf['is64'] else 4
    assert e_shentsize == elf['sh_size'], 'unexpected e_shentsize %d' % e_shentsize
    assert e_shoff % shdr_align == 0, 'e_shoff 0x%x not aligned to %d' % (e_shoff, shdr_align)
    assert e_shoff + len(secs) * e_shentsize <= len(data), 'shdr table beyond EOF'
    for i, s in enumerate(secs):
        align = s[8] or 1
        if s[1] == SHT_NOBITS:
            continue
        assert s[4] + s[5] <= len(data), 'section %d beyond EOF' % i
        assert s[4] % align == 0, 'section %d sh_offset 0x%x unaligned to %d' % (i, s[4], align)


def realign_shdr(path: str):
    """修复已打补丁但 e_shoff 未按 8（ELF64）/4（ELF32）对齐的 so。

    只在节头表前补零填充并改写 ELF 头里的 e_shoff，不改动任何 PT_LOAD 字节、
    也不改动任何节的相对顺序与 sh_offset。
    """
    data = bytearray(open(path, 'rb').read())
    elf = parse_elf(data)
    shdr_align = 8 if elf['is64'] else 4
    e_shoff = elf['e_shoff']
    new_shoff = (e_shoff + shdr_align - 1) & ~(shdr_align - 1)
    pad = new_shoff - e_shoff
    if pad == 0:
        print('shdr already aligned: %s (e_shoff=0x%x)' % (path, e_shoff))
        return
    table_size = len(elf['secs']) * elf['e_shentsize']
    assert e_shoff + table_size == len(data), \
        'section header table is not at EOF (tail=%d)' % (len(data) - (e_shoff + table_size))
    for p_ in elf['phdrs']:
        if p_['type'] == PT_LOAD:
            assert p_['offset'] + p_['filesz'] <= e_shoff, 'PT_LOAD overlaps shdr padding'
    struct.pack_into('<Q' if elf['is64'] else '<I', data, elf['e_shoff_off'], new_shoff)
    out = bytes(data[:e_shoff]) + b'\x00' * pad + bytes(data[e_shoff:])
    verify(out)
    open(path, 'wb').write(out)
    print('realigned shdr: %s e_shoff 0x%x -> 0x%x (+%d B)' % (path, e_shoff, new_shoff, pad))


def verify(data: bytes, nsym=None, names=None, shndx=None, bind=None):
    """按 bionic soinfo_elf_lookup 的语义做严格校验，并检查节头布局合法性。"""
    elf = parse_elf(data)
    phdrs, secs = elf['phdrs'], elf['secs']
    check_layout(data, elf)
    loads = [p for p in phdrs if p['type'] == PT_LOAD]
    dyn = next(p for p in phdrs if p['type'] == PT_DYNAMIC)
    tags, _ = dynamic_tags(data, dyn, elf['dyn_step'], elf['dyn_fmt'])
    assert DT_HASH in tags, 'DT_HASH missing'
    assert DT_GNU_HASH in tags, 'DT_GNU_HASH missing'
    if nsym is None:
        dynsym = section_by_type(secs, SHT_DYNSYM)
        dynstr = section_by_type(secs, SHT_STRTAB)
        nsym, names, shndx, bind = read_syms(data, elf, dynsym, dynstr[4])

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
    elif len(sys.argv) == 3 and sys.argv[1] == '--realign-shdr':
        realign_shdr(sys.argv[2])
    elif len(sys.argv) == 3:
        patch(sys.argv[1], sys.argv[2])
    else:
        sys.exit('usage: patch_libusbio_hash.py <orig libusbio.so> <out.so> | '
                 '--verify <patched.so> | --realign-shdr <patched.so>')
