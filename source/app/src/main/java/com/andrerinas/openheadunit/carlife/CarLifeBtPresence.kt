package com.andrerinas.openheadunit.carlife

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CarLife+ 无线的前置蓝牙唤醒（2026-12-29）。
 *
 * 背景（OPPO / 一加 ColorOS 17 Car+ 17.33.2 拆包 + 实机取证）：
 * 手机端 Car+ 的「自动无线连接」只由**经典蓝牙事件**触发——
 *   `com.oplus.ocar.connect.engine.BluetoothConnectionReceiver`
 *   监听 ACL_CONNECTED / A2DP / HEADSET 连接状态变化，
 *   HEADSET 连上（state=2）时打印 "Try starting to auto connect from hfp"，
 *   再按对端蓝牙 MAC 查 `auto_connect_data` 里的自动连接配置（连接方式 + 协议），
 *   命中后才拉起 CarLife+ 引擎（手机开始 LISTEN 7240 组）或打开热点。
 *
 * 同一局域网只是必要条件：手机没有「看见车机蓝牙」，Car+ 引擎根本不会启动，
 * 所以车机扫 /24 永远扫不到 7240。这里模拟车机 HFP AG 去连已配对手机的
 * HFP AG 服务记录（0000111f，回退 HSP AG 00001112），并完成最小 HF 侧 SLC
 * （AT+BRSF / AT+CIND=? / AT+CIND? / AT+CMER / AT+CHLD=?），
 * 让手机的 HEADSET profile 进入 CONNECTED，从而触发 Car+ 自动连接。
 *
 * 只对已配对的手机类设备尝试；链路保持到 CarLife+ 会话停止。
 */
internal object CarLifeBtPresence {

    private const val TAG = "CarLifeBt"

    /** 手机侧 HFP AG / HSP AG 的 SPP 记录（Android 手机对外暴露的角色）。 */
    private val HFP_AG_UUID: UUID = UUID.fromString("0000111f-0000-1000-8000-00805f9b34fb")
    private val HSP_AG_UUID: UUID = UUID.fromString("00001112-0000-1000-8000-00805f9b34fb")

    private val running = AtomicBoolean(false)

    @Volatile
    private var worker: Thread? = null

    @Volatile
    private var activeSocket: BluetoothSocket? = null

    /** 已经跑完一轮 SLC 的手机名（日志用）。 */
    @Volatile
    private var connectedName: String? = null

    /** 最近一轮识别到的已配对手机候选（诊断报告用）。 */
    @Volatile
    private var candidatesText: String = ""

    /** 设备信息页 CarLife 分页用：蓝牙唤醒当前状态一行摘要。 */
    fun statusText(): String {
        if (!running.get()) return "off"
        val name = connectedName
        return when {
            name != null -> "on (HFP 已连接: $name)"
            candidatesText.isNotEmpty() -> "on (等待 HFP 握手，候选: $candidatesText)"
            else -> "on (等待已配对手机)"
        }
    }

    /** 会话建联后停掉假 HFP 用（真车机蓝牙要接管通话音频）。 */
    @JvmStatic
    fun isRunning(): Boolean = running.get()

    fun start(ctx: Context?) {
        if (ctx == null) {
            CpLog.w(TAG, "start: context 为空，跳过蓝牙唤醒")
            return
        }
        if (!running.compareAndSet(false, true)) {
            return
        }
        val app = ctx.applicationContext ?: ctx
        CpLog.i(TAG, "start: 启动 CarLife+ 无线蓝牙唤醒（模拟车机 HFP 连接，触发手机 Car+ 自动无线连接）")
        val t = Thread({ loop(app) }, "carlife-bt-presence")
        t.isDaemon = true
        worker = t
        t.start()
    }

    fun stop() {
        val was = running.getAndSet(false)
        if (was) {
            CpLog.i(TAG, "stop: 关闭 CarLife+ 无线蓝牙唤醒" + (connectedName?.let { "（原连接 $it）" } ?: ""))
        }
        closeSocket()
        worker?.interrupt()
        worker = null
        connectedName = null
    }

    private fun closeSocket() {
        val s = activeSocket
        activeSocket = null
        try {
            s?.close()
        } catch (_: Throwable) {
        }
    }

