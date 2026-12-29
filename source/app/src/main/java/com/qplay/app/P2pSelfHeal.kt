package com.qplay.app

import android.content.Context
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

/**
 * P2P 建链前的射频自检 + 失败后的残留组清理（profile 的 p2pSelfHeal 门控调用）。
 *
 * <p>低端 SoC（如 SC7731E）上「10003 无线建链失败」最常见的两个本因不在 SDK 里：
 * 1) Wi-Fi 射频是关的 —— P2P/热点都要先有 Wi-Fi，关着必然瞬败、SDK 只报 10003；
 * 2) 残留 P2P 组（p2p0 还挂着）—— 上一次失败留下的半成品组会让下一次 createGroup 立刻失败，
 *    形成 10003/10008 死循环。
 *
 * <p>本类只做两件事：启动时确保 Wi-Fi 打开并记录真实状态；每次无线建链失败后尝试清掉残留组。
 * 不 createGroup、不 connect、不动 SDK 状态机 —— 组网仍归 SDK，这里只把「地扫干净」。
 */
object P2pSelfHeal {

    fun interface Sink {
        fun onLine(msg: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)

    private var manager: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null
    private var channelDead = false

    @JvmStatic
    fun wifiStateText(context: Context): String {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (!wm.isWifiEnabled) {
                "OFF ← P2P/热点都建不起来：P2P 报 10003、AP 模式报 10008 的头号原因"
            } else {
                "ON (wifiState=" + wm.wifiState + ")"
            }
        } catch (t: Throwable) {
            "读取失败(" + t.javaClass.simpleName + ")"
        }
    }

    @JvmStatic
    fun ensureWifiEnabled(context: Context, sink: Sink) {
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (wm.isWifiEnabled) {
                sink.onLine("Wi-Fi 射频 = " + wifiStateText(context))
                return
            }
            sink.onLine("! Wi-Fi 射频是关的 → 尝试打开（不开则 P2P 必失败，日志只会报 10003）")
            val ok = try {
                wm.setWifiEnabled(true)
            } catch (t: Throwable) {
                sink.onLine("! setWifiEnabled 抛异常（ROM 限制）: " + t)
                false
            }
            sink.onLine(
                if (ok) "✓ 已下发「打开 Wi-Fi」，等射频就绪后再广播"
                else "✗ 打不开 Wi-Fi → 请到车机设置里手动打开再点连接"
            )
        } catch (t: Throwable) {
            sink.onLine("! 读取 Wi-Fi 状态失败: " + t)
        }
    }

    @JvmStatic
    fun p2pFeatureText(context: Context): String {
        return try {
            val ok = context.packageManager
                .hasSystemFeature(android.content.pm.PackageManager.FEATURE_WIFI_DIRECT)
            if (ok) "supported" else "MISSING ← 该 ROM 未声明 Wi-Fi Direct，无线路线判死"
        } catch (t: Throwable) {
            "读取失败(" + t.javaClass.simpleName + ")"
        }
    }

    @JvmStatic
    fun clearStaleGroup(context: Context, sink: Sink) {
        if (!busy.compareAndSet(false, true)) {
            sink.onLine("P2P 清理：上一次还没结束，跳过")
            return
        }
        main.postDelayed({ busy.set(false) }, 3000L)
        main.post {
            try {
                val ch = ensureChannel(context)
                if (ch == null) {
                    sink.onLine("P2P 清理：通道初始化失败（ROM 的 P2P 服务不可用）")
                    busy.set(false)
                    return@post
                }
                val mgr = manager
                if (mgr == null) {
                    sink.onLine("P2P 清理：manager 为空，跳过")
                    busy.set(false)
                    return@post
                }
                mgr.requestGroupInfo(ch, WifiP2pManager.GroupInfoListener { group: WifiP2pGroup? ->
                    if (group == null) {
                        sink.onLine("P2P 清理：无残留组（干净）")
                        busy.set(false)
                    } else {
                        sink.onLine(
                            "P2P 清理：发现残留组 " + (group.networkName ?: "?") +
                                "（GO=" + group.isGroupOwner + "）→ removeGroup"
                        )
                        try {
                            mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
                                override fun onSuccess() {
                                    sink.onLine("✓ P2P 清理：removeGroup 已下发（下一次广播从干净状态起）")
                                    busy.set(false)
                                }

                                override fun onFailure(reason: Int) {
                                    sink.onLine("! P2P 清理：removeGroup 失败 reason=" + reason + "（组可能正被 SDK 使用，本次跳过）")
                                    busy.set(false)
                                }
                            })
                        } catch (t: Throwable) {
                            sink.onLine("! P2P 清理：removeGroup 异常 " + t)
                            busy.set(false)
                        }
                    }
                })
            } catch (t: Throwable) {
                sink.onLine("! P2P 清理异常: " + t)
                busy.set(false)
            }
        }
    }

    @JvmStatic
    fun groupText(): String = P2pLinkProbe.lastSnapshot

    private fun ensureChannel(context: Context): WifiP2pManager.Channel? {
        channel?.let { return it }
        if (channelDead) return null
        return try {
            val mgr = context.applicationContext
                .getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
            if (mgr == null) {
                channelDead = true
                return null
            }
            val ch = mgr.initialize(context.applicationContext, Looper.getMainLooper(), null)
            if (ch == null) {
                channelDead = true
                null
            } else {
                manager = mgr
                channel = ch
                ch
            }
        } catch (t: Throwable) {
            channelDead = true
            null
        }
    }
}