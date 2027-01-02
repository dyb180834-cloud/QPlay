package com.andrerinas.openheadunit.carlife

import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * CMD 内容加密：AES/ECB/PKCS5Padding，密钥 16/24/32 字节。
 * 自 0x1806e（MD_ENCRYPT_READY）起生效，加密作用于整个 body。
 */
object Aes {

    private const val TRANSFORM = "AES/ECB/PKCS5Padding"
    private const val TRANSFORM_RAW = "AES/ECB/NoPadding"

    /** 复用 Cipher 实例（ThreadLocal 保证线程安全），省去每块 Cipher.getInstance 与密钥展开开销。 */
    private val pkcs5Cipher = object : ThreadLocal<Cipher>() {
        override fun initialValue(): Cipher = Cipher.getInstance(TRANSFORM)
    }
    private val rawCipher = object : ThreadLocal<Cipher>() {
        override fun initialValue(): Cipher = Cipher.getInstance(TRANSFORM_RAW)
    }

    /** 从解出来的明文里挑出合法的 AES 密钥长度；挑不到返回 null。 */
    @JvmStatic
    fun normalizeKey(raw: ByteArray?): ByteArray? {
        if (raw == null) {
            return null
        }
        if (raw.size == 16 || raw.size == 24 || raw.size == 32) {
            return raw
        }
        // 密钥可能包装成 ASCII hex 或 base64
        val s = String(raw, StandardCharsets.US_ASCII).trim()
        if (s.matches(Regex("[0-9a-fA-F]{32}|[0-9a-fA-F]{48}|[0-9a-fA-F]{64}"))) {
            return hexToBytes(s)
        }
        try {
            val b = Base64.getDecoder().decode(s)
            if (b.size == 16 || b.size == 24 || b.size == 32) {
                return b
            }
        } catch (ignored: Throwable) {
        }
        // 兜底：取前 16 字节（如 384 字节的 SRP 共享密钥）
        if (raw.size >= 16) {
            val k = ByteArray(16)
            System.arraycopy(raw, 0, k, 0, 16)
            CpLog.w("AES", "Key is " + raw.size + "B (not a standard length), using the first 16 bytes")
            return k
        }
        return null
    }

    @JvmStatic
    fun encrypt(key: ByteArray?, plain: ByteArray?): ByteArray? {
        if (key == null) {
            return plain
        }
        return try {
            val c = pkcs5Cipher.get()!!
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
            c.doFinal(plain ?: ByteArray(0))
        } catch (e: Throwable) {
            CpLog.e("AES", "Encryption failed", e)
            plain
        }
    }

    /**
     * PKCS5 解密。解密失败返回 **null**（不再把密文原样返回——旧行为会让失败块看起来像「密文即明文」透传给解码器造成花屏）。
     * 注意：只在确已加密的链路或探测时调用；明文链路由 [CarlifePlusLink] 的 videoCrypto==2 直接旁路。
     */
    @JvmStatic
    fun decrypt(key: ByteArray?, cipher: ByteArray?): ByteArray? {
        if (key == null) {
            return null
        }
        return try {
            val c = pkcs5Cipher.get()!!
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
            c.doFinal(cipher ?: ByteArray(0))
        } catch (e: Throwable) {
            null
        }
    }

    /** NoPadding 整块解密：媒体流可能按 16 字节硬切。解密失败返回 null，绝不返回密文。 */
    @JvmStatic
    fun decryptRaw(key: ByteArray?, cipher: ByteArray?): ByteArray? {
        if (key == null || cipher == null || cipher.isEmpty() || cipher.size % 16 != 0) {
            return null
        }
        return try {
            val c = rawCipher.get()!!
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
            c.doFinal(cipher)
        } catch (e: Throwable) {
            null
        }
    }

    private fun hexToBytes(s: String): ByteArray {
        val b = ByteArray(s.length / 2)
        for (i in b.indices) {
            b[i] = s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return b
    }
}
