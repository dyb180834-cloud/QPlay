package com.andrerinas.openheadunit.carlife

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 在对端所在的局域网里找已开 CarLife 端口的设备：优先取网关（连热点时对端即网关），
 * 否则扫本机 /24 网段探测 CMD 端口；只探 CMD 端口，其余通道同生共死。
 */
/**
 * 手动连接的目标选择：网段里命中另一台设备就连它，否则连本机 127.0.0.1。
 * 纯逻辑，PC 端自测直接调。
 */
object PeerPick {

    /** 指向本机的地址。 */
    const val SELF = "127.0.0.1"

    /**
     * @param selfOpen 本机 127.0.0.1 的 CMD 端口已开
     * @param lanHits  扫网段命中的地址（不含本机）
     * @return 这一遍要连的地址，都没有则 null
     */
    @JvmStatic
    fun choose(selfOpen: Boolean, lanHits: List<String>): String? {
        val first = lanHits.firstOrNull()
        if (first != null && first.isNotEmpty()) {
            return first
        }
        return if (selfOpen) SELF else null
    }
}

object LanPeers {

    /** CMD 端口，判断对端是否就绪的唯一依据。 */
    const val CMD_PORT = 7240

    /** 单台探测超时，兜住被防火墙丢包的情况。热点侧 SYN 队列满时会慢半拍，400 ms 更稳。 */
    private const val PROBE_TIMEOUT_MS = 400

    /** 扫网段并发数；/24 共 254 个地址，48 路约 1.5 秒扫完。 */
    private const val SCAN_THREADS = 48

    /** 默认路由下一跳（IPv4 点分十进制）；连对端热点时即对端地址，拿不到返回 null。 */
    fun gateway(ctx: Context): String? {
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null
            // 车机可能同时挂着 4G 模块/有线，activeNetwork 不一定是 Wi-Fi。
            //   本函数只服务于「车机连手机热点」这一种拓扑，所以必须先取 Wi-Fi 网络，
            //   蜂窝的网关（10.x.x.x 的运营商网关）永远不是手机，探它只会白等一轮。
            val order = ArrayList<android.net.Network>()
            try {
                val all = cm.allNetworks
                if (all != null) {
                    for (n in all) {
                        val cap = cm.getNetworkCapabilities(n) ?: continue
                        if (cap.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) {
                            order.add(n)
                        }
                    }
                }
            } catch (ignored: Throwable) {
            }
            val active = cm.activeNetwork
            if (active != null && !order.contains(active)) {
                order.add(active)
            }
            for (net in order) {
                val props = cm.getLinkProperties(net) ?: continue
                for (r in props.routes) {
                    val gw: InetAddress = r.gateway ?: continue
                    // 跳过 0.0.0.0：有些 ROM 用它代替 null。
                    if (gw is Inet4Address && !gw.isAnyLocalAddress && gw.hostAddress != null) {
                        return gw.hostAddress
                    }
                }
            }
        } catch (e: Throwable) {
            CpLog.w("LanPeers", "Cannot read the default gateway: " + e.javaClass.simpleName)
        }
        return null
    }

    /** 本机所有可用于外网的 IPv4 地址（跳过回环与蜂窝）。 */
    fun localV4(): List<Inet4Address> {
        val out = ArrayList<Inet4Address>()
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) {
                    continue
                }
                // 排除蜂窝口：扫 /24 会白耗 254 个探测包的流量。
                if (isCellular(nif.name)) {
                    continue
                }
                for (a in nif.inetAddresses) {
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        out.add(a)
                    }
                }
            }
        } catch (e: Throwable) {
            CpLog.w("LanPeers", "Cannot enumerate interfaces: " + e.javaClass.simpleName)
        }
        return out
    }

    private fun isCellular(name: String?): Boolean {        val n = name ?: return false
        return n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("pdp")
                || n.startsWith("clat") || n.startsWith("dummy")
    }

    /** [host] 的 [port] 是否可连；无论结果如何都会关闭探测 socket。 */
    fun open(host: String, port: Int, timeoutMs: Int = PROBE_TIMEOUT_MS): Boolean {
        val s = Socket()
        return try {
            s.connect(InetSocketAddress(host, port), timeoutMs)
            true
        } catch (e: Throwable) {
            false
        } finally {
            try {
                s.close()
            } catch (ignored: Throwable) {
            }
        }
    }

    /** 抢着 bind 判断本机 [port] 是否被监听（比读 /proc/net/tcp 可靠）。 */
    fun listening(port: Int): Boolean {
        return try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress("0.0.0.0", port), 1)
            ss.close()
            false
        } catch (e: Throwable) {
            true
        }
    }

    /** 扫本机所有 /24，返回开着 [port] 的地址；只覆盖 /24，/16 太慢。 */
    fun scan(port: Int = CMD_PORT, alive: () -> Boolean = { true }): List<String> {
        val targets = candidates()
        if (targets.isEmpty()) {
            return emptyList()
        }
        val hits = ConcurrentLinkedQueue<String>()
        val pool: ExecutorService = Executors.newFixedThreadPool(SCAN_THREADS) { r ->
            val t = Thread(r, "carlife-scan")
            t.isDaemon = true
            t
        }
        val done = CountDownLatch(targets.size)
        try {
            for (ip in targets) {
                pool.execute {
                    try {
                        if (alive() && open(ip, port)) {
                            hits.add(ip)
                        }
                    } finally {
                        done.countDown()
                    }
                }
            }
            // 每 200ms 检查 alive，断开时提前停。
            while (!done.await(200, TimeUnit.MILLISECONDS)) {
                if (!alive()) {
                    break
                }
            }
        } catch (e: Throwable) {
            CpLog.w("LanPeers", "Scan failed: " + e.javaClass.simpleName)
        } finally {
            pool.shutdownNow()
        }
        val list = ArrayList(hits)
        CpLog.i("LanPeers", "Scanned " + targets.size + " addresses on port " + port
                + " -> " + if (list.isEmpty()) "nothing" else list.toString())
        return list
    }

    /** 每个本机地址所在 /24 里的全部主机（去掉自己），只扫私有网段。 */
    private fun candidates(): List<String> {
        val out = LinkedHashSet<String>()
        for (a in localV4()) {
            // 只扫站点本地地址，公网地址扫 /24 无意义。
            if (!a.isSiteLocalAddress) {
                continue
            }
            val b = a.address
            if (b.size != 4) {
                continue
            }
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            val b2 = b[2].toInt() and 0xFF
            val prefix = "$b0.$b1.$b2."
            val self = a.hostAddress
            for (i in 1..254) {
                val ip = prefix + i
                if (ip != self) {
                    out.add(ip)
                }
            }
        }
        return ArrayList(out)
    }
}
