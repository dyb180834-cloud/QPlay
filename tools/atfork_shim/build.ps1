# 构建 libqatfork.so（NDK clang）—— Android 5.x 车机的 __register_atfork no-op shim
#
# 用法（NDK r26d 装在本机 D:\Android\ndk\26.3.11579264）：
#   .\build.ps1            # 双 ABI 一次编完
#   .\build.ps1 -NdkPath D:\Android\ndk\26.3.11579264
#
# 产物直接覆盖 source/app/src/main/jniLibs/{arm64-v8a,armeabi-v7a}/libqatfork.so，
# Gradle 打包时自动进 APK（injectIccoaDex 不插手 jniLibs）。

param(
    [string]$NdkPath = "D:\Android\ndk\26.3.11579264",
    [string]$JniLibs = "..\..\source\app\src\main\jniLibs"
)

$ErrorActionPreference = "Stop"
$bin = Join-Path $NdkPath "toolchains\llvm\prebuilt\windows-x86_64\bin"
if (-not (Test-Path $bin)) { throw "找不到 NDK toolchain：$bin（先 sdkmanager 装 ndk;26.3.11579264）" }

& "$bin\aarch64-linux-android21-clang.cmd" -shared -fPIC -O2 `
    -o (Join-Path $JniLibs "arm64-v8a\libqatfork.so") (Join-Path $PSScriptRoot "qatfork.c")
& "$bin\armv7a-linux-androideabi21-clang.cmd" -shared -fPIC -O2 `
    -o (Join-Path $JniLibs "armeabi-v7a\libqatfork.so") (Join-Path $PSScriptRoot "qatfork.c")

Get-ChildItem (Join-Path $JniLibs "arm64-v8a\libqatfork.so"), (Join-Path $JniLibs "armeabi-v7a\libqatfork.so" ) |
    ForEach-Object { "built: $($_.FullName) ($($_.Length) B)" }
