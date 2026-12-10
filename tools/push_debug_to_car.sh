#!/usr/bin/env bash
# 推送最新 debug 包到测试车机并验证 HiCar 主页无崩溃。
# 车机约定：10.113.112.197，debug 包名 com.qplay.app.debug，只推 debug 不推正式包。
# 用法：bash tools/push_debug_to_car.sh [车机IP]   （默认 10.113.112.197）

set -u
CAR_IP="${1:-10.113.112.197}"
CAR_ADDR="${CAR_IP}:5555"
APK="D:/projects/qplay/source/app/build/outputs/apk/github/debug/QPlay-0.6.2-debug.apk"
PKG="com.qplay.app.debug"
ACTIVITY="com.qplay.app.debug/com.andrerinas.openheadunit.main.MainActivity"

echo "== 1. 等待车机上线 =="
if ! ping -n 2 "$CAR_IP" >/dev/null 2>&1; then
  echo "车机 $CAR_IP 当前离线（ping 不通）。请确认车机开机、WiFi 已连、ADB 网络调试(5555)已开，再重试。"
  exit 1
fi
adb connect "$CAR_ADDR" || exit 1
adb devices | grep -q "$CAR_ADDR" || { echo "ADB 未连上 $CAR_ADDR"; exit 1; }

echo "== 2. 确认安装包存在 =="
[ -f "$APK" ] || { echo "找不到 $APK"; exit 1; }
ls -la "$APK"

echo "== 3. 安装 debug 包（覆盖旧 debug，不动正式包）=="
adb -s "$CAR_ADDR" install -r "$APK" || exit 1

echo "== 4. 检查已装包 =="
adb -s "$CAR_ADDR" shell pm list packages | grep qplay
adb -s "$CAR_ADDR" shell dumpsys package "$PKG" | grep -m1 versionName

echo "== 5. 启动主页 =="
adb -s "$CAR_ADDR" shell am force-stop "$PKG"
adb -s "$CAR_ADDR" shell am start -n "$ACTIVITY"

echo "== 6. 抓 500 行日志检查崩溃关键字 =="
sleep 3
adb -s "$CAR_ADDR" logcat -d -t 500 | grep -E "FATAL|AndroidRuntime|DeadSystem|IllegalStateException" || echo "未发现 FATAL / AndroidRuntime / DeadSystem / IllegalStateException"

echo "== 完成：在车机上切到 HiCar Tab，确认出现「先停用原车 HiCar」提示卡 =="
