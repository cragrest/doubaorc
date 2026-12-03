package com.windrest.doubaorc

import android.util.Base64
import org.json.JSONObject
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 公共通道上的消息信封。
 *
 * 为什么所有字段都要塞进 data 再做 base64：
 * 公共 topic 是明文可见的，且 JSON 序列化在不同实现里字段顺序不一定一致。
 * 如果直接对 JSON 文本签名，发送方（curl / python）和接收方（Kotlin）算出来的
 * 字符串可能差一个空格就验签失败。所以统一成"base64 字符串 + 对该字符串签名"，
 * 逐字节一致，跨语言不会出错。
 *
 * 签名不是为了加密（内容仍是明文），是为了**防伪造**：别人猜到 topic 也发不进有效指令。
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

    /** 签名覆盖面：v1 是 data；v2 是 "kind:id:seq:data"，重放时改任何一项都会验签失败。 */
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

    /** 返回 (kind, id, payload)；验签不过或格式不对返回 null。 */
    fun open(raw: String, key: String): Triple<String, String, JSONObject>? {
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
