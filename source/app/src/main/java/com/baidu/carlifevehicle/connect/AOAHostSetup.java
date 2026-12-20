/******************************************************************************
 * Copyright 2017 The Baidu Authors. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *****************************************************************************/
package com.baidu.carlifevehicle.connect;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.SystemClock;

import com.baidu.carlifevehicle.CommonParams;
import com.baidu.carlifevehicle.message.MsgHandlerCenter;

import com.baidu.carlifevehicle.util.DigitalTrans;
import com.baidu.carlifevehicle.util.LogUtil;
import com.andrerinas.openheadunit.carlife.CarLifePlusBridge;

import java.io.IOException;
import java.util.HashMap;
import java.util.Iterator;


public class AOAHostSetup {

    private static final String TAG = "AOAHostSetup";

    private static AOAHostSetup mInstance = null;
    private Context mContext = null;

    private static final int PID_ACCESSORY_ONLY = 0x2D00;
    private static final int PID_ACCESSORY_ADB = 0x2D01;
    private static final int PID_ACCESSORY_AUDIO = 0x2D02;
    private static final int PID_ACCESSORY_AUDIO_ADB = 0x2D03;
    private static final int PID_ACCESSORY_AUDIO_BULK = 0x2D04;
    private static final int PID_ACCESSORY_AUDIO_ADB_BULK = 0x2D05;

    private static final int VID_ACCESSORY = 0x18D1;
    private static final int PID_ACCESSORY = PID_ACCESSORY_AUDIO_ADB_BULK;

    private static final int VID_IPHONE = 0x05AC;
    private static final int PID_IPHONE = 0x12A8;

    private static final int BULK_ENDPOINT_IN = 0x81;
    private static final int BULK_ENDPOINT_OUT = 0x02;
    private static final int BULK_ENDPOINT_IN_ADDRESS = 0;
    private static final int BULK_ENDPOINT_OUT_ADDRESS = 1;
    private static final int TIME_OUT = 0;
    /**
     * bulk 读写超时（2026-12-03）：TIME_OUT=0 在部分高通平台被当成「立即返回」，
     * 拿不到数据就直接 -1，AOAReadThread 于是每 6ms 重开一次 USB —— 实测（一加 15，
     * pid 2d01）就是这个循环：bulkTransferIn error 1 → reacquire OK → 再 error 1。
     * 给 1.5s 的有限等待，没数据时正常阻塞，不再把端点来回重置。
     */
    private static final int BULK_TIMEOUT = 1500;

    /**
     * ★ 2026-12-04 七修（对照 mukele 实测）：AOA 读端点用 300ms 短超时，读线程自己循环累积。
     * mukele 的 AOA 读线程就是 300ms 超时 + 短读累积（不是「一次必须读满，否则判错」），
     * 我们旧实现把短读当错误 3 直接抛 IOException 并 setIsConnected(false)，手机端刚开始
     * 推流时大小包不齐就会把会话打断 —— 现象是永远读不到第一帧。
     */
    private static final int BULK_TIMEOUT_IN = 300;

    /**
     * re-arm（SEND_IDENT + START_ACCESSORY）后等手机重枚举的窗口。超时仍未重枚举就清掉
     * armed 记录、下一轮重新 re-arm（等于软件拔插线），绝不在失效的旧设备对象上 claim+读。
     */
    private static final long AOA_REENUM_WAIT_MS = 10000L;

    private static final int AOA_GET_PROTOCOL = 51;
    private static final int AOA_SEND_IDENT = 52;
    private static final int AOA_START_ACCESSORY = 53;
    private static final int AOA_AUDIO_SUPPORT = 58;

    private static final String AOA_MANUFACTURER = "Baidu";
    private static final String AOA_MODEL_NAME = "CarLife";
    private static final String AOA_DESCRIPTION = "Baidu CarLife";
    private static final String AOA_VERSION = "1.0.0";
    private static final String AOA_URI = "http://carlife.baidu.com/";
    private static final String AOA_SERIAL_NUMBER = "0720SerialNo.";

    private static final int SLEEP_TIME_MS = 1000;

    private UsbManager mUsbManager = null;
    private PendingIntent mPermissionIntent = null;
    private AOAAccessoryReceiver mAccessoryReceiver = null;

    private UsbDevice mUsbDevice = null;
    private UsbInterface mUsbInterface = null;
    private UsbDeviceConnection mUsbDeviceConnection = null;

    private UsbEndpoint mUsbEndpointIn = null;
    private UsbEndpoint mUsbEndpointOut = null;

    /** 已被我们重发过 ident+START_ACCESSORY 的设备序列号（避免每次重连都刷字符串）。 */
    private String mArmedSerial = null;

    /** re-arm 时那个（旧的）UsbDevice id；手机重枚举后 id 会变，变了才说明新会话就绪。 */
    private int mArmedDeviceId = -1;

    /** re-arm 发生的时刻；手机若不重枚举（实测会把 START_ACCESSORY 吞掉），3 秒后照样继续 claim 读。 */
    private long mArmedAt = 0L;

    /**
     * re-arm 等待窗口用尽（手机吞掉 START_ACCESSORY、deviceId 从头到尾没变）后置位。
     * 置位后不再 re-arm，直接 claim 当前节点兜底 —— 否则「等枚举 → 超时 → 清 armed → 再 re-arm」
     * 会变成死循环，界面永远停在等待，一个字节都读不到（2026-12-04 车机实测）。
     */
    private boolean mAoaReArmExhausted = false;

    /** 「跳过非 AOA 设备」日志节流（车机上 hub/DVR/串口桥三个设备每秒各刷一条，淹掉关键日志）。 */
    private long mLastSkipLogAt = 0L;
    /** ★ 2026-12-04 八修：forceReArm() 冷却时间戳。 */
    private long mLastForceReArmAt = 0L;
    /** ★ 2026-12-04：USB 通道计数器（临时诊断，确认 OUT 是否真的写出去、IN 是否真的 -1）。 */
    private long mOutBytesTotal = 0L;
    private long mInBytesTotal = 0L;
    private long mLastIoLogAt = 0L;
    private int mInFailCount = 0;

    private void logIo(String dir, int ret) {
        long now = System.currentTimeMillis();
        if (now - mLastIoLogAt < 3000L) {
            return;
        }
        mLastIoLogAt = now;
        LogUtil.e(TAG, "IO " + dir + " ret=" + ret + " outTotal=" + mOutBytesTotal
                + " inTotal=" + mInBytesTotal + " inFails=" + mInFailCount);
    }

    /** 一次插入周期内只主动申请一次权限；拒绝后不每秒弹窗，拔插或授权后可继续。 */
    private volatile boolean isRequestPermission = false;

    private static int TEST_MSG_NUM = 0;
    private static int TOTAL_TEST_MSG_NUM = 10 * 1024;
    private static final int TEST_MAX_BUFFER_BYTES = 160 * 1024;
    private Thread mReadThread = null;
    private Thread mWriteThread = null;

    private static final int AOA_MAX_BUFFER_BYTES = 16 * 1024;
    private byte[] mDataBuffer = new byte[AOA_MAX_BUFFER_BYTES];

    private int numberProgress = 0;

    private static final int MAX_TIME_CONNECT_RETRY = 10;
    private static final int MAX_TIME_CONNECT_RETRY_NO_PERMISSION = 5;
    private int retryNoPermission = 0;
    private int retryAccessoryMode = 0;

    private AOAHostSetup() {

    }

    public static AOAHostSetup getInstance() {
        if (null == mInstance) {
            synchronized (AOAHostSetup.class) {
                if (null == mInstance) {
                    mInstance = new AOAHostSetup();
                }
            }
        }
        return mInstance;
    }

