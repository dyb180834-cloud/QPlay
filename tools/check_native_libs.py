#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""QPlay 原生库 ELF 体检（发布前防回归）。

校验 jniLibs 或 APK 内 lib/*/*.so 的加载关键不变量，专门拦 0.9.4/0.9.7 那类手工改 ELF 的事故：
  * 程序头 PT_LOAD 满足 p_offset % p_align == p_vaddr % p_align，p_align 为 2 的幂；
  * arm64-v8a 的库 p_align >= 0x4000（Android 15+ 16KB 页要求）；
  * 动态表（DT_STRTAB/SYMTAB/HASH/GNU_HASH/NEEDED）地址都落在某个 PT_LOAD 内；
  * DT_NEEDED 字符串非空且可打印（手工重排段后动态表指针没修会变成空串）；
  * SysV DT_HASH 合法：bucket/chain 均 < nchain，空槽与链尾为 0，按 bionic
    soinfo_elf_lookup 语义遍历 .dynsym 全部符号不越界、已定义符号可查到自身；
  * 节头表可读（e_shoff 在文件内、节名表有效），避免 readelf/工具报错。

用法：
  python tools/check_native_libs.py source/app/src/main/jniLibs
  python tools/check_native_libs.py QPlay-0.9.8-debug.apk
"""
import os
import struct
import sys
import zipfile

PT_LOAD, PT_DYNAMIC = 1, 2
DT_NULL, DT_NEEDED, DT_HASH, DT_STRTAB, DT_SYMTAB, DT_GNU_HASH = 0, 1, 4, 5, 6, 0x6FFFFEF5
DT_VERSYM, DT_VERDEF, DT_VERDEFNUM, DT_VERNEED, DT_VERNEEDNUM = (
    0x6FFFFFF0, 0x6FFFFFFC, 0x6FFFFFFD, 0x6FFFFFFE, 0x6FFFFFFF
)


def elf_hash(name: str) -> int:
    h = 0
    for ch in name.encode('latin1'):
        h = ((h << 4) + ch) & 0xFFFFFFFF
        g = h & 0xF0000000
        if g:
            h ^= g >> 24
        h &= (~g) & 0xFFFFFFFF
    return h


def check_elf(path: str, data: bytes, expect_arm64: bool):
    is64 = data[4] == 2
    endian = data[5]
    assert endian == 1, 'not little-endian'
    if is64:
        e_phoff = struct.unpack_from('<Q', data, 0x20)[0]
        e_shoff = struct.unpack_from('<Q', data, 0x28)[0]
        e_phentsize, e_phnum, e_shentsize, e_shnum, e_shstrndx = struct.unpack_from('<HHHHH', data, 0x36)
    else:
        e_phoff, e_shoff = struct.unpack_from('<II', data, 0x1C)
        e_phentsize, e_phnum, e_shentsize, e_shnum, e_shstrndx = struct.unpack_from('<HHHHH', data, 0x2A)
    assert e_phoff + e_phentsize * e_phnum <= len(data), 'program headers beyond EOF'
    loads, dyn = [], None
    for i in range(e_phnum):
        o = e_phoff + i * e_phentsize
        if is64:
            p_type, p_flags, p_offset, p_vaddr, p_paddr, p_filesz, p_memsz, p_align = \
                struct.unpack_from('<IIQQQQQQ', data, o)
        else:
            p_type, p_offset, p_vaddr, p_paddr, p_filesz, p_memsz, p_flags, p_align = \
                struct.unpack_from('<8I', data, o)
        if p_type == PT_LOAD:
            loads.append((p_offset, p_vaddr, p_filesz, p_memsz, p_align))
        elif p_type == PT_DYNAMIC:
            dyn = (p_offset, p_filesz)
    assert loads, 'no PT_LOAD'
    for p_offset, p_vaddr, p_filesz, p_memsz, p_align in loads:
        assert p_align > 0 and (p_align & (p_align - 1)) == 0, 'p_align not power of two'
        assert p_offset % p_align == p_vaddr % p_align, \
            'PT_LOAD congruence violated (off=0x%x va=0x%x align=0x%x)' % (p_offset, p_vaddr, p_align)
        assert p_offset + p_filesz <= len(data), 'PT_LOAD beyond EOF'
        assert p_filesz <= p_memsz, 'filesz > memsz'
        if expect_arm64:
            assert p_align >= 0x4000, 'arm64 PT_LOAD p_align=0x%x < 16KB' % p_align
    assert dyn is not None, 'no PT_DYNAMIC'

    def v2o(v):
        for p_offset, p_vaddr, p_filesz, p_memsz, _ in loads:
            if p_vaddr <= v < p_vaddr + p_filesz:
                return p_offset + (v - p_vaddr)
        raise AssertionError('vaddr 0x%x not in any PT_LOAD filesz' % v)

    tags, needed = {}, []
    for o in range(dyn[0], dyn[0] + dyn[1], 16 if is64 else 8):
        if is64:
            tag, val = struct.unpack_from('<QQ', data, o)
        else:
            tag, val = struct.unpack_from('<II', data, o)
        if tag == DT_NULL:
            break
        if tag == DT_NEEDED:
            needed.append(val)
        else:
            tags[tag] = val
    assert DT_STRTAB in tags and DT_SYMTAB in tags, 'missing DT_STRTAB/DT_SYMTAB'
    str_off = v2o(tags[DT_STRTAB])
    sym_off = v2o(tags[DT_SYMTAB])
    for off in needed:
        s = str_off + off
        end = data.find(b'\x00', s)
        name = data[s:end].decode('latin1')
        assert name and all(0x20 <= ord(c) < 0x7F for c in name), 'bad DT_NEEDED string at %d' % off

    # 节头表（.dynsym/.dynstr 符号名来源；没有节头则跳过名字级校验）
    names, shndx, bind = None, None, None
    if e_shoff and e_shnum:
        assert e_shoff + e_shentsize * e_shnum <= len(data), 'section headers beyond EOF'
        secs = []
        for i in range(e_shnum):
            o = e_shoff + i * e_shentsize
            if is64:
                secs.append(struct.unpack_from('<IIQQQQIIQQ', data, o))
            else:
                secs.append(struct.unpack_from('<10I', data, o))
        if e_shstrndx < len(secs):
            shstr = secs[e_shstrndx]
            assert shstr[4] + shstr[5] <= len(data), 'shstrtab beyond EOF'
            shstr_bytes = data[shstr[4]:shstr[4] + shstr[5]]
            # 0.9.13 回归：ELF64 补 DT_HASH 时把 sh_offset 写进了 sh_addr（且 4 字节写），
            # 节头表虽在文件内，Android 10 链接器仍报 invalid shdr offset/size 拒绝加载。
            # 这里校验节名表可解出合法名字、非 NOBITS 节都在文件内、非 ALLOC 节 sh_addr==0。
            SHF_ALLOC = 0x2
            for i, s in enumerate(secs[1:], start=1):
                so, sz = s[4], s[5]
                if s[1] != 8:  # non-NOBITS
                    assert so + sz <= len(data), 'section %d beyond EOF' % i
                if s[0] >= len(shstr_bytes):
                    raise AssertionError('section %d sh_name=%d outside .shstrtab' % (i, s[0]))
                end = shstr_bytes.find(b'\x00', s[0])
                assert end > s[0], 'section %d name not NUL-terminated' % i
                nm = shstr_bytes[s[0]:end]
                assert nm and all(0x20 <= c < 0x7F for c in nm), 'section %d has bad name %r' % (i, nm)
                if i == e_shstrndx:
                    assert nm == b'.shstrtab', 'shstrndx section name is %r' % nm
                if (s[2] & SHF_ALLOC) == 0 and s[3] != 0 and s[1] != 8:
                    raise AssertionError('non-alloc section %r has sh_addr=0x%x' % (nm, s[3]))
        dynsym = next((s for s in secs if s[1] == 11), None)  # SHT_DYNSYM
        if dynsym is not None:
            nsym = dynsym[5] // (24 if is64 else 16)
            names, shndx, bind = [], [], []
            for i in range(nsym):
                o = dynsym[4] + i * (24 if is64 else 16)
                if is64:
                    st_name, st_info, _o, st_shndx = struct.unpack_from('<IBBH', data, o)
                else:
                    st_name, _v, _s, st_info, _o, st_shndx = struct.unpack_from('<IIIBBH', data, o)
                s = str_off + st_name
                end = data.find(b'\x00', s)
                names.append(data[s:end].decode('latin1'))
                shndx.append(st_shndx)
                bind.append(st_info >> 4)

    if DT_HASH in tags:
        ho = v2o(tags[DT_HASH])
        nbucket, nchain = struct.unpack_from('<II', data, ho)
        assert nbucket > 0 and nchain > 0, 'empty DT_HASH'
        if names is not None:
            assert nchain == len(names), 'DT_HASH nchain %d != dynsym %d' % (nchain, len(names))
        buckets = struct.unpack_from('<%dI' % nbucket, data, ho + 8)
        chains = struct.unpack_from('<%dI' % nchain, data, ho + 8 + 4 * nbucket)
        for i, b in enumerate(buckets):
            assert b < nchain, 'bucket[%d]=0x%x out of range' % (i, b)
        for i, c in enumerate(chains):
            assert c < nchain, 'chain[%d]=0x%x out of range' % (i, c)
        # hash 表必须整体落在映射内
        seg = next((p for p in loads if p[1] <= tags[DT_HASH] < p[1] + p[3]), None)
        assert seg is not None, 'DT_HASH outside PT_LOAD memsz'
        assert ho + 8 + 4 * nbucket + 4 * nchain <= seg[0] + seg[2], 'DT_HASH table truncated by p_filesz'
        if names is not None:
            def lookup(name):
                n = buckets[elf_hash(name) % nbucket]
                steps = 0
                while n != 0:
                    assert n < nchain, 'lookup %s OOB index 0x%x' % (name, n)
                    if names[n] == name and shndx[n] != 0 and bind[n] in (1, 2):
                        return n
                    n = chains[n]
                    steps += 1
                    assert steps <= nchain, 'lookup %s chain cycle' % name
                return None
            for i, n in enumerate(names):
                if not n:
                    continue
                got = lookup(n)
                if shndx[i] != 0 and bind[i] in (1, 2):
                    assert got == i, 'defined symbol %s unresolvable' % n
                else:
                    assert got is None, 'non-exported symbol %s resolvable' % n
    assert DT_GNU_HASH in tags, 'DT_GNU_HASH missing'

    # 符号版本兼容性（0.6.3 回归 + 2026-12-28 32 位 Android 5.1 libusbio 实测教训）：
    # __aeabi_memcpy 等 7 个符号在 Android 7.0+ 的 libc 里只以 LIBC_N 导出，API<=23 没有该节点。
    # 若 so 把 undefined 符号钉在 LIBC_N 上，4.4/5.1/6.0 必 dlopen 失败；
    # 直接改成 LIBC 又会让 7.0+ 失败（互斥）。正确做法是去掉版本绑定（VER_NDX_GLOBAL=1），
    # 未版本化引用在新老 libc 上都能按名字解析。这里钉死「不得出现 LIBC_N 版本需求」。
    # 注意：DT_VERNEED 里「声明但无符号引用」的 LIBC_N 不会触发解析（如 libovmsink.so），
    # 真正致命的是 undefined 符号的 versym 指向 LIBC_N。所以按「符号级别」校验。
    if DT_VERNEED in tags:
        vn_off = v2o(tags[DT_VERNEED])
        ver_names = {}
        remaining = tags.get(DT_VERNEEDNUM, 0)
        while remaining > 0:
            remaining -= 1
            _ver, cnt, _file, aux, nxt = struct.unpack_from('<HHIII', data, vn_off)
            a = vn_off + aux
            for _ in range(cnt):
                _hash, _flags, other, name_off, aux_nxt = struct.unpack_from('<IHHII', data, a)
                end = data.find(b'\x00', str_off + name_off)
                ver_names[other] = data[str_off + name_off:end].decode('latin1')
                if aux_nxt == 0:
                    break
                a += aux_nxt
            if nxt == 0:
                break
            vn_off += nxt
        if DT_VERSYM in tags and shndx is not None:
            vs_off = v2o(tags[DT_VERSYM])
            nsym = len(shndx)
            assert vs_off + nsym * 2 <= len(data), 'DT_VERSYM beyond EOF'
            for i, st_shndx in enumerate(shndx):
                if st_shndx == 0:
                    idx = struct.unpack_from('<H', data, vs_off + i * 2)[0] & 0x7FFF
                    assert idx in (0, 1) or idx in ver_names, \
                        'undefined symbol #%d requires missing version index %d' % (i, idx)
                    assert ver_names.get(idx) != 'LIBC_N', \
                        'undefined symbol #%d bound to LIBC_N breaks Android <=6 (API<=23) dlopen' % i
    return True


def iter_targets(root: str):
    if os.path.isdir(root):
        for dirpath, _dirs, files in os.walk(root):
            for f in sorted(files):
                if f.endswith('.so'):
                    p = os.path.join(dirpath, f)
                    abi = os.path.basename(dirpath)
                    yield p, open(p, 'rb').read(), abi == 'arm64-v8a'
    else:
        with zipfile.ZipFile(root) as z:
            for n in sorted(z.namelist()):
                if n.startswith('lib/') and n.endswith('.so'):
                    yield '%s:%s' % (os.path.basename(root), n), z.read(n), '/arm64-v8a/' in n


def main():
    targets = sys.argv[1:]
    if not targets:
        sys.exit('usage: check_native_libs.py <jniLibs dir | apk> [...]')
    failed = 0
    for root in targets:
        for label, data, expect_arm64 in iter_targets(root):
            try:
                check_elf(label, data, expect_arm64)
                print('OK   %s (%d B)' % (label, len(data)))
            except Exception as e:  # noqa: BLE001
                failed += 1
                print('FAIL %s: %s' % (label, e))
    sys.exit(1 if failed else 0)


if __name__ == '__main__':
    main()
