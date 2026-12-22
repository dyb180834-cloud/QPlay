param(
    [switch]$Debug,
    [switch]$Pull
)
# QPlay 服务器编译一键脚本（见 docs/BUILD_HANDOVER.md §2）
#   用法：powershell -ExecutionPolicy Bypass -File tools\build\build-server.ps1 -Debug -Pull
#   前置：本地已 commit（服务器只编已提交的 HEAD）；服务器 192.168.5.2 在线且 SSH 免密。
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $root
New-Item -ItemType Directory -Force -Path .temp | Out-Null

Write-Host "== bundle + upload =="
git bundle create .temp\qplay.bundle master | Out-Null
scp .temp\qplay.bundle 13594@192.168.5.2:D:/qplay-build/qplay.bundle
scp tools\build\server-build.bat tools\build\server-build-debug.bat 13594@192.168.5.2:D:/qplay-build/

$bat = if ($Debug) { "server-build-debug.bat" } else { "server-build.bat" }
Write-Host "== server build: $bat =="
ssh 13594@192.168.5.2 "cmd /c D:\qplay-build\$bat"

if ($Pull) {
    $variant = if ($Debug) { "debug" } else { "release" }
    Write-Host "== pull APK ($variant) =="
    scp "13594@192.168.5.2:D:/qplay-build/src/source/app/build/outputs/apk/github/$variant/QPlay-*.apk" .temp\
}