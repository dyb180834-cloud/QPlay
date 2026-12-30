package com.andrerinas.openheadunit.main

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.tabs.TabLayout
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.qplay.app.CompactReport
import com.qplay.app.DiagShareServer
import com.qplay.app.DeviceInfoReport
import com.qplay.app.QrLogCodec

/**
 * 设置 → 「设备信息和日志」。
 *
 * <p>0.3.10：车机用户遇到「装得上但打开就崩溃」时，不需要 adb、不需要文件管理器、
 * 更不需要进得去 app 之外的任何东西 —— 这一页把设备画像、原生库实况、兼容性结论和
 * 最近一次崩溃堆栈直接显示在屏幕上，截图 / 复制 / 分享三种方式都能交给开发者。
 *
 * <p>2026-12-24：按协议分页（CarLink / CarPlay / HiCar）。四个按钮（复制/分享/刷新/BLE 自检）
 * 始终作用于当前选中的那一页；切页即重新采集，不留上一页的旧文本。
 *
 * <p>2026-12-24 再加「扫码」：车机上复制出来没地方粘（车主只能拍照），改为车机起只读 HTTP 小服务，
 * 二维码放地址；手机和车机在同一网络时扫码打开页面，复制全文 / 下载完整日志都在手机上完成。
 * 二维码只在弹窗打开期间有效，关掉即停服务。
 *
 * <p>2026-12-25 离线码升级：raw deflate(9) + Base32 + 自动分片（[QrLogCodec]），扫码打开
 * GitHub Pages 上的纯前端解码页，手机本地直接还原日志全文并一键复制发群；无网也能用。
 */
class DeviceInfoFragment : Fragment(R.layout.fragment_device_info) {

    private var reportText: String = ""

    /** 当前选中的协议页（默认 CarLife，与首页模式卡顺序一致）。 */
    private var page: DeviceInfoReport.Page = DeviceInfoReport.Page.CARLIFE

    /** 扫码弹窗期间存活的服务；弹窗关掉就停。 */
    private var shareSession: DiagShareServer.Session? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener {
            findNavController().popBackStack()
        }

        val content = view.findViewById<TextView>(R.id.device_info_content)
        val scroll = content.parent as? View
        fun refresh() {
            reportText = try {
                DeviceInfoReport.build(requireContext(), page)
            } catch (t: Throwable) {
                "Failed to collect device info: $t"
            }
            content.text = reportText
        }
        refresh()

