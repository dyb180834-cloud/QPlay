package com.qplay.app.update

import android.content.Context
import android.os.Build
import android.os.StatFs
import com.andrerinas.openheadunit.utils.AppLog
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 下载与校验（IO 层）。
 *
 * 设计约束（技术方案 §5.5）：
 *
 *  1. 落盘到 `getExternalFilesDir(null)/updates/` —— **不用 cacheDir**：Shizuku 以 shell uid
 *     执行 `pm install` 时读不到 App 私有目录（Unix 0700 + SELinux）。App 专属外部目录无需任何
 *     存储权限（全 API 级别），且 `provider_paths.xml` 的 external-files-path 已覆盖 FileProvider。
 *  2. 下载前 [StatFs] 预检剩余空间（阈值 32MB：现包约 15MB，留一倍余量），
 *     下载中另有 64MB 硬上限（Content-Length 预检 + 流式硬断）—— 防劫持/故障响应写满分区；
 *  3. 写 `.part` 临时文件，完成后原子 rename —— 防进程被杀留半包被下次误用。
 *  4. 流式写盘同时算 sha256（不搞二次读文件）。
 *  5. sha256 取 raw 文件解析**第一个 64 位 hex token**（兼容 0.1.4 式 `hex *path` 格式）；
 *     不匹配 → 删临时文件、按失败处理 —— **绝不安装校验失败的包**。
 *  6. 断点续传不做（实测服务端忽略 Range）；失败即整包重下，下轮再试。
 *  7. 复用：若同名安装包已存在且 sha256 与远端（或本地 sidecar）一致，直接返回，不重新下载
 *     —— 「下载完没点安装，下次再点检查更新」不再白等一遍（0.2.9.6）。
 */
class UpdateDownloader(private val context: Context) {

    sealed class Result {
        data class Success(val apk: File, val versionName: String) : Result()

        /**
         * @param kind 失败分类（UI 按 kind 映射文案，见 [UpdateFailKind]）；
         *   reason 仅进日志
         */
        data class Failure(
            val reason: String,
            val kind: UpdateFailKind = UpdateFailKind.OTHER
        ) : Result()
    }

    fun download(release: RemoteRelease): Result {
        val fileName = apkFileName(release.apkUrl)
            ?: return Result.Failure("apkUrl 末段不是合法文件名：${release.apkUrl}")
        val dir = updateDir(context)
            ?: return Result.Failure("getExternalFilesDir 返回 null")
        if (!dir.isDirectory && !dir.mkdirs()) {
            return Result.Failure("无法创建目录 ${dir.absolutePath}", UpdateFailKind.FILE_IO)
        }

        if (!FreeSpace.hasRoom(dir, MIN_FREE_BYTES)) {
            return Result.Failure(
                "剩余空间不足（需 ${MIN_FREE_BYTES / 1024 / 1024}MB）",
                UpdateFailKind.SPACE
            )
        }

        val part = File(dir, "$fileName.part")
        val final = File(dir, fileName)
        // 先尝试复用已下载好的包：校验通过就直接返回，绝不重复下载（用户核心诉求）。
        if (final.isFile) {
            val reused = tryReuse(release, final)
            if (reused != null) {
                clearOldApks(dir, keep = fileName)
                return reused
            }
            AppLog.i("更新下载：已有安装包 ${final.name} 校验未通过，删除后重新下载")
        }
        part.delete()
        final.delete()
        sidecarOf(final).delete()

        val digest = MessageDigest.getInstance("SHA-256")
        var conn: HttpURLConnection? = null
        try {
            conn = open(release.apkUrl)
            val code = conn.responseCode
            if (code !in 200..299) {
                return Result.Failure("下载 HTTP $code", UpdateFailKind.NETWORK)
            }
            val stream = conn.inputStream ?: return Result.Failure("下载响应无 body", UpdateFailKind.NETWORK)
            // 声明大小预检：-1 表示服务端没给 Content-Length，交给流式硬断
            val declared = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                conn.contentLengthLong
            } else {
                conn.contentLength.toLong()
            }
            if (declared > MAX_APK_BYTES) {
                part.delete()
                return Result.Failure(
                    "下载文件声明大小 $declared 超过 ${MAX_APK_BYTES / 1024 / 1024}MB 上限",
                    UpdateFailKind.SPACE
                )
            }
            var total = 0L
            var oversize = false
            FileOutputStream(part).use { out ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_APK_BYTES) {
                        oversize = true
                        break
                    }
                    digest.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
                out.flush()
            }
            if (oversize) {
                // 流式硬断：sha256 校验根本轮不到上场，先保住分区
                part.delete()
                return Result.Failure(
                    "下载文件超过 ${MAX_APK_BYTES / 1024 / 1024}MB 上限（已收 $total 字节），已中断",
                    UpdateFailKind.SPACE
                )
            }
            AppLog.i("更新下载：$fileName 落盘 $total 字节，开始校验 sha256")

            // sha256：清单内联值优先（不再多一次网络请求）；否则拉 raw 文件（同样跟随 302）
            val expected = Sha256Text.parseHex(release.sha256)
                ?: Sha256Text.parseHex(HttpSupport.getText(release.sha256Url))
            if (expected == null) {
                part.delete()
                return Result.Failure(
                    "sha256 校验值缺失或无法解析（${release.sha256 ?: release.sha256Url}）",
                    UpdateFailKind.CHECKSUM
                )
            }
            val actual = Sha256Text.hex(digest.digest())
            if (!Sha256Text.matches(expected, actual)) {
                part.delete()
                AppLog.w("更新下载：sha256 不匹配，已删除半成品（期望 $expected，实得 $actual）")
                return Result.Failure("sha256 不匹配", UpdateFailKind.CHECKSUM)
            }

