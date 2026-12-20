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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import com.baidu.carlifevehicle.CommonParams;
import com.baidu.carlifevehicle.util.ByteConvert;
import com.baidu.carlifevehicle.util.LogUtil;
import android.content.Context;

/**
 * AOA Connection Manager, Responsible for the AOA connection process.
 */
public class AOAConnectManager {

    private static final String TAG = "AOAConnectManager";
    private static AOAConnectManager mInstance = null;
    private Context mContext = null;
    private static final String AOA_CONNECT_THREAD_NAME = "AOAConnectThread";
    private static final String AOA_READ_THREAD_NAME = "AOAReadThread";
    private static final String SOCKET_READ_THREAD_NAME = "SocketReadThread";
    private static final int SLEEP_TIME_MS = 1000;
    private static final int LEN_OF_MSG_HEAD = 8;

    private static final int SEND_BUFFER_SIZE = 320 * 1024;
    private static final int RECEIVE_BUFFER_SIZE = 320 * 1024;
    
    private static final int AOA_MAX_BYTES = 64 * 1024 * 1024;

    private AOAConnectThread mAOAConnectThread = null;
    private AOAReadThread mAOAReadThread = null;

    /** true = 泵监听 CarLife+ 端口组（7240…），false = 老 protobuf 端口组（7200…）。 */
    private static boolean sPlusPorts = false;
    /** ★ 2026-12-04 五修：AOA 泵端口段偏移，避开别的 CarLife 车机端 App 占用的 7240 组。 */
    private static int sPortOffset = 0;

    private SocketReadThread mSocketReadThread = null;
    private SocketReadThread mSocketReadVideoThread = null;
    private SocketReadThread mSocketReadAudioThread = null;
    private SocketReadThread mSocketReadAudioTTSThread = null;
    private SocketReadThread mSocketReadAudioVRThread = null;
    private SocketReadThread mSocketReadTouchThread = null;

    public static AOAConnectManager getInstance() {
        if (null == mInstance) {
            synchronized (AOAConnectManager.class) {
                if (null == mInstance) {
                    mInstance = new AOAConnectManager();
                }
            }
        }
        return mInstance;
    }

    private AOAConnectManager() {
    }

    public void init(Context context) {
        LogUtil.d(TAG, "init");
        mContext = context;

        AOAHostSetup.getInstance().init(mContext);
    }

    public void uninit() {
        LogUtil.d(TAG, "uninit");
        stopAOAReadThread();
        stopSocketReadThread();
        AOAHostSetup.getInstance().uninitUsbDevice();
        if (ConnectManager.getInstance().getConnectType() == ConnectManager.CONNECTED_BY_AOA) {
            AOAHostSetup.getInstance().resetUsb();
        }
    }

    /**
     * 有线扫描轮询线程是否在跑（0.7.16 报障分诊用）。
     *
     * <p>CarLink 有线认线靠 {@code AOAConnectThread} 每秒 {@code scanUsbDevices()} 读
     * {@code UsbManager.getDeviceList()}；这条线程没起来时，插线期间日志里不会出现任何
     * {@code device count / vid / pid} 行 —— 与「车机根本没枚举到手机」的表现完全一样。
     * 设备信息报告据此区分两种情况，避免继续按物理接触不良排查。
     */
    public boolean isConnectThreadRunning() {
        AOAConnectThread t = mAOAConnectThread;
        return t != null && t.isAlive();
    }

    public void startAOAConnectThread() {
        try {
            // ★ 2026-12-03：幂等。startConnectThread() 有两个入口 —— ConnectService.onCreate
            //   （绑定成功就起）和 CarLifeManager.startConnect()（用户点「打开投屏」）。两边都调
            //   会起两条 AOAConnectThread 抢同一台 USB 设备：一条正在 changeToAccessoryMode，
            //   另一条同时 openDevice + claimInterface，结果是互踢、永远进不了 accessory 模式。
            if (null != mAOAConnectThread && mAOAConnectThread.isAlive()) {
                LogUtil.d(TAG, "AOAConnectThread already running, skip");
                return;
            }
            mAOAConnectThread = new AOAConnectThread();
            mAOAConnectThread.start();
        } catch (Exception e) {
            LogUtil.e(TAG, "Start AOAConnectThread Fail");
            e.printStackTrace();
        }
    }

