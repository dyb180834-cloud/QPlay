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

# arm64 用 lld 直接按 16KB 段对齐链接（Android 15+ 16KB 页要求）。
# 不要再用 .temp/patch_elf_16k.py 手工重排 ELF：它会把首个 LOAD 的内容追加错位、
# 动态表/节头全坏，5.0/5.1 arm64 车机 System.loadLibrary("qatfork") 直接失败。
# --hash-style=both 同时保留 SysV .hash（4.4/5.x bionic 只认它）与 .gnu.hash。
& "$bin\aarch64-linux-android21-clang.cmd" -shared -fPIC -O2 `
    -Wl,--hash-style=both -Wl,-z,max-page-size=16384 `
    -o (Join-Path $JniLibs "arm64-v8a\libqatfork.so") (Join-Path $PSScriptRoot "qatfork.c")
& "$bin\armv7a-linux-androideabi21-clang.cmd" -shared -fPIC -O2 `
    -Wl,--hash-style=both `
    -o (Join-Path $JniLibs "armeabi-v7a\libqatfork.so") (Join-Path $PSScriptRoot "qatfork.c")

Get-ChildItem (Join-Path $JniLibs "arm64-v8a\libqatfork.so"), (Join-Path $JniLibs "armeabi-v7a\libqatfork.so" ) |
    ForEach-Object { "built: $($_.FullName) ($($_.Length) B)" }
