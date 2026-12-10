#!/usr/bin/env bash
# QPlay 一键发版：改版本 → 更新 README/CHANGELOG → 编译正式包 → 推送 GitHub/Gitee → 建 Release 传 APK。
#
# 用法（在仓库根目录执行，Git Bash / MSYS）：
#   source/tools/release.sh --version 0.5.6 --code 78 --notes /tmp/notes.md
#   source/tools/release.sh --version 0.5.6 --code 78 --notes notes.md --debug-install
#
# 参数：
#   --version X.Y.Z     必填，新版本号（写进 build.gradle.kts 与 README）
#   --code N            必填，新 versionCode（必须大于当前值）
#   --notes FILE        必填，release notes / changelog 正文（markdown，不含标题行）
#   --debug-install     发版后额外编译 debug 包并装到车机（adb 设备可用时）
#   --serial SERIAL     指定 adb 序列号（默认自动挑第一台在线设备）
#   --skip-push         只本地提交，不推送/不建 Release（演练用）
#   --dry-run           只打印将要执行的动作，不改文件不联网
#
# 依赖：git、node、curl、sed、./gradlew；adb 可选。
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$REPO_ROOT"

VERSION=""; CODE=""; NOTES=""; DEBUG_INSTALL=0; SERIAL=""; SKIP_PUSH=0; DRY_RUN=0
while [ $# -gt 0 ]; do
  case "$1" in
    --version) VERSION="${2:?}"; shift 2;;
    --code) CODE="${2:?}"; shift 2;;
    --notes) NOTES="${2:?}"; shift 2;;
    --debug-install) DEBUG_INSTALL=1; shift;;
    --serial) SERIAL="${2:?}"; shift 2;;
    --skip-push) SKIP_PUSH=1; shift;;
    --dry-run) DRY_RUN=1; shift;;
    *) echo "未知参数：$1" >&2; exit 2;;
  esac
done

[ -n "$VERSION" ] && [ -n "$CODE" ] && [ -n "$NOTES" ] || {
  echo "用法：release.sh --version X.Y.Z --code N --notes FILE [--debug-install] [--serial S] [--skip-push] [--dry-run]" >&2
  exit 2
}
[ -f "$NOTES" ] || { echo "找不到 notes 文件：$NOTES" >&2; exit 2; }

GRADLE_DIR="$REPO_ROOT/source"
BUILD_FILE="$GRADLE_DIR/app/build.gradle.kts"
APK="$GRADLE_DIR/app/build/outputs/apk/github/release/QPlay-$VERSION.apk"
GH_CRED="$HOME/.git-credentials"
GH_PROXY="${QPLAY_GH_PROXY:-${HTTPS_PROXY:-http://127.0.0.1:7897}}"

say() { printf '\n== %s\n' "$*"; }
run() {
  if [ "$DRY_RUN" = 1 ]; then
    local shown="$*"
    [ -n "${GH_TOKEN:-}" ] && shown="${shown//$GH_TOKEN/***}"
    [ -n "${GITEE_TOKEN:-}" ] && shown="${shown//$GITEE_TOKEN/***}"
    echo "[dry-run] $shown"
  else
    eval "$@"
  fi
}

say "0/8 环境检查"
for c in git node curl sed; do command -v "$c" >/dev/null || { echo "缺少命令：$c" >&2; exit 2; }; done
[ -x "$GRADLE_DIR/gradlew" ] || { echo "找不到 $GRADLE_DIR/gradlew" >&2; exit 2; }
[ -f "$GH_CRED" ] || { echo "缺少 $GH_CRED（GitHub/Gitee 凭据）" >&2; exit 2; }
GH_USER="$(grep -m1 'github.com' "$GH_CRED" | sed -E 's#https://([^:]+):.*#\1#')"
GH_TOKEN="$(grep -m1 'github.com' "$GH_CRED" | sed -E 's#https://[^:]+:([^@]+)@.*#\1#')"
GITEE_USER="$(grep -m1 'gitee.com' "$GH_CRED" | sed -E 's#https://([^:]+):.*#\1#')"
GITEE_TOKEN="$(grep -m1 'gitee.com' "$GH_CRED" | sed -E 's#https://[^:]+:([^@]+)@.*#\1#')"
REPO_SLUG="$GH_USER/QPlay"
echo "GitHub: $REPO_SLUG   Gitee: $GITEE_USER/QPlay   新版本: $VERSION ($CODE)"

if [ "$DRY_RUN" = 0 ]; then
  [ -z "$(git status --porcelain)" ] || { echo "工作区不干净，先提交或清理：" >&2; git status --short >&2; exit 1; }
fi

say "1/8 改版本号"
run "sed -i -E 's/versionCode = [0-9]+/versionCode = $CODE/; s/versionName = \"[0-9.]+\"/versionName = \"$VERSION\"/' '$BUILD_FILE'"
run "sed -i -E 's/- 当前版本：\\*\\*[0-9.]+\\*\\*（versionCode [0-9]+）/- 当前版本：**$VERSION**（versionCode $CODE）/' '$REPO_ROOT/README.md'"
run "sed -i -E 's/- Current version: \\*\\*[0-9.]+\\*\\* \\(versionCode [0-9]+\\)/- Current version: **$VERSION** (versionCode $CODE)/' '$REPO_ROOT/README.en.md'"
if [ "$DRY_RUN" = 0 ]; then
  grep -q "versionName = \"$VERSION\"" "$BUILD_FILE" || { echo "版本号写入失败" >&2; exit 1; }
fi