    public void stopAOAConnectThread() {
        LogUtil.d(TAG, "stopAOAConnectThread");
        try {
            if (null != mAOAConnectThread) {
                mAOAConnectThread.cancel();
                mAOAConnectThread = null;
            }
        } catch (Exception e) {
            LogUtil.e(TAG, "Stop AOAConnectThread Fail");
            e.printStackTrace();
        }
    }

    public void startAOAReadThread() {
        try {
            // ★ 2026-12-03：幂等。看护循环重建连接时会再调一次，旧代码直接 new 第二条
            //   读线程 —— 两条线程抢同一个 bulk IN 端点，数据被撕成两半。
            if (mAOAReadThread != null) {
                LogUtil.e(TAG, "AOAReadThread already running, skip re-create");
                return;
            }
            mAOAReadThread = new AOAReadThread();
            mAOAReadThread.start();
        } catch (Exception e) {
            LogUtil.e(TAG, "Start AOAReadThread Fail");
            e.printStackTrace();
        }
    }

    public void stopAOAReadThread() {
        try {
            if (null != mAOAReadThread) {
                mAOAReadThread.cancel();
                mAOAReadThread = null;
            }
        } catch (Exception e) {
            LogUtil.e(TAG, "Stop AOAReadThread Fail");
            e.printStackTrace();
        }
    }

    /**
     * ★ 2026-12-04：泵的本地端口组切换。
     *  - false = 老 protobuf 栈（7200/8200/9200/9201/9202/9300，SDK 原生）；
     *  - true  = CarLife+ 栈（7240/8240/9240/9241/9242/9340，与 CarlifeChannel 端口一致）。
     * USB 帧格式两套完全相同（8B 头 = BE 通道号 + BE 总长），所以只换端口即可。
     */
    public void setPlusPorts(boolean plus) {
        if (sPlusPorts == plus && mSocketReadThread != null) {
            return;
        }
        stopSocketReadThread();
        sPlusPorts = plus;
        LogUtil.e(TAG, "AOA pump port set = " + (plus ? "CarLife+ (7240 group)" : "legacy (7200 group)"));
    }

    /**
     * ★ 2026-12-04 五修：泵端口段偏移（AOA 用 +10000 = 17240 组）。
     * 车机上若同时装着百度 CarLife 车机版（com.baidu.carlifevehicle）之类的第三方车机端，
     * 它们会先 bind 7240/8240/…：我们 bind 失败后，CarlifePlusLink 连回环时反而连到
     * **别人的泵**（实测手机数据被别人读走，我们 outTotal 恒 0、六通道全 0 字节）。
     * 偏移一段私有端口就能彻底隔离，CarlifePlusLink 侧用 setPortOffset 对齐。
     */
    public void setPortOffset(int offset) {
        if (sPortOffset == offset && mSocketReadThread != null) {
            return;
        }
        stopSocketReadThread();
        sPortOffset = offset;
        LogUtil.e(TAG, "AOA pump port offset = +" + offset);
    }