        // 协议分页：先建页签再监听，避免初始选中回调把页面刷两遍。
        val tabs = view.findViewById<TabLayout>(R.id.device_info_tabs)
        DeviceInfoReport.Page.entries.forEach { p ->
            tabs.addTab(tabs.newTab().setText(p.label).setTag(p))
        }
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                page = tab.tag as? DeviceInfoReport.Page ?: DeviceInfoReport.Page.CARLIFE
                refresh()
                scroll?.scrollTo(0, 0)
                // 点 CarLink 日志页签也弹一次提示：无线 CarLink 已验证正常、无需反馈。
                if (page == DeviceInfoReport.Page.CARLINK) {
                    CarLinkSupportNotice.showOnceOnLogTab(requireContext())
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })

        view.findViewById<View>(R.id.copy_device_info).setOnClickListener {
            val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.device_info), reportText))
                Toast.makeText(requireContext(), R.string.device_info_copied, Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(requireContext(), R.string.device_info_copy_failed, Toast.LENGTH_LONG).show()
            }
        }

        view.findViewById<View>(R.id.share_device_info).setOnClickListener {
            runCatching {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, reportText)
                    putExtra(Intent.EXTRA_SUBJECT, getString(R.string.device_info_share_subject))
                }, getString(R.string.device_info_share_title)))
            }.onFailure {
                Toast.makeText(requireContext(), R.string.device_info_share_failed, Toast.LENGTH_LONG).show()
            }
        }

        view.findViewById<View>(R.id.refresh_device_info).setOnClickListener {
            refresh()
            Toast.makeText(requireContext(), R.string.device_info_refreshed, Toast.LENGTH_SHORT).show()
        }

        // 扫码取日志（2026-12-24）：起只读小服务 + 弹二维码；关弹窗即停。
        view.findViewById<View>(R.id.scan_device_info).setOnClickListener {
            showScanDialog()
        }

        // BLE 自检（0.6.8，issue #2）：显式发 10 秒传统广播，结果写进 BleAdvertiseStatus。
        // 回调是异步的：提交后立刻刷一次（能看到「已提交」），3 秒后刷真实回调结果，
        // 11 秒后刷自检结束态。页面已退出时不再刷新。
        view.findViewById<View>(R.id.ble_self_test).setOnClickListener {
            runCatching {
                App.provide(requireContext()).icocaBridge.bleSelfTest()
            }.onFailure {
                Toast.makeText(requireContext(), "BLE self-test failed: $it", Toast.LENGTH_LONG).show()
            }
            refresh()
            Toast.makeText(requireContext(), R.string.device_info_ble_self_test_started, Toast.LENGTH_LONG).show()
            view.postDelayed({ if (isAdded) refresh() }, 3_000L)
            view.postDelayed({ if (isAdded) refresh() }, 11_000L)
        }
    }

    /**
     * 扫码弹窗：在线模式服务按请求实时生成当前页报告（[DeviceInfoReport.build]），所以手机拿到的
     * 永远是打开页面那一刻的内容；日志下载给 DiagnosticJournal 的尾部。
     * 离线模式用 [QrLogCodec] 把当前报告压进 1~N 张二维码，扫码后手机本地解出全文。
     */
    private fun showScanDialog() {
        // 上一个弹窗还开着就复用：二维码内容一样，不重复起服务。
        if (shareSession != null) {
            shareSession?.let { showQrDialog(it) }
            return
        }
        val session = try {
            // 用 applicationContext：服务在后台线程按请求生成报告，不能碰 Fragment 的生命周期。
            val appCtx = requireContext().applicationContext
            DiagShareServer.start(appCtx) {
                try {
                    DeviceInfoReport.build(appCtx, page)
                } catch (t: Throwable) {
                    "Failed to collect device info: $t"
                }
            }
        } catch (t: Throwable) {
            Toast.makeText(requireContext(), getString(R.string.device_info_qr_no_ip) + "（$t）", Toast.LENGTH_LONG).show()
            return
        }
        shareSession = session
        showQrDialog(session)
    }

    private fun showQrDialog(session: DiagShareServer.Session) {
        val ctx = requireContext()
        val dialogView = LayoutInflater.from(ctx).inflate(R.layout.dialog_diag_qr, null)
        val image = dialogView.findViewById<ImageView>(R.id.diag_qr_image)
        val urlText = dialogView.findViewById<TextView>(R.id.diag_qr_url)
        val hint = dialogView.findViewById<TextView>(R.id.diag_qr_hint)
        val pageText = dialogView.findViewById<TextView>(R.id.diag_qr_page)
        val navBar = dialogView.findViewById<View>(R.id.diag_qr_nav)
        val prevBtn = dialogView.findViewById<View>(R.id.diag_qr_prev)
        val nextBtn = dialogView.findViewById<View>(R.id.diag_qr_next)
        val copyBtn = dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.diag_qr_copy)
        val modeTabs = dialogView.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.diag_qr_mode)
        val body = dialogView.findViewById<LinearLayout>(R.id.diag_qr_body)
        val side = dialogView.findViewById<LinearLayout>(R.id.diag_qr_side)

        // 离线码（精简报告 + deflate + Base32 + 分片）切过去时才生成，不预生成。
        var offlineCodes: List<String> = emptyList()
        var offlineIndex = 0
        var onlineMode = true
        var compactText: String? = null
        var compactSource: String? = null

        // 2026-12-27：全屏弹窗 + 按屏幕方向自适应。车机横屏高度通常只有 360~600dp，旧的竖排
        // AlertDialog 把 V40 二维码压到 2~3px/模块（手机根本扫不动），底部翻页/关闭按钮还会被
        // 挤出屏幕。现在横屏时二维码占满可用高度、说明和按钮收进右侧栏；竖屏时二维码在上、
        // 按钮在下。离线码单张约 V26（121 模块），大屏下每模块 >= 6px。
        val dm = ctx.resources.displayMetrics
        val landscape = dm.widthPixels > dm.heightPixels
        // 初值按屏幕估一个；弹窗显示后再按主体区域实测尺寸精确调整（状态栏/导航栏会占高度）。
        var qrSide = (if (landscape) {
            minOf(dm.heightPixels - dp(ctx, 104), (dm.widthPixels * 0.55f).toInt())
        } else {
            minOf((dm.widthPixels * 0.88f).toInt(), (dm.heightPixels * 0.5f).toInt())
        }).coerceAtLeast(dp(ctx, 200))
        image.layoutParams = (image.layoutParams as LinearLayout.LayoutParams).apply {
            width = qrSide
            height = qrSide
            gravity = Gravity.CENTER
        }
        if (landscape) {
            body.orientation = LinearLayout.HORIZONTAL
            body.gravity = Gravity.CENTER_VERTICAL
            side.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = dp(ctx, 14)
            }
            side.gravity = Gravity.CENTER_VERTICAL
        } else {
            body.orientation = LinearLayout.VERTICAL
            body.gravity = Gravity.CENTER_HORIZONTAL
        }

        fun showNav(visible: Boolean, index: Int = 0, total: Int = 0) {
            navBar.visibility = if (visible) View.VISIBLE else View.GONE
            pageText.visibility = if (visible) View.VISIBLE else View.GONE
            if (visible) {
                pageText.text = getString(R.string.device_info_qr_page, index + 1, total)
                prevBtn.isEnabled = index > 0
                nextBtn.isEnabled = index < total - 1
            }
        }

        fun renderOnline() {
            showNav(false)
            copyBtn.setText(R.string.device_info_qr_copy_url)
            val url = session.urls.firstOrNull()
            if (url == null) {
                image.visibility = View.GONE
                hint.text = getString(R.string.device_info_qr_no_ip)
                urlText.text = ""
                return
            }
            // 短内容用 M 级冗余：手机对屏幕拍、易反光/斜拍，多一层纠错更好扫。
            val qr = runCatching { qrBitmap(url, qrSide, "M") }.getOrNull()
            if (qr != null) {
                image.visibility = View.VISIBLE
                image.setImageBitmap(qr)
            } else {
                image.visibility = View.GONE
            }
            urlText.text = url
            hint.text = if (session.urls.size > 1) {
                // 车机常同时挂 wlan0 与 p2p0：都列出来，扫哪个都行。
                getString(R.string.device_info_qr_multi_ip) + "\n" + session.urls.joinToString("\n")
            } else {
                getString(R.string.device_info_qr_hint)
            }
        }

        fun renderOffline() {
            copyBtn.setText(R.string.device_info_qr_copy_codes)
            // 0.9.10：离线码只带精简报告（CompactReport），去掉教程类文案，1~2 张码就能扫完。
            if (compactText == null || compactSource != reportText) {
                compactSource = reportText
                compactText = runCatching { CompactReport.compact(reportText) }.getOrDefault(reportText)
                offlineCodes = emptyList()
            }
            val compact = compactText ?: reportText
            if (offlineCodes.isEmpty()) {
                offlineCodes = runCatching { DiagShareServer.offlineCodes(compact) }.getOrDefault(emptyList())
            }
            val codes = offlineCodes
            if (codes.isEmpty()) {
                image.visibility = View.GONE
                showNav(false)
                hint.text = getString(R.string.device_info_qr_offline_too_big)
                urlText.text = ""
                return
            }
            if (offlineIndex !in codes.indices) offlineIndex = 0
            // 0.9.9：分片降到 <=1000 字符（V26 左右），用 M 级纠错兼顾屏幕反光/斜拍。
            val qr = runCatching { qrBitmap(codes[offlineIndex], qrSide, "M") }.getOrNull()
            if (qr != null) {
                image.visibility = View.VISIBLE
                image.setImageBitmap(qr)
            } else {
                image.visibility = View.GONE
            }
            val bytes = compact.toByteArray(Charsets.UTF_8).size
            hint.text = getString(R.string.device_info_qr_offline_hint, bytes, codes.size)
            urlText.text = ""
            showNav(codes.size > 1, offlineIndex, codes.size)
        }

        prevBtn.setOnClickListener {
            if (offlineIndex > 0) {
                offlineIndex--
                renderOffline()
            }
        }
        nextBtn.setOnClickListener {
            if (offlineIndex < offlineCodes.size - 1) {
                offlineIndex++
                renderOffline()
            }
        }
        modeTabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            onlineMode = checkedId == R.id.diag_qr_mode_online
            if (onlineMode) renderOnline() else renderOffline()
        }
        // 车机没有可用网卡地址：在线模式不可用，直接切到离线码（手机不在车机网络时也能扫）。
        if (session.urls.isEmpty()) {
            modeTabs.check(R.id.diag_qr_mode_offline)
            onlineMode = false
            renderOffline()
        } else {
            renderOnline()
        }

        // 按主体区域实测尺寸把二维码放到最大（横屏：高度优先；竖屏：宽度优先并给下方按钮留位）。
        fun applySizing() {
            val bw = body.width
            val bh = body.height
            if (bw <= 0 || bh <= 0) return
            val side = (if (landscape) {
                minOf(bh, (bw * 0.55f).toInt())
            } else {
                minOf((bw * 0.94f).toInt(), (bh * 0.65f).toInt())
            }).coerceAtLeast(dp(ctx, 160))
            if (side == qrSide) return
            qrSide = side
            image.layoutParams = (image.layoutParams as LinearLayout.LayoutParams).apply {
                width = side
                height = side
                gravity = Gravity.CENTER
            }
            if (onlineMode) renderOnline() else renderOffline()
        }

        val dialog = Dialog(ctx)
        dialog.setContentView(dialogView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        dialog.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.72f)
        }
        dialog.setOnDismissListener {
            session.close()
            if (shareSession === session) shareSession = null
        }
        dialogView.findViewById<View>(R.id.diag_qr_close).setOnClickListener { dialog.dismiss() }
        dialogView.findViewById<View>(R.id.diag_qr_copy).setOnClickListener {
            val text = (if (onlineMode) session.urls.firstOrNull()
            else offlineCodes.joinToString("\n").ifEmpty { null })
                ?: return@setOnClickListener
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.device_info), text))
                Toast.makeText(ctx, R.string.device_info_copied, Toast.LENGTH_SHORT).show()
            }
        }
        dialog.show()
        // 首帧布局完成后再按主体实测尺寸定二维码大小（show() 后立刻 post 时还拿不到宽高）。
        body.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) applySizing()
        }
        body.post { applySizing() }
    }

    private fun dp(ctx: Context, value: Int): Int = (value * ctx.resources.displayMetrics.density).toInt()

    private fun qrBitmap(content: String, size: Int, ecc: String = "M"): Bitmap {
        val hints = mapOf<EncodeHintType, Any>(
            EncodeHintType.MARGIN to 2,
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ecc,
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val w = matrix.width
        val h = matrix.height
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                pixels[y * w + x] = if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    override fun onDestroyView() {
        // 页面关掉时把服务停掉：二维码一离开屏幕就不该再能访问。
        shareSession?.close()
        shareSession = null
        super.onDestroyView()
    }
}
