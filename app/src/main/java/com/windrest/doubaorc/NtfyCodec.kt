package com.windrest.doubaorc

import android.util.Base64
import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 公共通道上的消息信封：{v, kind, id, seq, data, sig}。
 *
 * v3 起 data 是密文：AES-256-CTR 加密，再对整个 data 做 HMAC-SHA256 签名。
 * 通道服务方只看到一串 base64，看不到在做哪一步、截了什么屏。
 * 密钥直接从通道 key 派生，两端各算一遍，不用额外交换任何东西。
 *
 * 为什么是 CTR + HMAC 而不是 GCM：Android 有 GCM，Python 标准库没有 AES，
 * 命令行那一端为了不引第三方依赖自己实现了 CTR 与签名，两边共用同一套字节格式。
 */
object NtfyCodec {

    private const val ALGO = "HmacSHA256"
    private const val CIPHER = "AES/CTR/NoPadding"

    /** v1 明文只签 data；v2 把 kind/id/seq 一并纳入签名；v3 把 data 换成密文。 */
    private const val VERSION = 3

    fun sign(key: String, data: String): String {
        if (key.isEmpty()) return ""
        val mac = Mac.getInstance(ALGO)
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), ALGO))
        val bytes = mac.doFinal(data.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(String.format("%02x", b))
        return sb.toString().take(32)
    }

    /** v1 只签 data；v2 起覆盖 kind:id:seq:data，改动任一字段都会验签失败。 */
    private fun signedPart(kind: String, id: String, seq: Int, data: String, v: Int): String =
        if (v >= 2) "$kind:$id:$seq:$data" else data

    /** key 只当口令用：先哈希成 32 字节，避免用户填的短串直接当密钥。 */
    private fun secret(key: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))

    private fun crypt(key: String, iv: ByteArray, input: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(secret(key), "AES"), IvParameterSpec(iv))
        return cipher.doFinal(input)
    }

    fun envelope(kind: String, id: String, seq: Int, payload: JSONObject, key: String): String {
        val plain = payload.toString().toByteArray(Charsets.UTF_8)

        // 没有 key 时退化成明文（旧通道、自测场景），有 key 才加密
        val b64 = if (key.isEmpty()) {
            Base64.encodeToString(plain, Base64.NO_WRAP)
        } else {
            // 前 8 字节随机，后 8 字节留给计数器；CTR 需要 16 字节 IV
            val nonce = ByteArray(8).also { java.security.SecureRandom().nextBytes(it) }
            val iv = ByteArray(16).also { System.arraycopy(nonce, 0, it, 0, 8) }
            val ct = crypt(key, iv, plain)
            Base64.encodeToString(nonce + ct, Base64.NO_WRAP)
        }

        return JSONObject()
            .put("v", VERSION)
            .put("kind", kind)
            .put("id", id)
            .put("seq", seq)
            .put("data", b64)
            .put("sig", sign(key, signedPart(kind, id, seq, b64, VERSION)))
            .toString()
    }

    /** 返回 (kind, id, payload)；验签失败、解密失败或格式不合法时返回 null。 */
    fun open(raw: String, key: String): Triple<String, String, JSONObject>? {
        // 通道上来的是任意文本，解析失败即视为无效消息，由调用方丢弃
        val env = try {
            JSONObject(raw)
        } catch (t: Throwable) {
            return null
        }
        val v = env.optInt("v", 0)
        if (v < 1 || v > 3) return null

        val data = env.optString("data")
        if (data.isEmpty()) return null

        if (key.isNotEmpty()) {
            val expect = sign(
                key,
                signedPart(env.optString("kind"), env.optString("id"), env.optInt("seq"), data, v)
            )
            if (!expect.equals(env.optString("sig"), ignoreCase = true)) return null
        }

        val plain = try {
            val bytes = Base64.decode(data, Base64.NO_WRAP)
            if (v >= 3 && key.isNotEmpty()) {
                if (bytes.size < 9) return null
                val iv = ByteArray(16).also { System.arraycopy(bytes, 0, it, 0, 8) }
                crypt(key, iv, bytes.copyOfRange(8, bytes.size))
            } else {
                bytes
            }
        } catch (t: Throwable) {
            return null
        }

        val payload = try {
            JSONObject(String(plain, Charsets.UTF_8))
        } catch (t: Throwable) {
            return null
        }
        return Triple(env.optString("kind"), env.optString("id"), payload)
    }
}