    public void startSocketReadThread() {
        try {
            // ★ 2026-12-03 幂等：广播接收器和扫描线程都会走到 initUsbDevice → 这里。
            //   第二次进来时 uninitUsbDevice 又不停这些线程，ServerSocket(7200/…) 全
            //   EADDRINUSE → 六条读线程全建失败 → AOA 桥断 → 黑屏。已建就跳过。
            // ★ 2026-12-04 五修：原来是「非 null 就跳过」，但泵线程 accept 一次客户端后
            //   读完就退出（线程死、引用还在）—— 之后的每一轮都连到一个没人 accept 的
            //   ServerSocket 上，握手永远发不出去（实测 Round 6…16 could not be established）。
            //   现在按「线程是否还活着」判断，死了就重建。
            if (mSocketReadThread != null && mSocketReadThread.isAlive()) {
                LogUtil.e(TAG, "SocketReadThreads already alive, skip re-create");
                return;
            }
            if (mSocketReadThread != null) {
                LogUtil.e(TAG, "AOA pump threads are dead, recreating them");
                stopSocketReadThread();
            }
            int pCmd = (sPlusPorts ? 7240 : CommonParams.SOCKET_LOCALHOST_PORT) + sPortOffset;
            int pVideo = (sPlusPorts ? 8240 : CommonParams.SOCKET_VIDEO_LOCALHOST_PORT) + sPortOffset;
            int pAudio = (sPlusPorts ? 9240 : CommonParams.SOCKET_AUDIO_LOCALHOST_PORT) + sPortOffset;
            int pTts = (sPlusPorts ? 9241 : CommonParams.SOCKET_AUDIO_TTS_LOCALHOST_PORT) + sPortOffset;
            int pVr = (sPlusPorts ? 9242 : CommonParams.SOCKET_AUDIO_VR_LOCALHOST_PORT) + sPortOffset;
            int pTouch = (sPlusPorts ? 9340 : CommonParams.SOCKET_TOUCH_LOCALHOST_PORT) + sPortOffset;
            LogUtil.e(TAG, "AOA pump listening on " + pCmd + "/" + pVideo + "/" + pAudio + "/"
                    + pTts + "/" + pVr + "/" + pTouch + " (plus=" + sPlusPorts
                    + ", offset=+" + sPortOffset + ")");

            mSocketReadThread = new SocketReadThread(pCmd, CommonParams.SERVER_SOCKET_NAME);
            mSocketReadThread.start();

            mSocketReadVideoThread = new SocketReadThread(pVideo, CommonParams.SERVER_SOCKET_VIDEO_NAME);
            mSocketReadVideoThread.start();

            mSocketReadAudioThread = new SocketReadThread(pAudio, CommonParams.SERVER_SOCKET_AUDIO_NAME);
            mSocketReadAudioThread.start();

            mSocketReadAudioTTSThread = new SocketReadThread(pTts, CommonParams.SERVER_SOCKET_AUDIO_TTS_NAME);
            mSocketReadAudioTTSThread.start();

            mSocketReadAudioVRThread = new SocketReadThread(pVr, CommonParams.SERVER_SOCKET_AUDIO_VR_NAME);
            mSocketReadAudioVRThread.start();

            mSocketReadTouchThread = new SocketReadThread(pTouch, CommonParams.SERVER_SOCKET_TOUCH_NAME);
            mSocketReadTouchThread.start();
        } catch (Exception e) {
            LogUtil.e(TAG, "Start SocketRead Thread Fail");
            e.printStackTrace();
        }
    }

    public void stopSocketReadThread() {
        try {
            if (null != mSocketReadThread) {
                mSocketReadThread.cancel();
                mSocketReadThread = null;
            }

            if (null != mSocketReadVideoThread) {
                mSocketReadVideoThread.cancel();
                mSocketReadVideoThread = null;
            }

            if (null != mSocketReadAudioThread) {
                mSocketReadAudioThread.cancel();
                mSocketReadAudioThread = null;
            }

            if (null != mSocketReadAudioTTSThread) {
                mSocketReadAudioTTSThread.cancel();
                mSocketReadAudioTTSThread = null;
            }

            if (null != mSocketReadAudioVRThread) {
                mSocketReadAudioVRThread.cancel();
                mSocketReadAudioVRThread = null;
            }

            if (null != mSocketReadTouchThread) {
                mSocketReadTouchThread.cancel();
                mSocketReadTouchThread = null;
            }

        } catch (Exception e) {
            LogUtil.e(TAG, "Stop SocketRead Thread Fail");
            e.printStackTrace();
        }
    }

    private class AOAConnectThread extends Thread {
        private boolean isRunning = false;

        public AOAConnectThread() {
            LogUtil.d(TAG, "AOAConnectThread Created");
            setName(AOA_CONNECT_THREAD_NAME);
        }

        public void cancel() {
            isRunning = false;
        }

        @Override
        public void run() {
            isRunning = true;
            LogUtil.d(TAG, "Begin to connect carlife by AOA");
            AOAHostSetup.getInstance().initParams();
            try {
                // ★ 2026-12-03：常驻看护循环。原来 scanUsbDevices() 首次成功就 break，
                //   之后掉线、手机重新枚举、端点被回收全都没人管，读线程在死连接上永远 -1。
                //   现在只有「连接确实可用」才跳过扫描，其余每秒重建一次（scanUsbDevices 自己
                //   会做 GET_PROTOCOL/ident/START_ACCESSORY 与 claim+读线程的完整初始化）。
                while (true) {
                    if (!isRunning) {
                        LogUtil.e(TAG, "Carlife Connect Cancled");
                        return;
                    }
                    if (!AOAHostSetup.getInstance().isConnectionUsable()) {
                        AOAHostSetup.getInstance().scanUsbDevices();
                    }
                    sleep(SLEEP_TIME_MS);
                }
            } catch (Exception e) {
                LogUtil.e(TAG, "Exception when connect carlife by AOA");
                e.printStackTrace();
            }
        }
    }