    public void init(Context context) {
        LogUtil.d(TAG, "init");
        mContext = context;
        mUsbManager = (UsbManager) mContext.getSystemService(Context.USB_SERVICE);

        // ★ 2026-12-03 修 AOA 第一条：targetSdk 已是 36，Android 12+ 强制要求
        //   PendingIntent 显式声明可变性。原来 flags = 0 会抛
        //   IllegalArgumentException: Targeting S+ requires FLAG_IMMUTABLE or FLAG_MUTABLE，
        //   而这一行在 ConnectManager.init 链上，异常被 CarLifeManager 的 catch 吞掉 ——
        //   现象就是「SDK 初始化完毕但 USB 侧完全不动」。
        //   这里必须用 MUTABLE：UsbManager 要往这个 PendingIntent 里塞
        //   EXTRA_DEVICE / EXTRA_PERMISSION_GRANTED，IMMUTABLE 会把这些 extras 丢掉。
        //   而 targetSdk 34+ 又禁止「隐式 Intent + FLAG_MUTABLE」，所以 Intent 必须显式带上
        //   包名（setPackage）—— 实测 Android 17 / targetSdk 36 下，不带包名照样抛：
        //   "Targeting U+ (version 34 and above) disallows creating or retrieving a
        //    PendingIntent with FLAG_MUTABLE, an implicit Intent ..."
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            piFlags |= PendingIntent.FLAG_MUTABLE;
        }
        Intent permissionIntent = new Intent(AOAAccessoryReceiver.ACTION_USB_PERMISSION);
        permissionIntent.setPackage(mContext.getPackageName());
        mPermissionIntent = PendingIntent.getBroadcast(mContext, 0, permissionIntent, piFlags);