            if (!part.renameTo(final)) {
                part.delete()
                return Result.Failure("原子 rename 失败", UpdateFailKind.FILE_IO)
            }
            writeSidecar(final, actual)
            clearOldApks(dir, keep = fileName)
            AppLog.i("更新下载：校验通过（$actual），安装包就绪 ${final.absolutePath}")
            return Result.Success(final, release.versionName)
        } catch (e: Exception) {
            part.delete()
            AppLog.w("更新下载失败：${e.javaClass.simpleName}: ${e.message}")
            return Result.Failure("下载异常：${e.message}")
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * 复用已经下载好的安装包。
     *
     * 校验顺序：远端 sha256（最权威）→ 下载成功时写下的本地 sidecar（离线/弱网兜底）。
     * 两者都拿不到、或都对不上 → 返回 null，让调用方删除重下。
     */
    private fun tryReuse(release: RemoteRelease, file: File): Result.Success? {
        val actual = try {
            sha256Of(file)
        } catch (e: Exception) {
            AppLog.w("更新下载：复用校验读取失败：${e.message}")
            return null
        }
        if (actual.isBlank()) return null
        val remote = Sha256Text.parseHex(release.sha256) ?: try {
            Sha256Text.parseHex(HttpSupport.getText(release.sha256Url))
        } catch (e: Exception) {
            null
        }
        val local = Sha256Text.parseHex(readSidecar(file))
        val trusted = if (remote != null) {
            Sha256Text.matches(remote, actual)
        } else {
            Sha256Text.matches(local, actual)
        }
        if (!trusted) {
            AppLog.i("更新下载：已有包校验不通过（remote=${remote ?: "?"}, local=${local ?: "?"}）")
            return null
        }
        AppLog.i("更新下载：复用已下载安装包 ${file.name}（${file.length()} 字节，sha256=$actual）")
        return Result.Success(file, release.versionName)
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return Sha256Text.hex(digest.digest())
    }

    private fun sidecarOf(apk: File): File = File(apk.parentFile, "${apk.name}.sha256")

    private fun writeSidecar(apk: File, hex: String) {
        try {
            sidecarOf(apk).writeText(hex)
        } catch (_: Exception) {
            // sidecar 只是加速/兜底，写不进去不影响主流程
        }
    }

    private fun readSidecar(apk: File): String? = try {
        sidecarOf(apk).takeIf { it.isFile }?.readText()
    } catch (_: Exception) {
        null
    }

    /** 只保留本次安装包及其 sidecar，清掉历史版本（外部目录里的陈旧 APK）。 */
    private fun clearOldApks(dir: File, keep: String) {
        val keepSidecar = "$keep.sha256"
        dir.listFiles { f ->
            f.isFile && (
                (f.name.endsWith(".apk") && f.name != keep) ||
                    (f.name.endsWith(".apk.sha256") && f.name != keepSidecar)
                )
        }?.forEach { it.delete() }
    }

    private fun open(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", HttpSupport.USER_AGENT)
        return conn
    }

    companion object {
        private const val DIR_NAME = "updates"
        private const val MIN_FREE_BYTES = 32L * 1024 * 1024

        /** 单包大小硬上限：现包约 15MB，留 4 倍余量；超出即中断，防写满分区。 */
        private const val MAX_APK_BYTES = 64L * 1024 * 1024
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 60_000

        internal fun updateDir(context: Context): File? =
            context.getExternalFilesDir(null)?.let { File(it, DIR_NAME) }

        /** 已经下载到本地的同一个版本（不校验，仅用于 UI 判断是否走「准备已有安装包」）。 */
        internal fun cachedApk(context: Context, release: RemoteRelease): File? {
            val name = apkFileName(release.apkUrl) ?: return null
            val dir = updateDir(context) ?: return null
            return File(dir, name).takeIf { it.isFile && it.length() > 0 }
        }
    }
}

private val APK_NAME = Regex("""^[0-9A-Za-z._-]+\.apk$""")

/**
 * 从 apkUrl 末段取文件名，拒绝一切非 `[0-9A-Za-z._-]+.apk` 的形态
 * （查询串 / 路径穿越 / 半成品名一律不接）。internal：单测可直连。
 */
internal fun apkFileName(url: String): String? {
    val name = url.substringBefore('?').substringAfterLast('/')
    return name.takeIf { APK_NAME.matches(it) }
}

/** sha256 文本/比对的纯解析 helper（单测覆盖，兼容 0.1.4 式 `hex *path` 格式）。 */
object Sha256Text {

    private val HEX64 = Regex("[0-9a-fA-F]{64}")

    /** 取文本中第一个 64 位 hex token；裸 hex 与 `hex *path` 两种格式都兼容。 */
    fun parseHex(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return HEX64.find(text)?.value?.lowercase()
    }

    fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4]).append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    fun matches(expected: String?, actual: String?): Boolean {
        if (expected == null || actual == null) return false
        return expected.equals(actual, ignoreCase = true)
    }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
}

/** 剩余空间预检（纯壳，逻辑走 StatFs）。 */
internal object FreeSpace {

    fun hasRoom(dir: File, minBytes: Long): Boolean = try {
        val stat = StatFs(dir.absolutePath)
        val free = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2) {
            stat.availableBytes
        } else {
            @Suppress("DEPRECATION")
            stat.blockSize.toLong() * stat.availableBlocks.toLong()
        }
        free >= minBytes
    } catch (e: Exception) {
        AppLog.w("更新下载：StatFs 预检失败（${e.message}），按空间不足处理")
        false
    }
}