    private fun loop(ctx: Context) {
        while (running.get()) {
            try {
                val adapter = adapterOf(ctx)
                if (adapter == null) {
                    CpLog.w(TAG, "没有蓝牙适配器，无法触发手机 Car+ 自动连接")
                    sleep(5000)
                    continue
                }
                if (!adapter.isEnabled) {
                    CpLog.w(TAG, "车机蓝牙未打开：请先打开蓝牙（需已与手机配对）")
                    sleep(5000)
                    continue
                }
                val phones = bondedPhones(adapter)
                if (phones.isEmpty()) {
                    CpLog.w(TAG, "没有已配对的手机：请先在车机蓝牙里与手机完成配对")
                    sleep(5000)
                    continue
                }
                candidatesText = phones.joinToString { nameOf(it) }
                CpLog.i(TAG, "已配对手机候选: " + candidatesText)
                var sessionRan = false
                for (dev in phones) {
                    if (!running.get()) {
                        break
                    }
                    CpLog.i(TAG, "尝试 HFP 连接 " + nameOf(dev) + " …")
                    if (connectAndServe(dev)) {
                        sessionRan = true
                        break
                    }
                }
                if (!running.get()) {
                    break
                }
                // 连接失败或会话断开：歇一会儿再试，避免刷屏/耗电。
                sleep(if (sessionRan) 2000 else 5000)
            } catch (t: Throwable) {
                if (running.get()) {
                    CpLog.w(TAG, "loop error: " + t.javaClass.simpleName + ": " + t.message)
                }
                sleep(5000)
            }
        }
        closeSocket()
    }

