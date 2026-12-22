@echo off
rem QPlay 服务器构建（debug，含全量日志能力）：见 docs/BUILD_HANDOVER.md §2
setlocal
set "JAVA_HOME=D:\android studio\jbr"
set "ANDROID_HOME=C:\Users\13594\AppData\Local\Android\Sdk"
set "SRC=D:\qplay-build\src"
echo == sync source into D:\qplay-build\src ==
if not exist "%SRC%" (
  robocopy "D:\projects\Qplay" "%SRC%" /E /XD build .gradle .kotlin /NFL /NDL /NJH /NJS /NC /NS >nul
)
cd /d "%SRC%"
echo == update to bundled HEAD ==
git fetch D:\qplay-build\qplay.bundle master 2>&1
git checkout -f FETCH_HEAD 2>&1
git submodule update --init --recursive 2>&1
echo == build debug (full-log) ==
cd source
call gradlew.bat :app:assembleGithubDebug --console=plain
echo == output ==
dir app\build\outputs\apk\github\debug\*.apk /b
endlocal