    /**
     * ★ 2026-12-04 七修（对照 mukele 的 AOA 读线程）：
     *  · 单次 bulk 读 300ms 超时，允许短读，由读线程自己累积到 8 字节帧头 / lenMsg 字节 body；
     *  · 手机端 CarLife 服务被 accessory 广播拉起需要几秒，前 AOA_SILENT_GRACE_MS 内读不到数据
     *    只退避、不清连接、不 reacquire；
     *  · 超过 AOA_SILENT_DROP_MS 一个字节都没有，才丢弃会话交给看护循环从头重建。
     */
    private static final int AOA_READ_TIMEOUT_MS = 300;
    private static final int AOA_MAX_IDLE_READS = 10;
    private static final long AOA_SILENT_GRACE_MS = 15000L;
    private static final long AOA_SILENT_DROP_MS = 60000L;

    private class AOAReadThread extends Thread {
        private boolean isRunning = false;

        private byte[] msg = new byte[LEN_OF_MSG_HEAD];
        private byte[] msgHead = new byte[LEN_OF_MSG_HEAD];
        private int typeMsg = -1;
        private int lenMsg = -1;
        private int ret = -1;
        /** 连续读失败次数（2026-12-03）：只在连续失败时才重置端点，避免忙循环拆会话。 */
        private int miss = 0;

        public AOAReadThread() {
            LogUtil.d(TAG, "ReadThread Created");
            setName(AOA_READ_THREAD_NAME);
        }

        public void cancel() {
            isRunning = false;
        }

        /** 退避等待；返回 false = 线程已取消。 */
        private boolean sleepQuietly(long ms) {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException e) {
                return false;
            }
            return isRunning;
        }

        /**
         * 读满 len 字节（允许短读累积，对照 mukele）。返回 false = 端点错误 / 超过 AOA_MAX_IDLE_READS
         * 次 300ms 空等 / 线程取消。空等不算错：主循环据此判断「手机端还没开始推流」。
         */
        private boolean readFully(byte[] buf, int len) {
            int got = 0;
            int idle = 0;
            while (isRunning && got < len) {
                int n = AOAHostSetup.getInstance().bulkTransferInSome(buf, got, len - got, AOA_READ_TIMEOUT_MS);
                if (n < 0) {
                    return false;
                }
                if (n == 0) {
                    if (got == 0) {
                        return false;
                    }
                    idle++;
                    if (idle >= AOA_MAX_IDLE_READS) {
                        LogUtil.e(TAG, "readFully: body stalled at " + got + "/" + len + " bytes, give up");
                        return false;
                    }
                    continue;
                }
                got += n;
                idle = 0;
            }
            return got == len;
        }

