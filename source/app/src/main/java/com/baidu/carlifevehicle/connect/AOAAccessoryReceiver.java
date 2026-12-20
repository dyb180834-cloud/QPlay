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

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Handler;
import com.baidu.carlifevehicle.util.LogUtil;

public class AOAAccessoryReceiver extends BroadcastReceiver {

    private static final String TAG = "AOAAccessoryReceiver";

    public static final String ACTION_USB_PERMISSION = "com.baidu.carlifevehicle.connect.USB_PERMISSION";

    private Context mContext = null;
    private Handler mHandler = null;

    public AOAAccessoryReceiver() {

    }

    public AOAAccessoryReceiver(Context context, Handler handler) {
        mContext = context;
        mHandler = handler;
    }

    public void registerReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        filter.addAction(ACTION_USB_PERMISSION);
        mContext.registerReceiver(this, filter);
    }

    public void unregisterReceiver() {
        mContext.unregisterReceiver(this);
    }

    /** AOA 配件判定：Google AOA VID + 配件 PID（含 audio/adb 变体）。 */
    private static boolean isAoaAccessory(UsbDevice device) {
        if (device.getVendorId() != 0x18D1) {
            return false;
        }
        int pid = device.getProductId();
        return pid == 0x2D00 || pid == 0x2D01 || pid == 0x2D02
                || pid == 0x2D03 || pid == 0x2D04 || pid == 0x2D05;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        // TODO Auto-generated method stub
        String action = intent.getAction();
        LogUtil.e(TAG, action);
        try {
            if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                UsbDevice attached = (UsbDevice) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                LogUtil.e(TAG, "USB Device Attached " + (attached == null ? "null"
                        : (Integer.toHexString(attached.getVendorId()) + ":"
                        + Integer.toHexString(attached.getProductId()))));
                // ★ 2026-12-03：原来只打日志。掉线后没人清连接，读线程在死连接上永远 -1。
                AOAHostSetup.getInstance().onUsbDeviceEvent(false, "broadcast");
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                // ★ 2026-12-18：只有 AOA 配件（手机 18d1:2d0x）拔出才断开。
                //   车机自己的 USB 外设（如内置 SD 读卡器 067b:2731）被 init.rc
                //   周期性重启总线时同样会发系统级 DETACHED 广播，不过滤会把健康的
                //   CarLife+ 会话误杀并退回首页（内核 dmesg 实证：手机 3-1 从未掉线）。
                UsbDevice detached = (UsbDevice) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (detached != null && !isAoaAccessory(detached)) {
                    LogUtil.e(TAG, "USB Device Detached (non-AOA vid="
                            + Integer.toHexString(detached.getVendorId()) + ":pid="
                            + Integer.toHexString(detached.getProductId()) + ") — ignore");
                    return;
                }
                LogUtil.e(TAG, "USB Device Detached");
                AOAHostSetup.getInstance().onUsbDeviceEvent(true, "broadcast");
            } else if (ACTION_USB_PERMISSION.equals(action)) {
                synchronized (this) {
                    UsbDevice device = (UsbDevice) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                    if (device == null) {
                        return;
                    }
                    LogUtil.d(TAG, device.toString());
                    boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                    if (granted) {
                        LogUtil.d(TAG, "permission success");
                    } else {
                        LogUtil.d(TAG, "permission denied");
                    }
                    AOAHostSetup.getInstance().onUsbPermissionResult(granted);
                }
            }
        } catch (Exception e) {
            LogUtil.d(TAG, "get unknow exception");
            e.printStackTrace();
        }
    }
}