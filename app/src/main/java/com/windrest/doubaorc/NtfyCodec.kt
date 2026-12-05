package com.windrest.doubaorc

import android.util.Base64
import org.json.JSONObject
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 公共通道上的消息信封：{v, kind, id, seq, data, sig}，data 为业务 JSON 的 base64。
 *
 * 只签 data 的 base64 串而不是 JSON 原文：JSON 序列化在各语言里字段顺序和空格不保证一致，
 * 直接签原文会让 curl / python 端的签名和 Kotlin 端对不上。签 base64 逐字节可比。
 * 签名不提供保密（内容仍是明文），只防伪造：知道 topic 的人发不进有效指令。
 */
object NtfyCodec {

    private const val ALGO = "HmacSHA256"

    /** v1 只签 data；v2 把 kind/id/seq 一起签，一条回执不能被搬去冒充别的任务。 */
    private const val VERSION = 2

    fun sign(key: String, data: String): String {
        if (key.isEmpty()) return ""
        val mac = Mac.getInstance(ALGO)
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), ALGO))
        val bytes = mac.doFinal(data.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(String.format("%02x", b))
        return sb.toString().take(32)
    }

    /** v1 只签 data；v2 覆盖 kind:id:seq:data，改动任一字段都会验签失败。 */
    private fun signedPart(kind: String, id: String, seq: Int, data: String, v: Int): String =
        if (v >= 2) "$kind:$id:$seq:$data" else data

    fun envelope(kind: String, id: String, seq: Int, payload: JSONObject, key: String): String {
        val b64 = Base64.encodeToString(
            payload.toString().toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP
        )
        return JSONObject()
            .put("v", VERSION)
            .put("kind", kind)
            .put("id", id)
            .put("seq", seq)
            .put("data", b64)
            .put("sig", sign(key, signedPart(kind, id, seq, b64, VERSION)))
            .toString()
    }

    /** 返回 (kind, id, payload)；验签失败或格式不合法时返回 null。 */
    fun open(raw: String, key: String): Triple<String, String, JSONObject>? {
        // 通道上来的是任意文本，解析失败即视为无效消息，由调用方丢弃
        val env = try {
            JSONObject(raw)
        } catch (t: Throwable) {
            return null
        }
        val v = env.optInt("v", 0)
        if (v != 1 && v != 2) return null

        val data = env.optString("data")
        if (data.isEmpty()) return null

        if (key.isNotEmpty()) {
            val expect = sign(
                key,
                signedPart(env.optString("kind"), env.optString("id"), env.optInt("seq"), data, v)
            )
            if (!expect.equals(env.optString("sig"), ignoreCase = true)) return null
        }

        val payload = try {
            JSONObject(String(Base64.decode(data, Base64.NO_WRAP), Charsets.UTF_8))
        } catch (t: Throwable) {
            return null
        }
        return Triple(env.optString("kind"), env.optString("id"), payload)
    }
}