        // ★ 2026-12-03 修 AOA 第二条：SDK 自带的 AOAAccessoryReceiver 从来没人注册过。
        //   requestPermission() 的授权结果、插拔事件全靠它，不注册就只能靠扫描线程盲轮询。
        registerUsbReceiver();
    }

    /**
     * USB 插拔 / 授权接收器是否已注册（0.7.16 报障分诊用）。
     *
     * <p>另一条有线入口 {@code AOAConnectThread} 是 1 秒轮询 {@code getDeviceList()}，不怕丢广播；
     * 这条接的是插拔瞬间 —— 它没注册时，插线事件只能靠轮询兜底，日志里也就少了「接入」那一行。
     */
    public boolean isUsbReceiverRegistered() {
        return mAccessoryReceiver != null;
    }

    /** USB 插拔 / 授权结果接收器；重复调用无副作用。 */
    private void registerUsbReceiver() {
        if (mAccessoryReceiver != null || mContext == null) {
            return;
        }
        try {
            mAccessoryReceiver = new AOAAccessoryReceiver();
            android.content.IntentFilter filter = new android.content.IntentFilter();
            filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
            filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
            filter.addAction(AOAAccessoryReceiver.ACTION_USB_PERMISSION);
            // Android 14+ 起动态注册必须声明导出性。授权广播由本进程的 PendingIntent 发出
            // （同 uid），NOT_EXPORTED 照样能收到；ACTION_USB_DEVICE_* 是系统广播，同样可达。
            androidx.core.content.ContextCompat.registerReceiver(
                    mContext, mAccessoryReceiver, filter,
                    androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
            LogUtil.d(TAG, "USB receiver registered");
        } catch (Throwable t) {
            LogUtil.e(TAG, "register usb receiver fail: " + t);
        }
    }

    private void unregisterUsbReceiver() {
        if (mAccessoryReceiver == null || mContext == null) {
            return;
        }
        try {
            mContext.unregisterReceiver(mAccessoryReceiver);
        } catch (Throwable t) {
            LogUtil.e(TAG, "unregister usb receiver fail: " + t);
        }
        mAccessoryReceiver = null;
    }

    public void initParams() {
        numberProgress = 0;
        retryAccessoryMode = 0;
        retryNoPermission = 0;
    }

    public boolean scanUsbDevices() {
        if (mContext == null || mUsbManager == null || mPermissionIntent == null) {
            LogUtil.e(TAG, "scanUsbDevices fail");
            return false;
        }

        HashMap<String, UsbDevice> deviceList = mUsbManager.getDeviceList();
        // 空闲扫描每秒一次，常态「0 个设备」不写日志（常驻几天会攒出几百 MB）；
        // 一有设备就必须留下 vid/pid —— 那是 AOA 卡点唯一的现场证据。
        if (deviceList.size() > 0) {
            LogUtil.i(TAG, "device count = " + deviceList.size());
        }
        if (deviceList.size() == 0) {
            if (numberProgress > 0) {
                retryNoPermission++;
                if (retryNoPermission >= MAX_TIME_CONNECT_RETRY_NO_PERMISSION) {
                    LogUtil.d(TAG, "can't get devices again after change to AOA mode");
                    MsgHandlerCenter.dispatchMessage(CommonParams.MSG_CONNECT_FAIL, 0, 0, null);
                    retryNoPermission = 0;
                    return true;
                }
                return false;
            } else {
                retryNoPermission = 0;
            }
        }
        Iterator<UsbDevice> deviceIterator = deviceList.values().iterator();
        while (deviceIterator.hasNext()) {
            UsbDevice device = deviceIterator.next();
            if (device == null) {
                continue;
            }

            int vid = device.getVendorId();
            int pid = device.getProductId();
            LogUtil.i(TAG, "vid = 0x" + DigitalTrans.algorismToHEXString(vid, 4));
            LogUtil.i(TAG, "pid = 0x" + DigitalTrans.algorismToHEXString(pid, 4));

            if (filterDevice(device)) {
                LogUtil.i(TAG, "ignore non Android device");
                continue;
            }

            LogUtil.i(TAG, device.toString());
            // ★ 2026-12-03：先看授权状态再动设备。原来不判 hasPermission 直接
            //   requestPermission + openDevice，无权限时 openDevice 返回 null，
            //   紧接着 NPE → catch → uninitUsbDevice + resetUsb()（往 NCM 驱动节点写
            //   USB_RESET，普通车机没有该节点），整轮扫描白跑还可能把上一轮的连接拆掉。
            boolean granted = mUsbManager.hasPermission(device);
            LogUtil.i(TAG, "hasPermission = " + granted);
            if (!granted && !isRequestPermission) {
                isRequestPermission = true;
                mUsbManager.requestPermission(device, mPermissionIntent);
            }
            if (numberProgress < 10) {
                if (ConnectClient.getInstance().isCarlifeConnecting()) {
                    LogUtil.d(TAG, "already connecting");
                    return false;
                }
                ConnectManager.getInstance().initConnectType(ConnectManager.CONNECTED_BY_AOA);
                ConnectClient.getInstance().setIsConnecting(true);
                numberProgress = 10;
                MsgHandlerCenter.dispatchMessage(CommonParams.MSG_CONNECT_CHANGE_PROGRESS_NUMBER, numberProgress, 0,
                        null);
            }
            if (!granted) {
                // 授权弹窗还没结果，下一轮再试；此时绝不能 openDevice。
                if (numberProgress < 20) {
                    numberProgress = 20;
                    MsgHandlerCenter.dispatchMessage(CommonParams.MSG_CONNECT_CHANGE_PROGRESS_NUMBER, numberProgress, 0,
                            null);
                }
                continue;
            }
            if (numberProgress < 20) {
                numberProgress = 20;
                MsgHandlerCenter.dispatchMessage(CommonParams.MSG_CONNECT_CHANGE_PROGRESS_NUMBER, numberProgress, 0,
                        null);
            }
            // ★ 非 AOA 设备（DVR/hub/串口桥…）跳过：不对它们发切换、不计重试、不报错。
            if (!isAoaDevice(device)) {
                long now = System.currentTimeMillis();
                if (now - mLastSkipLogAt > 10000L) {
                    mLastSkipLogAt = now;
                    LogUtil.e(TAG, "skip non-AOA device (GET_PROTOCOL not 1/2, not accessory)");
                }
                continue;
            }
            if (initUsbDevice(device)) {
                LogUtil.d(TAG, "init device success");
                return true;
            }
        }
        return false;
    }

    /**
     * ★ 2026-12-03：这台车机 USB 总线上挂着 DVR/串口桥/hub 一堆非手机设备。
     * 对它们发 AOA 切换只会拿到 version=0，然后把「无法切到 AOA 配件模式」报给用户。
     * 先探 GET_PROTOCOL：已经进入配件模式（VID 0x18D1）或协议版本 1/2 的才当手机处理，
     * 其余直接跳过 —— 不计重试、不报错、不动 USB。
     */
    private boolean isAoaDevice(UsbDevice device) {
        if (device == null) {
            return false;
        }
        // 已切换成功的配件模式设备不响应 GET_PROTOCOL，按 VID/PID 认。
        if (device.getVendorId() == VID_ACCESSORY) {
            switch (device.getProductId()) {
                case PID_ACCESSORY_ONLY:
                case PID_ACCESSORY_ADB:
                case PID_ACCESSORY_AUDIO:
                case PID_ACCESSORY_AUDIO_ADB:
                case PID_ACCESSORY_AUDIO_BULK:
                case PID_ACCESSORY_AUDIO_ADB_BULK:
                    return true;
                default:
                    break;
            }
        }
        UsbDeviceConnection conn = null;
        try {
            conn = mUsbManager.openDevice(device);
            if (conn == null) {
                return false;
            }
            byte[] buf = new byte[2];
            int ret = conn.controlTransfer(UsbConstants.USB_DIR_IN | UsbConstants.USB_TYPE_VENDOR,
                    AOA_GET_PROTOCOL, 0, 0, buf, 2, 1000);
            if (ret < 2) {
                return false;
            }
            int version = buf[1] << 8 | buf[0];
            return version >= 1 && version <= 2;
        } catch (Throwable t) {
            return false;
        } finally {
            if (conn != null) {
                try {
                    conn.close();
                } catch (Throwable ignore) {
                    // 关不掉就算了，下轮扫描重新开。
                }
            }
        }
    }

    public boolean filterDevice(UsbDevice device) {

        if (null == device) {
            return true;
        }

        if (device.getVendorId() == VID_IPHONE) {
            LogUtil.d(TAG, "the device is iPhone");
            return true;
        }

        if (false) {
            return true;
        }

        return false;
    }

    /**
     * ★ 2026-12-04 八修：claim 现有配件节点但**一个字节都读不到**时的最后手段。
     * 重发 6 条 ident + START_ACCESSORY 强制手机重新识别配件（等价重新协商），
     * 之后让看护循环从新枚举出来的节点重新 open + claim。带 60 秒冷却，避免变成 re-arm 死循环。
     */
    public boolean forceReArm() {
        UsbDevice device = mUsbDevice;
        if (device == null) {
            LogUtil.e(TAG, "forceReArm: no device");
            return false;
        }
        long now = System.currentTimeMillis();
        if (mLastForceReArmAt > 0 && now - mLastForceReArmAt < 60000L) {
            LogUtil.e(TAG, "forceReArm: skipped (cooldown " + (now - mLastForceReArmAt) + "ms)");
            return false;
        }
        if (!isAccessoryMode()) {
            LogUtil.e(TAG, "forceReArm: device no longer in accessory mode");
            return false;
        }
        mLastForceReArmAt = now;
        boolean armed = reArmAccessory();
        LogUtil.e(TAG, "forceReArm: ident+startAccessory=" + armed);
        mArmedSerial = null;
        mArmedDeviceId = -1;
        mAoaReArmExhausted = false;
        uninitUsbDevice();
        return armed;
    }

    public boolean initUsbDevice(UsbDevice device) {
        LogUtil.d(TAG, "initUsbDevice");
        uninitUsbDevice();
        if (device == null) {
            LogUtil.e(TAG, "device is null, initUsbDevice fail");
            return false;
        }
        if (mUsbManager == null) {
            LogUtil.e(TAG, "mUsbManager is null, initUsbDevice fail");
            return false;
        }
        mUsbDevice = device;
        try {
            if (numberProgress < 30) {
                numberProgress = 30;
                MsgHandlerCenter.dispatchMessage(CommonParams.MSG_CONNECT_CHANGE_PROGRESS_NUMBER, numberProgress, 0,
                        null);
            }
            mUsbInterface = mUsbDevice.getInterface(0);
            mUsbDeviceConnection = mUsbManager.openDevice(mUsbDevice);
            if (mUsbDeviceConnection == null) {
                // 无授权 / 被系统或其他进程占用。这不是致命错，别 resetUsb 拆别人的连接。
                LogUtil.e(TAG, "openDevice returned null (no permission or busy)");
                return false;
            }
            mUsbDeviceConnection.claimInterface(mUsbInterface, true);
        } catch (Exception ex) {
            LogUtil.e(TAG, "initUsbDevice fail");
            uninitUsbDevice();
            resetUsb();
            return false;
        }

        if (!isAccessoryMode()) {
            if (numberProgress < 40) {
                numberProgress = 40;
                MsgHandlerCenter.dispatchMessage(CommonParams.MSG_CONNECT_CHANGE_PROGRESS_NUMBER, numberProgress, 0,
                        null);
            }
            // 记录我们主动写过身份的序列号：手机重枚举成配件模式后不必再 re-arm 一次。
            try {
                mArmedSerial = mUsbDevice.getSerialNumber();
            } catch (Throwable ignored) {
            }
            mArmedDeviceId = mUsbDevice.getDeviceId();
            mAoaReArmExhausted = false;
            changeToAccessoryMode();
            retryAccessoryMode++;
            if (retryAccessoryMode >= MAX_TIME_CONNECT_RETRY) {
                LogUtil.d(TAG, "can't change to accessory mode");
                MsgHandlerCenter.dispatchMessage(CommonParams.MSG_CONNECT_AOA_CHANGE_ACCESSORY_MODE, 0, 0, null);
                retryAccessoryMode = 0;
                return true;
            }
            return false;
        } else {
            retryAccessoryMode = 0;
            // ★ 2026-12-18 九修：从 CarLink 切到 CarLife 时，配件身份是 CarLink 写入的，
            //   CarLife 没写入过自己的身份（mArmedSerial == null）。手机端按 CarLink 身份
            //   启动 CarLink 服务，不会启动 CarLife 服务。
            //   必须 re-arm（SEND_IDENT + START_ACCESSORY）强制手机按 CarLife 身份重新识别。
            //   之前 re-arm 失败是因为 onUsbDeviceEvent(detach) 重置了 mArmedSerial 导致死循环，
            //   已修复（detach 不再重置 mArmedSerial）。现在 re-arm 后手机重枚举，
            //   mArmedSerial 被 changeToAccessoryMode 设置，下一轮扫描直接 claim。
            if (mArmedSerial == null) {
                LogUtil.e(TAG, "accessory identity not ours (armedSerial=null) — re-arming with CarLife identity");
                boolean armed = reArmAccessory();
                LogUtil.e(TAG, "re-arm with CarLife identity -> " + armed);
                mArmedSerial = "rearming";
                uninitUsbDevice();
                return false;
            }
            // ★ 2026-12-03：设备**已经**在配件模式时也必须重发一次 ident 字符串。
            //   实测（一加 15 pid 2d01）：手机是被上一个车机端（CarMore）切到 accessory 的，
            //   它那边的 CarLife 会话还挂在前一个 ident 上；我们直接 claimInterface 接管后
            //   bulk 读一直 -1（手机端不认识这个会话，不推数据），六条 TCP 却都建好了 ——
            //   现象就是「全链路 ESTABLISHED 但零字节」。
            //   重发 SEND_IDENT（不 START_ACCESSORY，不会断开 USB）让手机端按我们的身份
            //   重新识别一次配件，CarLife 服务才会对当前会话推流。
            // ★ 2026-12-03 三修：只有当手机端配件描述符**不是**我们的身份时才重发 ident。
            //   实测（一加 15）：每轮重发一次 6 条字符串，手机端 UsbDeviceManager 的
            //   ACCESSORY_STRING_COUNT 会累加（我们发两轮后它读到 11），随后
            //   "Accessory handshake timeout" —— 手机侧会话被打断，bulk 永远零字节。
            //   配件模式下描述符已经是我们当初 START 时写入的那一份，读出来比对即可。
            String accessoryManu = null;
            try {
                accessoryManu = mUsbDevice.getManufacturerName();
            } catch (Throwable ignored) {
            }
            // ★ 2026-12-04 四修：**配件模式下绝不再发 SEND_IDENT**。
            //   设备描述符里的 manufacturer 是手机自己的（一加 15 实测永远是 "OnePlus"），
            //   主机侧拿不到「配件字符串」原文，旧判据 AOA_MANUFACTURER.equals(manu) 永远不成立，
            //   于是每次重连都再刷 6 条 ident → 手机端 ACCESSORY_STRING_COUNT 累加 →
            //   "Accessory handshake timeout"，手机端 CarLife 服务拿不到可用 accessory，
            //   一个字节都不推（主机侧 bulkTransferIn 永远 -1，20 秒后丢会话重来）。
            //   identity 已在 changeToAccessoryMode()（普通模式阶段）写进手机，配件模式下只需 claim + 读端点。
            // ★★ 2026-12-04 五修（对照 mukele 实测）：设备已经是配件模式时**必须**再发一次
            //   SEND_IDENT + START_ACCESSORY 强制手机重枚举。实测 mukele 起播瞬间 dmesg 出现
            //   "usb 3-1: USB disconnect, device number 17" -> "new ... idVendor=18d1, idProduct=2d01"，
            //   重枚举后它 bulk 读立刻有数据（六通道 loopback ESTABLISHED）；我们只 claim 不 re-arm
            //   时 bulkTransferIn 立刻返回 -1（端点 URB 被拒），一个字节都读不到。
            //   re-arm 只在「本序列号还没 re-arm 过」时做一次，之后就直接 claim + 读。
            String accessorySerial = null;
            try {
                accessorySerial = mUsbDevice.getSerialNumber();
            } catch (Throwable ignored) {
            }
            // ★★ 2026-12-04 八修（对照 mukele 行为）：**启动时绝不 re-arm**。
            //   mukele 的做法是：设备已经是配件模式就直接 open + claim 现有节点 + 读，从不
            //   重发 SEND_IDENT / START_ACCESSORY。我们的旧逻辑在进程启动时 mArmedSerial 为 null，
            //   于是必然 re-arm 一次 —— 而这一次会把手机端**已经建好**的 CarLife 配件会话打掉
            //   （手机 UsbDeviceManager 记录 "Accessory mode enter timeout: true"），
            //   之后手机侧一个字节都不推。
            //   现在：先用当前节点直接 claim + 读；只有真的读不到数据（由 AOAConnectManager
            //   在 20 秒无字节时调用 forceReArm()）才升级为重发 ident + START 的完整流程。
            LogUtil.e(TAG, "already in accessory mode (manu=" + accessoryManu + ", serial="
                    + accessorySerial + "), claim current node without re-arm");
            // ★★ 2026-12-04 七修（对照 mukele 实测）：re-arm 后手机要约 1 秒才重枚举完，这段时间
            //   UsbManager 里还是**旧** device 对象（open+claim 都「成功」，但底层节点已失效，
            //   bulkTransfer 立刻 -1）。mukele 的做法是协商完直接 conn.close()，等**新枚举出来的
            //   设备对象**才 open+claim；我们旧实现在等不到新对象时「continue with current device」，
            //   于是永远在死节点上读到 -1。现在绝不 claim 旧对象：
            //   · 等够 AOA_REENUM_WAIT_MS 内继续等（返回 false，让看护循环下一秒再扫）；
            //   · 超时仍未重枚举 = 手机吞掉了 START_ACCESSORY，清掉 armed 记录让下一轮重新
            //     re-arm 一次（等价软件拔插），而不是去读一个已失效的会话。
            if (mUsbDevice.getDeviceId() == mArmedDeviceId) {
                long waited = System.currentTimeMillis() - mArmedAt;
                if (waited < AOA_REENUM_WAIT_MS) {
                    LogUtil.e(TAG, "phone is re-enumerating (deviceId still " + mArmedDeviceId
                            + ", waited " + waited + "ms), wait");
                } else {
                    // 手机把 START_ACCESSORY 吞了（实测一加 15 + OPPO 车联 Hub 就是这样）：
                    // re-arm 一辈子也不会重枚举，死等只会让界面永远停在「正在连接」。
                    // 标位后直接 claim 当前节点兜底，让读线程拿到真实读数（旧代码这里是清
                    // armed 再 re-arm，实测变成无限循环：re-arm → 等 10s → 清 → re-arm …）。
                    LogUtil.e(TAG, "phone did not re-enumerate in " + waited
                            + "ms, give up re-arm and claim current node (fallback)");
                    mAoaReArmExhausted = true;
                }
                if (!mAoaReArmExhausted) {
                    uninitUsbDevice();
                    return false;
                }
            }
            if (mUsbDevice.getDeviceId() != mArmedDeviceId) {
                // 枚举出了新设备对象（真的重枚举了）：兜底标志作废，下次从干净状态开始。
                mAoaReArmExhausted = false;
            }
            LogUtil.e(TAG, "already in accessory mode (device desc manu=" + accessoryManu
                    + "), already armed once, skip re-sending ident");
            if (numberProgress < 50) {
                numberProgress = 50;
                MsgHandlerCenter.dispatchMessage(CommonParams.MSG_CONNECT_CHANGE_PROGRESS_NUMBER, numberProgress, 0,
                        null);
            }
            LogUtil.d(TAG, "begin to read/write");
            // ★ 2026-12-03：配件模式下设备挂着「配件接口 + ADB 接口」两个接口，端点顺序
            //   也不保证 —— getInterface(0)+getEndpoint(索引) 抓错就 bulkTransfer 直接 -1
            //   （实测 AOAReadThread 第一次读就炸）。改按端点地址认配件接口/端点：
            //   0x81 bulk IN + 0x02 bulk OUT 是 AOA 配件接口的固定地址。
            UsbInterface aoaIntf = pickAoaInterface(mUsbDevice);
            if (aoaIntf != null) {
                mUsbInterface = aoaIntf;
            }
            try {
                boolean claimed = mUsbDeviceConnection.claimInterface(mUsbInterface, true);
                LogUtil.e(TAG, "claimInterface(iface " + mUsbInterface.getId() + ") = " + claimed);
            } catch (Exception e) {
                LogUtil.e(TAG, "claimInterface fail: " + e.getMessage());
            }
            // ★ 2026-12-03：端点不能靠固定地址 + 索引兜底。实测一加 15（pid 2d01）
            //   配件接口的端点对是 **0x81 / 0x01**（不是规范的 0x81 / 0x02），旧代码
            //   0x02 找不到就退回 getEndpoint(0)/getEndpoint(1) —— 换个机型接口顺序一变
            //   就会把 IN/OUT 读反，bulkTransfer 直接 -1。先按地址取，再按**方向 + BULK**
            //   取，两者都没有才算失败。
            mUsbEndpointIn = findEndpointByAddress(mUsbInterface, BULK_ENDPOINT_IN);
            mUsbEndpointOut = findEndpointByAddress(mUsbInterface, BULK_ENDPOINT_OUT);
            if (mUsbEndpointIn == null) {
                mUsbEndpointIn = findBulkByDirection(mUsbInterface, true);
                LogUtil.e(TAG, "bulk IN not at 0x81, picked by direction");
            }
            if (mUsbEndpointOut == null) {
                mUsbEndpointOut = findBulkByDirection(mUsbInterface, false);
                LogUtil.e(TAG, "bulk OUT not at 0x02, picked by direction");
            }
            LogUtil.e(TAG, "bulk endpoints: in=0x" + (mUsbEndpointIn != null
                    ? Integer.toHexString(mUsbEndpointIn.getAddress()) : "null")
                    + " out=0x" + (mUsbEndpointOut != null
                    ? Integer.toHexString(mUsbEndpointOut.getAddress()) : "null"));
            clearHalts();

            if (numberProgress < 60) {
                numberProgress = 60;
                MsgHandlerCenter.dispatchMessage(CommonParams.MSG_CONNECT_CHANGE_PROGRESS_NUMBER, numberProgress, 0,
                        null);
            }
            // ★ 2026-12-04 四修：泵绑 CarLife+ 端口组（7240/8240/9240/9241/9242/9340），
            //   让 CarLife+ 栈（CarlifePlusLink）连回环即可 —— 手机在 AOA 配件模式下
            //   由 Car+ 的 CarlifeCastManagerService 接管，与无线同一条协议。
            // ★ 2026-12-04 五修：端口段 +10000（17240 组）。车机上若跑着别的 CarLife
            //   车机端（com.baidu.carlifevehicle 等），它们占着 7240 组：我们 bind 失败后
            //   连回环会连到别人的泵 —— 手机数据别人读走、我们 outTotal 恒 0。
            AOAConnectManager.getInstance().setPlusPorts(true);
            AOAConnectManager.getInstance().setPortOffset(AOA_LOCAL_PORT_OFFSET);
            AOAConnectManager.getInstance().startSocketReadThread();
            if (numberProgress < 80) {
                numberProgress = 80;
                MsgHandlerCenter.dispatchMessage(CommonParams.MSG_CONNECT_CHANGE_PROGRESS_NUMBER, numberProgress, 0,
                        null);
            }
            try {
                Thread.sleep(SLEEP_TIME_MS);
            } catch (InterruptedException e) {
                e.printStackTrace();
            }
            // ★ 2026-12-04 四修：USB 走 CarLife+ 栈（泵 7240 组 ↔ CarlifePlusLink 连 127.0.0.1）。
            //   2026-12-03 曾按「手机在 AOA 下说老 protobuf」改回 SDK 原生 7200 组，但那条
            //   路径的 App 层协议（HU_INFO / 协议版本 / feature config）在这套 SDK 里根本
            //   没有调用者（CarlifeDeviceInfoManager / CarlifeProtocolVersionInfoManager
            //   全树无调用点），泵永远等不到首帧 → outTotal 恒 0、手机零字节。
            //   CarLife+ 栈是本仓已跑通无线投屏的完整实现，AOA 只是把 TCP 换成 USB bulk。
            try {
                CarLifePlusBridge.startAtLocalhost(AOA_LOCAL_PORT_OFFSET);
                LogUtil.e(TAG, "USB AOA: CarLife+ stack started on 127.0.0.1 ("
                        + (7240 + AOA_LOCAL_PORT_OFFSET) + " group)");
            } catch (Throwable t) {
                LogUtil.e(TAG, "USB AOA: start CarLife+ stack failed: " + t);
            }
            AOAConnectManager.getInstance().startAOAReadThread();
            numberProgress = 0;

            return true;
        }
    }

    /** ★ 2026-12-04 五修：AOA 泵的私有端口段偏移（17240 组），与 CarLifePlusLink 的 setPortOffset 一致。 */
    public static final int AOA_LOCAL_PORT_OFFSET = 10000;

    public void uninitUsbDevice() {
        LogUtil.d(TAG, "uninitUsbDevice");
        // 泵线程绑着回环端口且只 accept 一轮；USB 会话拆了就必须连泵一起停，
        // 否则下次 init 时旧线程还活着（或已死但引用在），新会话永远等不到 accept。
        try {
            AOAConnectManager.getInstance().stopSocketReadThread();
        } catch (Throwable ignored) {
        }
        try {
            if (mUsbDeviceConnection != null) {
                mUsbDeviceConnection.releaseInterface(mUsbInterface);
                mUsbDeviceConnection.close();
            }

            mUsbDevice = null;
            mUsbEndpointIn = null;
            mUsbEndpointOut = null;
            mUsbDeviceConnection = null;
        } catch (Exception ex) {
            LogUtil.e(TAG, "uninitUsbDevice fail");
        }
    }

    /** 按端点地址取 bulk 端点（配件接口的端点顺序不保证，按索引取会抓到哑端点 → bulkTransfer -1）。 */
    private static UsbEndpoint findEndpointByAddress(UsbInterface intf, int address) {
        if (intf == null) {
            return null;
        }
        for (int i = 0; i < intf.getEndpointCount(); i++) {
            UsbEndpoint ep = intf.getEndpoint(i);
            if (ep != null && ep.getAddress() == address
                    && ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                return ep;
            }
        }
        return null;
    }

    /**
     * 选 AOA 配件接口（带 0x81 bulk IN + 0x02 bulk OUT 端点对的那个）。
     * 配件模式下 OnePlus 等设备同时挂「Android Accessory Interface + ADB Interface」，
     * getInterface(0) 抓到 ADB 接口时 bulkTransfer 全部 -1（2026-12-03 实测踩坑）。
     */
    private static UsbInterface pickAoaInterface(UsbDevice device) {
        if (device == null) {
            return null;
        }
        // 1) 按 AOA 规范认接口：class/subclass/protocol = 0xFF/0xFF/0x00。
        //    配件模式下设备常同时挂「Accessory + ADB」两个 vendor 口，ADB 口是
        //    0xFF/0x42/0x01，按地址猜端点会把两者搞混（一加 15 实测：ADB 口是
        //    0x82/0x02，配件口是 0x81/0x01 —— 地址完全撞不上规范）。
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            if (intf.getInterfaceClass() == 0xFF
                    && intf.getInterfaceSubclass() == 0xFF
                    && intf.getInterfaceProtocol() == 0x00) {
                return intf;
            }
        }
        // 2) 退一步：同时带 bulk IN 与 bulk OUT 的接口。
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            if (findBulkByDirection(intf, true) != null && findBulkByDirection(intf, false) != null) {
                return intf;
            }
        }
        return null;
    }

    /** 按方向取 BULK 端点（IN = 地址 bit7 置位）。地址不符合规范时的唯一可靠依据。 */
    private static UsbEndpoint findBulkByDirection(UsbInterface intf, boolean in) {
        if (intf == null) {
            return null;
        }
        for (int i = 0; i < intf.getEndpointCount(); i++) {
            UsbEndpoint ep = intf.getEndpoint(i);
            if (ep != null && ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                boolean isIn = (ep.getAddress() & UsbConstants.USB_DIR_IN) != 0;
                if (isIn == in) {
                    return ep;
                }
            }
        }
        return null;
    }

    /**
     * USB 掉线/重枚举后重新认领设备与端点（2026-12-03）。
     * 手机端会周期性 reset USB（官方 App 日志里每隔十几秒一次），bulk 读失败后调本方法
     * 重开连接即可续传；若手机掉回普通模式（ptp_adb），再发一次 AOA 切换等重枚举。
     *
     * @return true = 端点已就绪可继续 bulkTransfer；false = 设备不在/已发起切换，稍后重试
     */
    /**
     * 看护循环（2026-12-03）：连接、端点都在，且设备列表里仍有配件设备，才算一条可用的 AOA 连接。
     * 三者任一不成立 —— 掉线、手机重新枚举、端点被系统回收 —— 都交给 AOAConnectThread 重扫重建。
     */
    public boolean isConnectionUsable() {
        if (mUsbDeviceConnection == null || mUsbEndpointIn == null || mUsbEndpointOut == null) {
            return false;
        }
        if (mUsbManager == null) {
            return false;
        }
        try {
            for (UsbDevice d : mUsbManager.getDeviceList().values()) {
                if (d.getVendorId() == VID_ACCESSORY) {
                    return true;
                }
            }
        } catch (Throwable t) {
            LogUtil.e(TAG, "isConnectionUsable fail: " + t.getMessage());
        }
        return false;
    }

    /**
     * USB 插拔事件入口（由 AOAAccessoryReceiver 调用）。
     * 手机每次重新枚举都会先 DETACH 再 ATTACH —— 原来接收器只打日志，连接就停在旧设备上，
     * 读线程在死连接上永远 ret=-1。这里掉线即清连接，看护循环随后重新 GET_PROTOCOL/ident/读。
     */
    public synchronized void onUsbDeviceEvent(boolean detached, String where) {
        if (detached) {
            LogUtil.e(TAG, "usb detached (" + where + "), dropping stale AOA connection and resetting session state");
            uninitUsbDevice();
            // 旧实现只关连接，ConnectClient.isConnecting 与进度会残留；下一次扫描在
            // scanUsbDevices() 的“already connecting”分支永久返回，手机因而再也收不到 AOA 切换。
            ConnectClient.getInstance().setIsConnecting(false);
            ConnectClient.getInstance().setIsConnected(false);
            initParams();
            isRequestPermission = false;
            // ★ 2026-12-18：不要重置 mArmedSerial。AOA 切换时手机会 DETACH→ATTACH 重枚举，
            //   重置后手机以配件模式重新枚举时 mArmedSerial 又变 null，导致"身份不是自己的"
            //   检测反复触发、关闭连接、再等退出……无限循环，CarLife 身份永远写不进去。
            //   mArmedSerial 只在 changeToAccessoryMode() 写入身份时设置，下次手机以普通模式
            //   接入时自然覆盖，不需要在 detach 时清空。
            mArmedDeviceId = -1;
            mArmedAt = 0L;
            mAoaReArmExhausted = false;
            mLastForceReArmAt = 0L;
            mOutBytesTotal = 0L;
            mInBytesTotal = 0L;
            mInFailCount = 0;
            mLastIoLogAt = 0L;
        } else {
            LogUtil.e(TAG, "usb attached (" + where + "), watchdog will rescan");
        }
    }

    /** 系统权限回执：成功后让下一轮扫描继续；拒绝后本次插入不再反复弹窗。 */
    public synchronized void onUsbPermissionResult(boolean granted) {
        LogUtil.e(TAG, "USB permission result = " + granted);
        if (granted) {
            isRequestPermission = false;
        }
    }

    public synchronized boolean reacquire() {
        try {
            UsbDevice dev = mUsbDevice;
            UsbDevice found = null;
            for (UsbDevice d : mUsbManager.getDeviceList().values()) {
                if (dev != null && dev.getSerialNumber() != null
                        && dev.getSerialNumber().equals(d.getSerialNumber())) {
                    found = d;
                    break;
                }
            }
            if (found == null) {
                for (UsbDevice d : mUsbManager.getDeviceList().values()) {
                    if (d.getVendorId() == VID_ACCESSORY) {
                        found = d;
                        break;
                    }
                }
            }
            if (found == null) {
                // ★ 2026-12-03：设备暂时不在列表里（手机正在重新枚举）也必须把连接清空。
                //   旧代码直接 return false，读线程继续在死连接上读，永远 -1。
                LogUtil.e(TAG, "reacquire: device not in list, dropping stale connection");
                uninitUsbDevice();
                return false;
            }
            try {
                if (mUsbDeviceConnection != null) {
                    mUsbDeviceConnection.close();
                }
            } catch (Throwable ignored) {
            }
            mUsbDeviceConnection = null;
            mUsbEndpointIn = null;
            mUsbEndpointOut = null;
            mUsbDevice = found;
            mUsbDeviceConnection = mUsbManager.openDevice(found);
            if (mUsbDeviceConnection == null) {
                LogUtil.e(TAG, "reacquire: openDevice returned null, dropping connection");
                uninitUsbDevice();
                return false;
            }
            if (!isAccessoryMode()) {
                // 手机退回了普通模式：这里只负责把它再切回配件模式。切完连接必然失效
                // （设备会重新枚举），清空连接交给看护循环从零重建账号。
                LogUtil.e(TAG, "reacquire: device back in normal mode, switching to AOA");
                changeToAccessoryMode();
                uninitUsbDevice();
                return false;
            }
            UsbInterface aoaIntf = pickAoaInterface(found);
            if (aoaIntf != null) {
                mUsbInterface = aoaIntf;
            }
            boolean claimed = mUsbDeviceConnection.claimInterface(mUsbInterface, true);
            if (!claimed) {
                LogUtil.e(TAG, "reacquire: claimInterface failed, dropping connection");
                uninitUsbDevice();
                return false;
            }
            mUsbEndpointIn = findEndpointByAddress(mUsbInterface, BULK_ENDPOINT_IN);
            mUsbEndpointOut = findEndpointByAddress(mUsbInterface, BULK_ENDPOINT_OUT);
            if (mUsbEndpointIn == null || mUsbEndpointOut == null) {
                mUsbEndpointIn = mUsbInterface.getEndpoint(BULK_ENDPOINT_IN_ADDRESS);
                mUsbEndpointOut = mUsbInterface.getEndpoint(BULK_ENDPOINT_OUT_ADDRESS);
            }
            if (mUsbEndpointIn == null || mUsbEndpointOut == null) {
                LogUtil.e(TAG, "reacquire: bulk endpoints not found, dropping connection");
                uninitUsbDevice();
                return false;
            }
            LogUtil.e(TAG, "reacquire OK: in=0x" + Integer.toHexString(mUsbEndpointIn.getAddress())
                    + " out=0x" + Integer.toHexString(mUsbEndpointOut.getAddress()));
            clearHalts();
            return true;
        } catch (Throwable t) {
            LogUtil.e(TAG, "reacquire fail: " + t.getMessage());
            return false;
        }
    }

    public int bulkTransferIn(byte[] data, int len) {
        int ret = -1;
        int cnt = len;
        int readLen = -1;
        int dataLen = 0;
        try {
            if (mUsbDeviceConnection == null || mUsbEndpointIn == null) {
                LogUtil.e(TAG, "mUsbDeviceConnection or mUsbEndpointIn is null");
                throw new IOException();
            }

            if (len <= AOA_MAX_BUFFER_BYTES) {
                ret = mUsbDeviceConnection.bulkTransfer(mUsbEndpointIn, data, len, BULK_TIMEOUT);
                if (ret < 0) {
                    LogUtil.e(TAG, "bulkTransferIn error 1: ret = " + ret);
                    throw new IOException();
                } else if (ret == 0) {
                    return 0;
                }
                dataLen = ret;
            } else {
                while (cnt > 0) {
                    readLen = cnt > AOA_MAX_BUFFER_BYTES ? AOA_MAX_BUFFER_BYTES : cnt;
                    ret = mUsbDeviceConnection.bulkTransfer(mUsbEndpointIn, mDataBuffer, readLen, BULK_TIMEOUT);
                    if (ret < 0) {
                        LogUtil.e(TAG, "bulkTransferIn error 2: ret = " + ret);
                        throw new IOException();
                    } else if (ret == 0) {
                        continue;
                    }
                    System.arraycopy(mDataBuffer, 0, data, dataLen, ret);
                    cnt -= ret;
                    dataLen += ret;
                }
            }

            if (dataLen != len) {
                LogUtil.e(TAG, "bulkTransferIn error 3: dataLen = " + dataLen + ", len = " + len);
                ret = -1;
                throw new IOException();
            }
            return dataLen;
        } catch (Exception e) {
            LogUtil.e(TAG, "bulkTransferIn catch exception");
            ConnectClient.getInstance().setIsConnected(false);
            e.printStackTrace();
            return -1;
        }

    }

    /**
     * ★ 2026-12-04 七修（对照 mukele）：单次 bulk 读，**允许短读**，供读线程自己累积。
     * 返回实际读到的字节数；0 = 本次超时无数据；<0 = 端点错误（不影响连接状态，由调用方
     * 按「连续多久没数据」判断是否丢会话）。
     *
     * 旧 bulkTransferIn 要求一次读满 len，且任何失败都 setIsConnected(false) —— 手机端
     * 刚被拉起时首包可能只有几个字节，于是被判成 error 3，会话被自己拆掉。
     */
    public int bulkTransferInSome(byte[] data, int offset, int len, int timeoutMs) {
        try {
            if (mUsbDeviceConnection == null || mUsbEndpointIn == null) {
                return -1;
            }
            if (data == null || len <= 0 || offset < 0 || offset + len > data.length) {
                return -1;
            }
            int chunk = Math.min(len, AOA_MAX_BUFFER_BYTES);
            byte[] buf = (offset == 0 && data.length >= chunk) ? data : mDataBuffer;
            int ret = mUsbDeviceConnection.bulkTransfer(mUsbEndpointIn, buf, chunk, timeoutMs);
            if (ret > 0) {
                mInBytesTotal += ret;
            } else {
                mInFailCount++;
            }
            logIo("in", ret);
            if (ret > 0 && buf != data) {
                System.arraycopy(buf, 0, data, offset, ret);
            }
            return ret;
        } catch (Throwable t) {
            LogUtil.e(TAG, "bulkTransferInSome fail: " + t.getMessage());
            return -1;
        }
    }

    public int bulkTransferOut(byte[] data, int len) {
        int ret = -1;
        int cnt = len;
        int readLen = -1;
        int dataLen = 0;
        try {
            if (mUsbDeviceConnection == null || mUsbEndpointOut == null) {
                LogUtil.e(TAG, "mUsbDeviceConnection or mUsbEndpointIn is null");
                throw new IOException();
            }

            if (len <= AOA_MAX_BUFFER_BYTES) {
                ret = mUsbDeviceConnection.bulkTransfer(mUsbEndpointOut, data, len, BULK_TIMEOUT);
                if (ret <= 0) {
                    LogUtil.e(TAG, "bulkTransferOut error 1: ret = " + ret);
                    throw new IOException();
                }
                dataLen = ret;
            } else {
                while (cnt > 0) {
                    readLen = cnt > AOA_MAX_BUFFER_BYTES ? AOA_MAX_BUFFER_BYTES : cnt;
                    System.arraycopy(data, dataLen, mDataBuffer, 0, readLen);
                    ret = mUsbDeviceConnection.bulkTransfer(mUsbEndpointOut, mDataBuffer, readLen, BULK_TIMEOUT);
                    if (ret <= 0) {
                        LogUtil.e(TAG, "bulkTransferOut error 2: ret = " + ret);
                        throw new IOException();
                    }
                    cnt -= ret;
                    dataLen += ret;
                }
            }

            mOutBytesTotal += dataLen;
            logIo("out", dataLen);
            if (dataLen != len) {
                LogUtil.e(TAG, "bulkTransferOut error 3: dataLen = " + dataLen + ", len = " + len);
                ret = -1;
                throw new IOException();
            }
            return dataLen;
        } catch (Exception e) {
            LogUtil.e(TAG, "bulkTransferOut catch exception");
            ConnectClient.getInstance().setIsConnected(false);
            e.printStackTrace();
            return -1;
        }
    }

    public synchronized int bulkTransferOut(byte[] head, int lenHead, byte[] msg, int lenMsg) {
        if (bulkTransferOut(head, lenHead) < 0) {
            LogUtil.e(TAG, "bulkTransferOut fail 1");
            return -1;
        }
        if (bulkTransferOut(msg, lenMsg) < 0) {
            LogUtil.e(TAG, "bulkTransferOut fail 2");
            return -1;
        }
        return lenHead + lenMsg;
    }

    public int controlTransferIn(int request, int value, int index, byte[] buffer) {
        if (mUsbDeviceConnection == null) {
            return -1;
        }
        return mUsbDeviceConnection.controlTransfer(UsbConstants.USB_DIR_IN | UsbConstants.USB_TYPE_VENDOR, request,
                value, index, buffer, buffer == null ? 0 : buffer.length, TIME_OUT);
    }

    public int controlTransferOut(int request, int value, int index, byte[] buffer) {
        if (mUsbDeviceConnection == null) {
            return -1;
        }
        return mUsbDeviceConnection.controlTransfer(UsbConstants.USB_DIR_OUT | UsbConstants.USB_TYPE_VENDOR, request,
                value, index, buffer, buffer == null ? 0 : buffer.length, TIME_OUT);
    }

    public boolean isAccessoryMode() {
        LogUtil.d(TAG, "isAccessoryMode");
        boolean flag = false;
        if (mUsbDevice == null) {
            return false;
        }

        int vid = mUsbDevice.getVendorId();
        int pid = mUsbDevice.getProductId();

        if ((vid == VID_ACCESSORY)) {
            switch (pid) {
                case PID_ACCESSORY_ONLY:
                case PID_ACCESSORY_ADB:
                case PID_ACCESSORY_AUDIO:
                case PID_ACCESSORY_AUDIO_ADB:
                case PID_ACCESSORY_AUDIO_BULK:
                case PID_ACCESSORY_AUDIO_ADB_BULK:
                    flag = true;
                    break;
                default:
                    break;
            }
        }
        if (flag) {
            LogUtil.e(TAG, "Android device attached in Accessory Mode");
        } else {
            LogUtil.e(TAG, "Android device attached not in Accessory Mode");
        }

        return flag;
    }

    public boolean changeToAccessoryMode() {
        LogUtil.d(TAG, "changeToAccessoryMode");
        if (mUsbDevice == null) {
            return false;
        }
        if (!getProtocolVersion()) {
            LogUtil.e(TAG, "Change Accessory Mode getProtocolVersion Fail");
            return false;
        }
        if (!sendIdentityStrings()) {
            LogUtil.e(TAG, "Change Accessory Mode sendIdentityStrings Fail");
            return false;
        }
        if (!startAccessoryMode()) {
            LogUtil.e(TAG, "Change Accessory Mode startAccessoryMode Fail");
            return false;
        }
        LogUtil.e(TAG, "Change Accessory Mode Success");
        // ★ 2026-12-04 七修（对照 mukele）：START_ACCESSORY 成功后手机立刻重枚举，本连接对象随即
        //   失效（在它上面 open/claim 能「成功」，但 bulkTransfer 恒 -1）。mukele 是协商完就
        //   conn.close()，等**新的** 18d1:xxxx 设备对象出现再 open+claim。这里也显式关掉。
        try {
            if (mUsbDeviceConnection != null) {
                mUsbDeviceConnection.close();
            }
        } catch (Throwable ignored) {
        }
        mUsbDeviceConnection = null;
        return true;
    }

    public boolean getProtocolVersion() {
        byte[] buffer = new byte[2];
        if (controlTransferIn(AOA_GET_PROTOCOL, 0, 0, buffer) < 0) {
            LogUtil.d(TAG, "get protocol version fail");
            return false;
        }

        int version = buffer[1] << 8 | buffer[0];
        if (version < 1 || version > 2) {
            LogUtil.e(TAG, "usb device not capable of AOA 1.0 or 2.0, version = " + version);
            return false;
        }
        LogUtil.e(TAG, "usb device AOA version is " + version);
        return true;
    }

    public boolean sendIdentityStrings() {
        if (controlTransferOut(AOA_SEND_IDENT, 0, 0, AOA_MANUFACTURER.getBytes()) < 0) {
            LogUtil.d(TAG, "send identity AOA_MANUFACTURER fail");
            return false;
        }
        if (controlTransferOut(AOA_SEND_IDENT, 0, 1, AOA_MODEL_NAME.getBytes()) < 0) {
            LogUtil.d(TAG, "send identity AOA_MODEL_NAME fail");
            return false;
        }
        if (controlTransferOut(AOA_SEND_IDENT, 0, 2, AOA_DESCRIPTION.getBytes()) < 0) {
            LogUtil.d(TAG, "send identity AOA_DESCRIPTION fail");
            return false;
        }
        if (controlTransferOut(AOA_SEND_IDENT, 0, 3, AOA_VERSION.getBytes()) < 0) {
            LogUtil.d(TAG, "send identity AOA_VERSION fail");
            return false;
        }
        if (controlTransferOut(AOA_SEND_IDENT, 0, 4, AOA_URI.getBytes()) < 0) {
            LogUtil.d(TAG, "send identity AOA_URI fail");
            return false;
        }
        if (controlTransferOut(AOA_SEND_IDENT, 0, 5, AOA_SERIAL_NUMBER.getBytes()) < 0) {
            LogUtil.d(TAG, "send identity AOA_SERIAL_NUMBER fail");
            return false;
        }
        LogUtil.e(TAG, "send indentity string success");
        return true;
    }

    public boolean startAccessoryMode() {
        if (controlTransferOut(AOA_START_ACCESSORY, 0, 0, null) < 0) {
            LogUtil.d(TAG, "start accessory mode fail");
            return false;
        }
        LogUtil.e(TAG, "start accessory mode success");
        return true;
    }

    /**
     * 软重连（2026-12-03）：对**已经**处于配件模式的设备再发一次
     * SEND_IDENT + START_ACCESSORY，强制手机重新枚举 USB。
     *
     * 为什么需要：手机端的 CarLife 服务（com.baidu.carlife）只在「检测到新的 CarLife
     * 配件接入」时启动。上一个车机端（CarMore）被杀掉后，手机仍停在 accessory 模式，
     * 系统不会再广播一次「插入」，于是手机端服务退出、手机关着 Car+ 的连接页等人点，
     * 而主机侧 bulk 读永远 -1 —— 现象就是六条 TCP 全 ESTABLISHED、零字节、黑屏。
     * 拔插数据线能解决，但用户不该被迫这么做，主机自己能触发重枚举。
     *
     * @return true = 已发出重枚举请求（随后 UsbDeviceConnection 会失效，等扫描重来）
     */
    public boolean reArmAccessory() {
        if (mUsbDeviceConnection == null) {
            LogUtil.e(TAG, "reArmAccessory skipped: no usb connection");
            return false;
        }
        boolean idOk = sendIdentityStrings();
        boolean startOk = startAccessoryMode();
        LogUtil.e(TAG, "reArmAccessory: ident=" + idOk + ", startAccessory=" + startOk);
        return startOk;
    }

    /**
     * 清端点 STALL（EPIPE）。手机端 accessory 上一次会话残留的 halt 会让 bulkTransfer
     * **立刻**返回 -1（不是超时 1500ms 之后），看起来像「手机一个字节都不推」，实际是端点被 stall。
     */
    public void clearHalts() {
        if (mUsbDeviceConnection == null) {
            return;
        }
        try {
            // 标准 USB CLEAR_FEATURE(ENDPOINT_HALT)：requestType=OUT|STANDARD|ENDPOINT，
            // bRequest=1(CLEAR_FEATURE)，wValue=0(ENDPOINT_HALT)，wIndex=端点地址。
            // USB_RECIP_ENDPOINT = 2（UsbConstants 没导出这个常量）。
            int reqType = UsbConstants.USB_DIR_OUT | UsbConstants.USB_TYPE_STANDARD | 2;
            if (mUsbEndpointIn != null) {
                int r = mUsbDeviceConnection.controlTransfer(reqType, 1, 0,
                        mUsbEndpointIn.getAddress(), null, 0, 1000);
                LogUtil.e(TAG, "clearHalt(in=0x" + Integer.toHexString(mUsbEndpointIn.getAddress())
                        + ") ret=" + r);
            }
            if (mUsbEndpointOut != null) {
                int r = mUsbDeviceConnection.controlTransfer(reqType, 1, 0,
                        mUsbEndpointOut.getAddress(), null, 0, 1000);
                LogUtil.e(TAG, "clearHalt(out=0x" + Integer.toHexString(mUsbEndpointOut.getAddress())
                        + ") ret=" + r);
            }
        } catch (Throwable t) {
            LogUtil.e(TAG, "clearHalts fail: " + t.getMessage());
        }
    }

    public void resetUsb() {
        // ★ 2026-12-03 禁用：这是给百度 NCM 硬件写的 USB_RESET。普通车机上它会把
        //   USB 总线上的手机直接踢下线 —— 实测 DETACH/ATTACH 循环、AOA 会话反复重建。
        //   调用方（AOAConnectManager.uninit / initUsbDevice 异常路径）在失败时清场用，
        //   但「清场」不该拆物理链路。留空实现，日志保底。
        LogUtil.e(TAG, "resetUsb skipped (was writing USB_RESET to NCM node)");
    }

    private String getTestCarlifeCmdMessage() {
        if (TEST_MSG_NUM >= TOTAL_TEST_MSG_NUM) {
            return null;
        }
        char c = (char) ('a' + (TEST_MSG_NUM % 26));

        String ts = "Msg Num:" + Integer.toString(TEST_MSG_NUM);
        int len = TEST_MAX_BUFFER_BYTES - ts.length();
        StringBuffer sb = new StringBuffer(ts);
        for (int j = 0; j < len; ++j) {
            sb.append(c);
        }
        ++TEST_MSG_NUM;
        return sb.substring(0);
    }

    private void startWriteThread() {
        mWriteThread = new Thread() {
            public void run() {
                int cnt = -1;
                int ret = -1;
                String str = null;
                byte[] data = null;
                long mStartTime = SystemClock.elapsedRealtime();
                while (true) {
                    try {
                        str = getTestCarlifeCmdMessage();
                        if (str == null) {
                            break;
                        }
                        LogUtil.d(TAG, "write data: " + str.substring(0, 20));
                        data = str.getBytes();
                        ret = bulkTransferOut(data, TEST_MAX_BUFFER_BYTES);
                        if (ret != TEST_MAX_BUFFER_BYTES) {
                            LogUtil.e(TAG, "write data error, ret = " + ret);
                            return;
                        }
                        ++cnt;
                    } catch (Exception e) {
                        LogUtil.e(TAG, "get exception when write");
                        LogUtil.e(TAG, e.toString());
                        e.printStackTrace();
                        break;
                    }
                }
                long mEndTime = SystemClock.elapsedRealtime();
                LogUtil.e(TAG, "Cnt = " + cnt);
                LogUtil.e(TAG, "Write Time = " + (mEndTime - mStartTime));
            }
        };

        mWriteThread.setName("WriteThread");
        mWriteThread.start();
    }

    private void startReadThread() {
        mReadThread = new Thread() {
            public void run() {
                try {
                    LogUtil.e(TAG, "sleep 1s before read...");
                    sleep(1000);
                } catch (InterruptedException e) {
                    e.printStackTrace();
                }
                byte[] data = new byte[TEST_MAX_BUFFER_BYTES];
                int ret = -1;
                int cnt = -1;
                String str = null;
                long mStartTime = SystemClock.elapsedRealtime();
                while (true) {
                    try {
                        ret = bulkTransferIn(data, TEST_MAX_BUFFER_BYTES);
                        if (ret != TEST_MAX_BUFFER_BYTES) {
                            LogUtil.e(TAG, "read data error, ret = " + ret);
                            return;
                        }
                        ++cnt;
                        if (cnt >= TOTAL_TEST_MSG_NUM) {
                            long mEndTime = SystemClock.elapsedRealtime();
                            LogUtil.e(TAG, "Read Time = " + (mEndTime - mStartTime));
                        }
                        str = new String(data);
                        LogUtil.d(TAG, "read data:" + cnt + ":" + ret + ":" + str.substring(0, 20));
                    } catch (Exception e) {
                        LogUtil.e(TAG, "get exception when read");
                        LogUtil.e(TAG, e.toString());
                        e.printStackTrace();
                        break;
                    }
                }
            }
        };

        mReadThread.setName("ReadThread");
        mReadThread.start();
    }

}
