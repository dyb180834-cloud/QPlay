# -*- coding: utf-8 -*-
"""还原诊断页离线二维码扫出来的日志文本。

新格式（0.9.7+）：二维码是 qr.html#QP1:<总片数>:<片序号>:<Base32(raw deflate)> 的链接，
一片装不下时会自动拆成多张码；本脚本支持一次传入多张码扫出来的文本（任意顺序），
自动按序号拼回、解压，输出日志全文。

旧格式（<=0.9.6）：QRPLAY:<Base64(gzip(报告))>，同样兼容。

用法：
    python decode_qrplay.py "https://deku772.github.io/QPlay/qr.html#QP1:2:0:ABC..."
    python decode_qrplay.py scanned.txt          # 每行一张码
    python decode_qrplay.py "QP1:..." "QP1:..."
"""
import base64
import gzip
import os
import re
import sys
import zlib

CHUNK_RE = re.compile(r"QP1:(\d+):(\d+):([A-Z2-7]+)")


def decode_chunks(payloads):
    chunks = {}
    total = None
    for item in payloads:
        m = CHUNK_RE.search(item.strip())
        if not m:
            continue
        n, idx, body = int(m.group(1)), int(m.group(2)), m.group(3)
        total = n
        chunks[idx] = body
    if total is None:
        return None
    if len(chunks) != total or any(i not in chunks for i in range(total)):
        missing = [i for i in range(total) if i not in chunks]
        raise SystemExit("分片不完整：缺第 %s 张（共 %d 张）" % ([i + 1 for i in missing], total))
    joined = "".join(chunks[i] for i in range(total))
    pad = "=" * (-len(joined) % 8)
    raw = base64.b32decode(joined + pad, casefold=True)
    return zlib.decompress(raw, -15).decode("utf-8", errors="replace")


def decode_legacy(text):
    text = text.strip()
    if not text.startswith("QRPLAY:"):
        return None
    b64 = text[len("QRPLAY:"):]
    raw = base64.b64decode(b64 + "=" * (-len(b64) % 4))
    try:
        return gzip.decompress(raw).decode("utf-8", errors="replace")
    except OSError:
        return raw.decode("utf-8", errors="replace")


def decode(texts):
    out = decode_chunks(texts)
    if out is not None:
        return out
    for t in texts:
        legacy = decode_legacy(t)
        if legacy is not None:
            return legacy
    raise SystemExit("没找到 QP1: 或 QRPLAY: 离线码内容")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    items = []
    for arg in sys.argv[1:]:
        if os.path.isfile(arg):
            with open(arg, encoding="utf-8", errors="replace") as f:
                items.extend(line.strip() for line in f if line.strip())
        else:
            items.append(arg)
    sys.stdout.reconfigure(encoding="utf-8")
    print(decode(items))