say "2/8 写 CHANGELOG"
CHANGELOG="$GRADLE_DIR/CHANGELOG-zh.md"
if [ "$DRY_RUN" = 1 ]; then
  echo "[dry-run] 在 $CHANGELOG 顶部插入 $VERSION 条目"
else
  tmp="$(mktemp)"
  { printf '# QPlay %s（iCAR03 fork）— %s\n\n' "$VERSION" "$(date +%F)"; cat "$NOTES"; printf '\n'; cat "$CHANGELOG"; } > "$tmp"
  mv "$tmp" "$CHANGELOG"
fi

say "3/8 编译正式包"
run "(cd '$GRADLE_DIR' && ./gradlew assembleGithubRelease -q)"
if [ "$DRY_RUN" = 0 ]; then
  [ -f "$APK" ] || { echo "没有产物：$APK" >&2; exit 1; }
  AAPT="$(ls -d D:/Android/build-tools/*/aapt.exe 2>/dev/null | sort -V | tail -1)"
  APKSIGNER="$(dirname "$AAPT")/apksigner.bat"
  "$AAPT" dump badging "$APK" | head -1
  "$APKSIGNER" verify --print-certs "$APK" 2>/dev/null | head -2
fi

say "4/8 提交与打 tag"
run git add -A
run "git commit -q -m 'release: QPlay $VERSION ($CODE)'" || true
run "git tag -a 'v$VERSION' -m 'QPlay $VERSION'" || true

if [ "$SKIP_PUSH" = 1 ]; then
  say "5-8/8 已跳过推送（--skip-push）"
else
  say "5/8 推送 GitHub"
  if curl -sS -o /dev/null --max-time 8 https://github.com 2>/dev/null; then
    run git push origin master
    run git push origin "v$VERSION"
  else
    echo "github.com 直连不可用，改走代理 $GH_PROXY"
    run git -c "http.proxy=$GH_PROXY" push origin master
    run git -c "http.proxy=$GH_PROXY" push origin "v$VERSION"
  fi

  say "6/8 推送 Gitee"
  if git remote get-url gitee >/dev/null 2>&1; then
    run git push gitee master
    run git push gitee "v$VERSION"
  else
    echo "没有 gitee remote，跳过（先 git remote add gitee https://gitee.com/$GITEE_USER/QPlay.git）" >&2
  fi

  say "7/8 创建 GitHub Release 并上传 APK"
  run "node '$REPO_ROOT/source/tools/release-json.js' github 'v$VERSION' '$VERSION' '$NOTES'"
  run "curl -sS -X POST 'https://api.github.com/repos/$REPO_SLUG/releases' \
    -H 'Authorization: Bearer $GH_TOKEN' -H 'Accept: application/vnd.github+json' \
    -H 'Content-Type: application/json' -d @.gh-release.json > .gh-out.json"
  if [ "$DRY_RUN" = 0 ]; then
    UP="$(node -e 'const r=require("./.gh-out.json");if(!r.upload_url){console.error(JSON.stringify(r));process.exit(1)}process.stdout.write(r.upload_url.replace("{?name,label}",""))')"
    run "curl -sS -X POST '$UP?name=QPlay-$VERSION.apk&label=QPlay-$VERSION.apk' \
      -H 'Authorization: Bearer $GH_TOKEN' -H 'Content-Type: application/vnd.android.package-archive' \
      --data-binary @'$APK' > .gh-asset.json"
    node -e 'const a=require("./.gh-asset.json");console.log("asset:",a.name,a.state,a.size)'
  fi

  say "8/8 创建 Gitee Release 并上传 APK"
  run "node '$REPO_ROOT/source/tools/release-json.js' gitee 'v$VERSION' '$VERSION' '$NOTES'"
  run "curl -sS -X POST 'https://gitee.com/api/v5/repos/$GITEE_USER/QPlay/releases?access_token=$GITEE_TOKEN' \
    -H 'Content-Type: application/json' -d @.gitee-release.json > .gitee-out.json"
  if [ "$DRY_RUN" = 0 ]; then
    RID="$(node -e 'const r=require("./.gitee-out.json");if(!r.id){console.error(JSON.stringify(r));process.exit(1)}process.stdout.write(String(r.id))')"
    run "curl -sS -X POST 'https://gitee.com/api/v5/repos/$GITEE_USER/QPlay/releases/$RID/attach_files?access_token=$GITEE_TOKEN' \
      -F 'file=@$APK' > .gitee-asset.json"
    node -e 'const a=require("./.gitee-asset.json");console.log("gitee asset:",a.name,a.size)'
  fi
  run rm -f .gh-release.json .gh-out.json .gh-asset.json .gitee-release.json .gitee-out.json .gitee-asset.json
fi

if [ "$DEBUG_INSTALL" = 1 ]; then
  say "附加：编译 debug 并安装到车机"
  command -v adb >/dev/null 2>&1 || ADB="C:/Android/platform-tools/adb.exe"
  ADB="${ADB:-adb}"
  run "(cd '$GRADLE_DIR' && ./gradlew assembleGithubDebug -q)"
  if [ -z "$SERIAL" ]; then
    SERIAL="$("$ADB" devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
  fi
  [ -n "$SERIAL" ] || { echo "没有在线 adb 设备" >&2; exit 1; }
  run "'$ADB' -s '$SERIAL' install -r -d '$GRADLE_DIR/app/build/outputs/apk/github/debug/QPlay-$VERSION-debug.apk'"
  run "'$ADB' -s '$SERIAL' shell am start -n com.qplay.app.debug/com.andrerinas.openheadunit.main.MainActivity"
fi

say "完成：QPlay $VERSION ($CODE)"
echo "APK: $APK"