    private fun adapterOf(ctx: Context): BluetoothAdapter? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2) {
            (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        } else {
            @Suppress("DEPRECATION")
            BluetoothAdapter.getDefaultAdapter()
        }
    }

    /** 已配对、设备大类是「手机」的设备（避免去连耳机/车机/音箱）。 */
    private fun bondedPhones(adapter: BluetoothAdapter): List<BluetoothDevice> {
        val bonded = try {
            adapter.bondedDevices
        } catch (t: Throwable) {
            CpLog.w(TAG, "读取已配对设备失败: " + t.javaClass.simpleName)
            null
        } ?: return emptyList()
        val out = ArrayList<BluetoothDevice>()
        for (d in bonded) {
            try {
                val cls = d.bluetoothClass
                if (cls != null && cls.majorDeviceClass == BluetoothClass.Device.Major.PHONE) {
                    out.add(d)
                }
            } catch (_: Throwable) {
            }
        }
        return out
    }

    private fun nameOf(dev: BluetoothDevice): String {
        return try {
            dev.name?.takeIf { it.isNotBlank() } ?: dev.address
        } catch (_: Throwable) {
            dev.address
        }
    }

    /**
     * 连上手机并跑完 HFP SLC，保持连接直到对端断开或 [stop]。
     * @return true 表示确实建立过 RFCOMM 会话（会话结束后外层稍等再重试）。
     */
    private fun connectAndServe(dev: BluetoothDevice): Boolean {
        for (uuid in listOf(HFP_AG_UUID, HSP_AG_UUID)) {
            if (!running.get()) {
                return false
            }
            val socket = try {
                dev.createRfcommSocketToServiceRecord(uuid)
            } catch (t: Throwable) {
                CpLog.w(TAG, "createRfcommSocket($uuid) 失败: " + t.message)
                continue
            }
            try {
                activeSocket = socket
                socket.connect()
            } catch (t: Throwable) {
                CpLog.w(TAG, "RFCOMM connect " + uuid.toString().substring(0, 8) + " 失败: "
                        + t.javaClass.simpleName + ": " + t.message)
                activeSocket = null
                try {
                    socket.close()
                } catch (_: Throwable) {
                }
                continue
            }
            val name = nameOf(dev)
            try {
                CpLog.i(TAG, "RFCOMM 已连上 " + name + "，开始 HFP 免提握手（HF 侧 SLC）")
                runHfp(socket, name)
            } catch (t: Throwable) {
                if (running.get()) {
                    CpLog.w(TAG, "HFP 会话结束: " + t.javaClass.simpleName + ": " + t.message)
                }
            } finally {
                activeSocket = null
                connectedName = null
                try {
                    socket.close()
                } catch (_: Throwable) {
                }
            }
            return true
        }
        return false
    }

    /**
     * 最小 HF（免提端）SLC：手机是 AG，车机扮演 HF。
     * 走完 BRSF → CIND 查询 → CMER → CHLD 后手机侧 HEADSET 即进入 CONNECTED。
     */
    private fun runHfp(socket: BluetoothSocket, name: String) {
        val input = socket.inputStream
        val output = socket.outputStream
        var step = 0
        val alive = AtomicBoolean(true)
        sendCmd(output, "AT+BRSF=31")
        val sb = StringBuilder()
        val buf = ByteArray(256)
        try {
            while (running.get()) {
                val n = input.read(buf)
                if (n < 0) {
                    CpLog.i(TAG, "手机侧关闭了 HFP 连接（$name）")
                    return
                }
                for (i in 0 until n) {
                    val c = buf[i].toInt().toChar()
                    if (c == '\r') {
                        continue
                    }
                    if (c == '\n') {
                        val line = sb.toString().trim()
                        sb.setLength(0)
                        if (line.isEmpty()) {
                            continue
                        }
                        step = handleLine(line, step, output, name)
                        if (step == 5 && !keepAliveStarted.getAndSet(true)) {
                            startKeepAlive(output, alive)
                        }
                    } else {
                        sb.append(c)
                    }
                }
            }
        } finally {
            alive.set(false)
            keepAliveStarted.set(false)
        }
    }

    private val keepAliveStarted = AtomicBoolean(false)

    /** SLC 完成后每 20s 发一次 AT+CIND?：保活并尽早发现半开连接（对端掉线时写失败会关闭 socket）。 */
    private fun startKeepAlive(out: OutputStream, alive: AtomicBoolean) {
        val t = Thread({
            while (alive.get() && running.get()) {
                sleep(20_000)
                if (!alive.get() || !running.get()) {
                    break
                }
                sendCmd(out, "AT+CIND?")
            }
        }, "carlife-bt-keepalive")
        t.isDaemon = true
        t.start()
    }

    private fun handleLine(line: String, step: Int, out: OutputStream, name: String): Int {
        CpLog.i(TAG, "HFP RX: " + line)
        val upper = line.uppercase()
        if (upper.startsWith("AT")) {
            // AG 主动发来的命令：给最小应答，避免 SLC 或后续查询卡住。
            when {
                upper.startsWith("AT+COPS?") -> sendRaw(out, "+COPS: 0,0,\"QPlay\",7\r\nOK")
                upper.startsWith("AT+VGS?") -> sendRaw(out, "+VGS: 15\r\nOK")
                upper.startsWith("AT+VGM?") -> sendRaw(out, "+VGM: 15\r\nOK")
                else -> sendRaw(out, "OK")
            }
            return step
        }
        val ok = upper == "OK" || upper == "ERROR"
        if (!ok) {
            return step
        }
        when (step) {
            0 -> {
                sendCmd(out, "AT+CIND=?")
                return 1
            }
            1 -> {
                sendCmd(out, "AT+CIND?")
                return 2
            }
            2 -> {
                sendCmd(out, "AT+CMER=3,0,0,1")
                return 3
            }
            3 -> {
                sendCmd(out, "AT+CHLD=?")
                return 4
            }
            4 -> {
                connectedName = name
                CpLog.i(TAG, "HFP SLC 完成（$name）：已让手机 HEADSET 进入 CONNECTED，等待 Car+ 自动启动 CarLife+")
                sendCmd(out, "AT+CLIP=1")
                return 5
            }
            else -> return step
        }
    }

    private fun sendCmd(out: OutputStream, cmd: String) {
        CpLog.i(TAG, "HFP TX: " + cmd)
        sendRaw(out, cmd + "\r")
    }

    private fun sendRaw(out: OutputStream, text: String) {
        try {
            out.write(text.toByteArray(Charsets.US_ASCII))
            out.flush()
        } catch (t: Throwable) {
            CpLog.w(TAG, "HFP 写失败: " + t.message)
            // 写失败说明链路已断：关掉 socket 让读线程退出并进入重连。
            closeSocket()
        }
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }
}
