package com.andrerinas.openheadunit.main

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.R
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.tabs.TabLayout
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.qplay.app.DiagShareServer
import com.qplay.app.DeviceInfoReport

/**
 * 设置 → 信息 → 「查看设备信息」。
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
 */
class DeviceInfoFragment : Fragment(R.layout.fragment_device_info) {

    private var reportText: String = ""

    /** 当前选中的协议页（默认 CarLink，就是原来的全量报告）。 */
    private var page: DeviceInfoReport.Page = DeviceInfoReport.Page.CARLINK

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
                page = tab.tag as? DeviceInfoReport.Page ?: DeviceInfoReport.Page.CARLINK
                refresh()
                scroll?.scrollTo(0, 0)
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
     * 扫码弹窗：服务按请求实时生成当前页报告（[DeviceInfoReport.build]），所以手机拿到的永远是
     * 打开页面那一刻的内容；日志下载给 DiagnosticJournal 的尾部。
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
        val modeTabs = dialogView.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.diag_qr_mode)

        // 离线码内容在切过去时才生成（gzip + base64），不预生成。
        var offlineCode: String? = null
        var onlineMode = true

        fun renderOnline() {
            val url = session.urls.firstOrNull()
            if (url == null) {
                image.visibility = View.GONE
                hint.text = getString(R.string.device_info_qr_no_ip)
                urlText.text = ""
                return
            }
            val qr = runCatching { qrBitmap(url, 512) }.getOrNull()
            if (qr != null) {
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
            if (offlineCode == null) {
                offlineCode = runCatching { DiagShareServer.offlineCode(reportText) }.getOrNull()
            }
            val code = offlineCode
            if (code == null) {
                image.visibility = View.GONE
                hint.text = getString(R.string.device_info_qr_offline_too_big)
                urlText.text = ""
                return
            }
            val qr = runCatching { qrBitmap(code, 512) }.getOrNull()
            if (qr != null) {
                image.setImageBitmap(qr)
            } else {
                image.visibility = View.GONE
            }
            hint.text = getString(R.string.device_info_qr_offline_hint)
            urlText.text = ""
        }

        modeTabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            onlineMode = checkedId == R.id.diag_qr_mode_online
            if (onlineMode) renderOnline() else renderOffline()
        }
        renderOnline()

        val dialog = AlertDialog.Builder(ctx)
            .setView(dialogView)
            .create()
        dialog.setOnDismissListener {
            session.close()
            if (shareSession === session) shareSession = null
        }
        dialogView.findViewById<View>(R.id.diag_qr_close).setOnClickListener { dialog.dismiss() }
        dialogView.findViewById<View>(R.id.diag_qr_copy).setOnClickListener {
            val text = if (onlineMode) session.urls.firstOrNull() else offlineCode
            ?: return@setOnClickListener
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.device_info), text))
                Toast.makeText(ctx, R.string.device_info_copied, Toast.LENGTH_SHORT).show()
            }
        }
        dialog.show()
    }

    private fun qrBitmap(content: String, size: Int): Bitmap {
        val hints = mapOf<EncodeHintType, Any>(EncodeHintType.MARGIN to 1, EncodeHintType.CHARACTER_SET to "UTF-8")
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
