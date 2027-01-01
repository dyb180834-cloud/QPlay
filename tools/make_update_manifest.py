#!/usr/bin/env python3
"""生成 QPlay 更新清单 latest.json（App 端 UpdateManifest 的数据源）。

清单只允许 QPlay 官方包名 + 官方签名证书的 APK 入库：
  - packageName 必须是 com.qplay.app
  - 签名证书 SHA-256 必须是 3464200a...（与 03 APP 商店登记一致）
  - 单一签名、APK Signature Scheme v2 通过、versionCode 为正整数

用法：
  python3 tools/make_update_manifest.py \
      --apk staging/QPlay-0.9.28.apk \
      --output staging/latest.json \
      --apk-url-base https://gitee.com/deku772/QPlay/releases/download/v0.9.28 \
      --channel stable \
      [--min-version-code 0] [--notes-file release-notes.md] [--build-tools <dir>]

依赖：Android SDK build-tools 里的 aapt / apksigner（--build-tools 指定，或读取
ANDROID_SDK_ROOT / ANDROID_HOME 下最新的 build-tools）。
"""
from __future__ import annotations

import argparse
import datetime
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

EXPECTED_PACKAGE = "com.qplay.app"
EXPECTED_CERT_SHA256 = "3464200ac28fa4ed3482c38143f1012da2aab4180ae952aedb7b9bfbfacb3f65"
MAX_APK_BYTES = 64 * 1024 * 1024


def find_build_tools(explicit: str | None) -> Path:
    candidates: list[Path] = []
    if explicit:
        candidates.append(Path(explicit))
    for root_env in ("ANDROID_SDK_ROOT", "ANDROID_HOME"):
        root = os.environ.get(root_env)
        if root:
            bt = Path(root) / "build-tools"
            if bt.is_dir():
                versions = sorted(
                    (p for p in bt.iterdir() if p.is_dir()),
                    key=lambda p: [int(x) if x.isdigit() else 0 for x in re.split(r"[.-]", p.name)],
                    reverse=True,
                )
                candidates.extend(versions)
    for candidate in candidates:
        aapt = candidate / ("aapt.exe" if os.name == "nt" else "aapt")
        signer = candidate / ("apksigner.bat" if os.name == "nt" else "apksigner")
        if aapt.exists() and signer.exists():
            return candidate
    raise SystemExit("找不到 Android build-tools（aapt / apksigner）；请用 --build-tools 或设置 ANDROID_SDK_ROOT")


def run(cmd: list[str]) -> str:
    proc = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if proc.returncode != 0:
        raise SystemExit(f"命令失败（exit {proc.returncode}）：{' '.join(cmd)}\n{proc.stdout}\n{proc.stderr}")
    return proc.stdout


def main() -> int:
    parser = argparse.ArgumentParser(description="生成 QPlay 更新清单 latest.json")
    parser.add_argument("--apk", required=True, help="QPlay 正式 APK 路径")
    parser.add_argument("--output", required=True, help="输出 latest.json 路径")
    parser.add_argument("--apk-url-base", default="", help="APK 下载前缀（如 https://gitee.com/deku772/QPlay/releases/download/v0.9.28）")
    parser.add_argument("--channel", default="stable", help="发布渠道：stable / beta")
    parser.add_argument("--min-version-code", type=int, default=0, help="最低可用 versionCode（强更阈值，0 表示不限制）")
    parser.add_argument("--notes", default="", help="更新说明（与 --notes-file 二选一）")
    parser.add_argument("--notes-file", default="", help="更新说明文件（如 CI 生成的 release-notes.md）")
    parser.add_argument("--published-at", default="", help="发布时间（ISO 8601，默认当前 UTC 时间）")
    parser.add_argument("--build-tools", default="", help="Android build-tools 目录（可选）")
    parser.add_argument("--expect-package", default=EXPECTED_PACKAGE)
    parser.add_argument("--expect-cert", default=EXPECTED_CERT_SHA256)
    args = parser.parse_args()

    apk = Path(args.apk)
    if not apk.is_file():
        raise SystemExit(f"APK 不存在：{apk}")
    size = apk.stat().st_size
    if size > MAX_APK_BYTES:
        raise SystemExit(f"APK 超过客户端 64MB 上限：{size} 字节")

    tools = find_build_tools(args.build_tools or None)
    aapt = str(tools / ("aapt.exe" if os.name == "nt" else "aapt"))
    signer = str(tools / ("apksigner.bat" if os.name == "nt" else "apksigner"))

    badging = run([aapt, "dump", "badging", str(apk)])
    pkg = re.search(
        r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.M
    )
    if not pkg:
        raise SystemExit("无法从 APK 读取 package/versionCode/versionName")
    package_name, version_code_text, version_name = pkg.group(1), pkg.group(2), pkg.group(3)
    version_code = int(version_code_text)
    if version_code <= 0:
        raise SystemExit(f"versionCode 非正数：{version_code}")
    if package_name != args.expect_package:
        raise SystemExit(f"包名不匹配：期望 {args.expect_package}，实际 {package_name}")
    if re.search(r"^application-debuggable\s*$", badging, re.M):
        raise SystemExit("APK 是 debuggable 包，不能进更新清单")

    verify = run([signer, "verify", "--verbose", "--print-certs", str(apk)])
    # apksigner 版本输出格式不同：旧版 "Signer #1 certificate SHA-256 digest: …"，
    # 新版 "V3.0 Signer: certificate SHA-256 digest: …"；同一证书可能按 v2/v3 重复打印，去重。
    certs = sorted({
        c.replace(":", "").lower()
        for c in re.findall(r"certificate SHA-256 digest:\s*([0-9a-fA-F:]+)", verify)
    })
    if len(certs) != 1:
        raise SystemExit(f"必须恰好一个签名者，实际 {len(certs)} 个")
    if not re.search(r"Verified using v2 scheme \(APK Signature Scheme v2\): true", verify):
        raise SystemExit("APK Signature Scheme v2 未通过")
    if certs[0] != args.expect_cert.lower():
        raise SystemExit(f"签名证书不匹配：期望 {args.expect_cert}，实际 {certs[0]}")

    sha256 = hashlib.sha256(apk.read_bytes()).hexdigest()
    notes = args.notes
    if args.notes_file and Path(args.notes_file).is_file():
        notes = Path(args.notes_file).read_text(encoding="utf-8").strip()
    published_at = args.published_at or datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    base = args.apk_url_base.strip().rstrip("/")
    entry = {
        "packageName": package_name,
        "name": "QPlay",
        "versionCode": version_code,
        "versionName": version_name,
        "certificateSha256": certs[0],
        "channel": args.channel,
        "minSupportedVersionCode": max(0, args.min_version_code),
        "apk": apk.name,
        "sha256": sha256,
        "sizeBytes": size,
        "publishedAt": published_at,
    }
    if base:
        entry["apkUrl"] = f"{base}/{apk.name}"
    if notes:
        entry["notes"] = notes

    manifest = {
        "schemaVersion": 1,
        "packageName": package_name,
        "name": "QPlay",
        "generatedAt": published_at,
        "officialUrl": "https://github.com/deku772/QPlay/releases",
        "apps": [entry],
    }
    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"latest.json 已生成：{output}（QPlay {version_name} / {version_code}，{size} 字节，sha256={sha256}）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