        @Override
        public void run() {
            isRunning = true;
            long silentSince = System.currentTimeMillis();
            LogUtil.d(TAG, "Begin to read data by AOA");
            try {
                while (isRunning) {
                    if (!isRunning) {
                        LogUtil.e(TAG, "read data cancled");
                        return;
                    }

                    // ★ 2026-12-04 七修（对照 mukele）：读满 8 字节帧头，允许短读累积、单次 300ms 超时。
                    //   读不到数据**不算错误**：手机端 CarLife 服务被 accessory 广播拉起要几秒，
                    //   前 AOA_SILENT_GRACE_MS 内只退避；过了宽限才 reacquire；再拖到
                    //   AOA_SILENT_DROP_MS 才丢会话交给看护循环。旧实现 miss==3（约 5 秒）就
                    //   reacquire，每次都在手机刚拉起时把会话拆掉 —— 永远等不到第一帧。
                    if (!readFully(msgHead, LEN_OF_MSG_HEAD)) {
                        if (!isRunning) {
                            return;
                        }
                        miss++;
                        long silentMs = System.currentTimeMillis() - silentSince;
                        if (miss == 1) {
                            LogUtil.e(TAG, "AOA read got no data yet, clearing endpoint halt");
                            AOAHostSetup.getInstance().clearHalts();
                        }
                        if (!AOAHostSetup.getInstance().isConnectionUsable()) {
                            LogUtil.e(TAG, "AOA connection is gone, read thread exits for re-init");
                            return;
                        }
                        if (silentMs < AOA_SILENT_GRACE_MS) {
                            LogUtil.e(TAG, "no bytes yet (" + silentMs + "ms, miss " + miss
                                    + "), keep waiting for phone-side CarLife service");
                            if (!sleepQuietly(200)) {
                                return;
                            }
                            continue;
                        }
                        if (miss % 10 == 0) {
                            LogUtil.e(TAG, "still no bytes for " + silentMs + "ms, reacquiring USB");
                            AOAHostSetup.getInstance().reacquire();
                        }
                        if (silentMs > AOA_SILENT_DROP_MS) {
                            miss = 0;
                            // ★ 2026-12-04 九修：读满宽限期仍零字节时**绝不再发 ident/START**。
                            //   实测（车机 18:03）在已处于配件模式下重发 SEND_STRING+START 会让手机
                            //   重新走一次 accessory 握手而这次没有 App 接管，手机报
                            //   "Accessory handshake timeout" 并把整台设备的配件会话打坏
                            //   （之后连 bulk OUT 都 STALL）。这里只丢本地连接，让看护循环
                            //   重新 openDevice + claim 当前节点即可。
                            LogUtil.e(TAG, "no bytes for " + silentMs
                                    + "ms, dropping AOA session for a clean re-init (no re-arm)");
                            AOAHostSetup.getInstance().uninitUsbDevice();
                            return;
                        }
                        if (!sleepQuietly(200)) {
                            return;
                        }
                        continue;
                    }
                    miss = 0;
                    silentSince = System.currentTimeMillis();
                    miss = 0;
                    typeMsg = ByteConvert.bytesToInt(new byte[] { msgHead[0], msgHead[1], msgHead[2], msgHead[3] });
                    lenMsg = ByteConvert.bytesToInt(new byte[] { msgHead[4], msgHead[5], msgHead[6], msgHead[7] });
                    LogUtil.d(TAG, "typeMsg = " + typeMsg + ", lenMsg = " + lenMsg);

                    if (typeMsg < 1 || typeMsg > 6 || lenMsg < 8 || lenMsg > AOA_MAX_BYTES) {
                        LogUtil.e(TAG, "typeMsg or lenMsg is error, reacquiring USB");
                        ConnectClient.getInstance().setIsConnected(false);
                        if (!AOAHostSetup.getInstance().reacquire()) {
                            try {
                                Thread.sleep(1000);
                            } catch (InterruptedException e) {
                                return;
                            }
                        }
                        continue;
                    }

                    if (msg.length < lenMsg) {
                        msg = new byte[lenMsg];
                    }

                    if (!readFully(msg, lenMsg)) {
                        LogUtil.e(TAG, "body read failed, reacquiring USB");
                        if (!AOAHostSetup.getInstance().reacquire()) {
                            if (!sleepQuietly(1000)) {
                                return;
                            }
                        }
                        continue;
                    }

                    switch (typeMsg) {
                        case CommonParams.MSG_CHANNEL_ID:
                            writeToPump(mSocketReadThread, msg, lenMsg);
                            break;
                        case CommonParams.MSG_CHANNEL_ID_VIDEO:
                            writeToPump(mSocketReadVideoThread, msg, lenMsg);
                            break;
                        case CommonParams.MSG_CHANNEL_ID_AUDIO:
                            writeToPump(mSocketReadAudioThread, msg, lenMsg);
                            break;
                        case CommonParams.MSG_CHANNEL_ID_AUDIO_TTS:
                            writeToPump(mSocketReadAudioTTSThread, msg, lenMsg);
                            break;
                        case CommonParams.MSG_CHANNEL_ID_AUDIO_VR:
                            writeToPump(mSocketReadAudioVRThread, msg, lenMsg);
                            break;
                        case CommonParams.MSG_CHANNEL_ID_TOUCH:
                            writeToPump(mSocketReadTouchThread, msg, lenMsg);
                            break;
                        default:
                            LogUtil.e(TAG, "AOAReadThread typeMsg error");
                            break;
                    }
                }
            } catch (Exception e) {
                LogUtil.e(TAG, "Exception when read data by AOA");
                e.printStackTrace();
            } finally {
                // ★ 2026-12-03：读线程无论怎么退出都要把引用清空。否则
                //   startAOAReadThread() 的幂等守卫会把看护循环重建出来的
                //   「新读线程」永远挡在门外 —— 就是拔插后彻底僵死的直接原因。
                if (mAOAReadThread == this) {
                    mAOAReadThread = null;
                    LogUtil.e(TAG, "AOAReadThread exited, reference cleared");
                }
            }
        }
    }

    /**
     * ★ 2026-12-04：泵线程的引用随时可能被 uninitUsbDevice / 线程自清置成 null。
     * 直接 mSocketReadThread.writeData(...) 会在那个窗口抛 NPE，把整个 AOA 读线程打死
     * （随后看护循环重建、再被打死，表现为「USB 一连就断」）。这里兜住并只丢这一帧。
     */
    private void writeToPump(SocketReadThread pump, byte[] data, int len) {
        if (pump == null) {
            LogUtil.e(TAG, "pump thread is gone, drop one RX frame (" + len + "B)");
            return;
        }
        pump.writeData(data, 0, len);
    }

    private class SocketReadThread extends Thread {
        private ServerSocket mServerSocket = null;
        private boolean isRunning = false;
        private int mSocketPort = -1;
        private String mSocketName = null;
        private String mThreadName = null;

        private Socket mSocket = null;
        private BufferedInputStream mInputStream = null;
        private BufferedOutputStream mOutputStream = null;

        private int lenMsgHead = -1;
        private int lenMsgData = -1;
        private int lenMsg = -1;

        private byte[] msg = new byte[CommonParams.MSG_VIDEO_HEAD_SIZE_BYTE];
        private byte[] head = new byte[LEN_OF_MSG_HEAD];

        public SocketReadThread(int port, String name) {
            try {
                mThreadName = name + SOCKET_READ_THREAD_NAME;
                setName(mThreadName);
                LogUtil.d(TAG, "Create " + mThreadName);

                mSocketPort = port;
                mSocketName = name;
                mServerSocket = new ServerSocket(mSocketPort);
                isRunning = true;

                if (mSocketName.equals(CommonParams.SERVER_SOCKET_NAME)) {
                    System.arraycopy(ByteConvert.intToBytes(CommonParams.MSG_CHANNEL_ID), 0, head, 0, 4);
                } else if (mSocketName.equals(CommonParams.SERVER_SOCKET_VIDEO_NAME)) {
                    System.arraycopy(ByteConvert.intToBytes(CommonParams.MSG_CHANNEL_ID_VIDEO), 0, head, 0, 4);
                } else if (mSocketName.equals(CommonParams.SERVER_SOCKET_AUDIO_NAME)) {
                    System.arraycopy(ByteConvert.intToBytes(CommonParams.MSG_CHANNEL_ID_AUDIO), 0, head, 0, 4);
                } else if (mSocketName.equals(CommonParams.SERVER_SOCKET_AUDIO_TTS_NAME)) {
                    System.arraycopy(ByteConvert.intToBytes(CommonParams.MSG_CHANNEL_ID_AUDIO_TTS), 0, head, 0, 4);
                } else if (mSocketName.equals(CommonParams.SERVER_SOCKET_AUDIO_VR_NAME)) {
                    System.arraycopy(ByteConvert.intToBytes(CommonParams.MSG_CHANNEL_ID_AUDIO_VR), 0, head, 0, 4);
                } else if (mSocketName.equals(CommonParams.SERVER_SOCKET_TOUCH_NAME)) {
                    System.arraycopy(ByteConvert.intToBytes(CommonParams.MSG_CHANNEL_ID_TOUCH), 0, head, 0, 4);
                }
            } catch (Exception e) {
                // ★ 2026-12-04 五修：bind 失败最常见的原因是车机上另一个 CarLife 车机端
                //    App（如 com.baidu.carlifevehicle）已占住同一端口段。日志里直接点明。
                LogUtil.e(TAG, "Create " + mThreadName + " fail on port " + port
                        + " (another CarLife host app may hold it): " + e);
            }
        }

        public void cancel() {
            try {
                if (null != mServerSocket) {
                    mServerSocket.close();
                }
                if (null != mSocket) {
                    mSocket.close();
                    mSocket = null;
                }
                if (null != mInputStream) {
                    mInputStream.close();
                    mInputStream = null;
                }
                if (null != mOutputStream) {
                    mOutputStream.close();
                    mOutputStream = null;
                }

                isRunning = false;
            } catch (Exception e) {
                LogUtil.e(TAG, "Close " + mThreadName + " fail");
                e.printStackTrace();
            }
        }

        public int readData(byte[] buffer, int offset, int len) {
            int r = -1;
            try {
                if (null != mInputStream) {
                    int cnt;

                    cnt = len;
                    int dataLen = 0;
                    while (cnt > 0) {
                        r = mInputStream.read(buffer, offset + dataLen, cnt);
                        if (r > 0) {
                            cnt -= r;
                            dataLen += r;
                        } else {
                            LogUtil.e(TAG, mSocketName + " Receive Data Error: ret = " + r);
                            throw new IOException();
                        }
                    }
                    if (dataLen != len) {
                        LogUtil.e(TAG, mSocketName + " Receive Data Error: dataLen = " + dataLen);
                        throw new IOException();
                    }
                    return dataLen;
                } else {
                    LogUtil.e(TAG, mSocketName + " Receive Data Fail, mInputStream is null");
                    throw new IOException();
                }
            } catch (Exception e) {
                LogUtil.e(TAG, mSocketName + " IOException, Receive Data Fail");
                ConnectClient.getInstance().setIsConnected(false);
                e.printStackTrace();
                return r;
            }
        }

        public int writeData(byte[] buffer, int offset, int len) {
            try {
                if (null != mOutputStream) {
                    mOutputStream.write(buffer, offset, len);
                    mOutputStream.flush();
                    return len;
                } else {
                    LogUtil.e(TAG, mSocketName + " Send Data Fail, mOutputStream is null");
                    throw new IOException();
                }
            } catch (Exception e) {
                LogUtil.e(TAG, mSocketName + " IOException, Send Data Fail");
                e.printStackTrace();
                return -1;
            }
        }

        @Override
        public void run() {
            LogUtil.d(TAG, "Begin to listen in " + mThreadName);
            // ★ 2026-12-04 五修：一条通道要能在同一个端口上反复服务多轮会话。
            //   旧实现只 accept 一次，客户端一断线程就退出 —— 之后 CarlifePlusLink 的
            //   重连全落到一个没人 accept 的 ServerSocket 上（Round N could not be
            //   established / 0 字节），只有重启进程或 USB 重新枚举才能恢复。
            while (isRunning) {
                if (!acceptOne()) {
                    break;
                }
                readCurrentClient();
                closeClient();
            }
            clearSelfReference();
            LogUtil.d(TAG, mThreadName + " exited (running=" + isRunning + ")");
        }

        /** accept 下一个回环客户端；返回 false 表示监听已关闭，线程该退出了。 */
        private boolean acceptOne() {
            try {
                if (mServerSocket == null || mServerSocket.isClosed()) {
                    return false;
                }
                mSocket = mServerSocket.accept();
                if (null == mSocket) {
                    LogUtil.d(TAG, "One client connected fail: " + mThreadName);
                    return isRunning;
                }
                LogUtil.d(TAG, "One client connected in " + mThreadName);
                mSocket.setTcpNoDelay(true);
                mSocket.setSendBufferSize(SEND_BUFFER_SIZE);
                mSocket.setReceiveBufferSize(RECEIVE_BUFFER_SIZE);
                mInputStream = new BufferedInputStream(mSocket.getInputStream());
                mOutputStream = new BufferedOutputStream(mSocket.getOutputStream());
                return true;
            } catch (Exception e) {
                if (!isRunning) {
                    return false;
                }
                LogUtil.e(TAG, mThreadName + " accept failed, retrying: " + e);
                try {
                    Thread.sleep(200);
                } catch (InterruptedException ie) {
                    return false;
                }
                return isRunning;
            }
        }

        /** 关掉当前客户端（保留 ServerSocket，继续 accept 下一轮）。 */
        private void closeClient() {
            try {
                if (mInputStream != null) {
                    mInputStream.close();
                }
            } catch (Exception ignored) {
            }
            try {
                if (mOutputStream != null) {
                    mOutputStream.close();
                }
            } catch (Exception ignored) {
            }
            try {
                if (mSocket != null) {
                    mSocket.close();
                }
            } catch (Exception ignored) {
            }
            mInputStream = null;
            mOutputStream = null;
            mSocket = null;
        }

        /** 线程退出时清掉外层引用，startSocketReadThread() 才能重建。 */
        private void clearSelfReference() {
            if (mSocketReadThread == this) {
                mSocketReadThread = null;
            } else if (mSocketReadVideoThread == this) {
                mSocketReadVideoThread = null;
            } else if (mSocketReadAudioThread == this) {
                mSocketReadAudioThread = null;
            } else if (mSocketReadAudioTTSThread == this) {
                mSocketReadAudioTTSThread = null;
            } else if (mSocketReadAudioVRThread == this) {
                mSocketReadAudioVRThread = null;
            } else if (mSocketReadTouchThread == this) {
                mSocketReadTouchThread = null;
            }
        }

        /** 服务当前客户端：按帧读回环 TCP，写进 USB bulk，直到对端关闭或出错。 */
        private void readCurrentClient() {
            try {
                while (mSocket != null && isRunning) {
                    if (!mSocket.isConnected()) {
                        LogUtil.e(TAG, "socket is disconnected when read data");
                        break;
                    }

                    if (mSocketName.equals(CommonParams.SERVER_SOCKET_NAME)
                            || mSocketName.equals(CommonParams.SERVER_SOCKET_TOUCH_NAME)) {
                        if (readData(msg, 0, CommonParams.MSG_CMD_HEAD_SIZE_BYTE) < 0) {
                            break;
                        }
                        lenMsgHead = CommonParams.MSG_CMD_HEAD_SIZE_BYTE;
                        lenMsgData = (int) ByteConvert.bytesToShort(new byte[] { msg[0], msg[1] });
                    } else {
                        if (readData(msg, 0, CommonParams.MSG_VIDEO_HEAD_SIZE_BYTE) < 0) {
                            break;
                        }
                        lenMsgHead = CommonParams.MSG_VIDEO_HEAD_SIZE_BYTE;
                        lenMsgData = ByteConvert.bytesToInt(new byte[] { msg[0], msg[1], msg[2], msg[3] });
                    }
                    LogUtil.d(TAG, "Channel = " + mSocketName + ", lenMsgHead = " + lenMsgHead + ", lenMsgData = "
                            + lenMsgData);
                    System.arraycopy(ByteConvert.intToBytes(lenMsgHead + lenMsgData), 0, head, 4, 4);

                    lenMsg = lenMsgHead + lenMsgData;
                    if (msg.length < lenMsg) {
                        byte[] tmpMsg = msg;
                        msg = new byte[lenMsg];
                        System.arraycopy(tmpMsg, 0, msg, 0, lenMsgHead);
                    }
                    if (readData(msg, lenMsgHead, lenMsgData) < 0) {
                        break;
                    }

                    if (AOAHostSetup.getInstance().bulkTransferOut(head, LEN_OF_MSG_HEAD, msg, lenMsg) < 0) {
                        // ★ 2026-12-03：USB 重枚举瞬断是常态（官方 App 也每隔十几秒一次）。
                        //   重新认领端点后重发一次，仍失败才丢这一帧继续 —— 别把泵线程整死，
                        //   否则回环 TCP 侧的 CarLife+ 会话会空转到超时。
                        LogUtil.e(TAG, "bulkTransferOut fail, reacquiring USB and retrying once");
                        if (AOAHostSetup.getInstance().reacquire()
                                && AOAHostSetup.getInstance().bulkTransferOut(head, LEN_OF_MSG_HEAD, msg, lenMsg) >= 0) {
                            continue;
                        }
                        LogUtil.e(TAG, "bulkTransferOut still failing, dropping one frame");
                        continue;
                    }
                }

            } catch (Exception ex) {
                LogUtil.e(TAG, "get Exception in ReadThread");
                ex.printStackTrace();
            }
        }
    }

}
