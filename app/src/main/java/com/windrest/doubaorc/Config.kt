package com.windrest.doubaorc

import android.content.Context

/**
 * 极简配置存储。
 *
 * 刻意只用 SharedPreferences：token 是低价值但必须能改的东西，
 * 上 EncryptedSharedPreferences 会引入额外依赖，收益不大（设备本身没有多用户场景）。
 */
object Config {
    private const val PREFS = "bridge"
    private const val KEY_URL = "url"
    private const val KEY_TOKEN = "token"
    private const val KEY_AUTOSTART = "autostart"
    private const val KEY_MODE = "mode"
    private const val KEY_SERVER = "ntfy_server"
    private const val KEY_TOPIC = "ntfy_topic"
    private const val KEY_NKEY = "ntfy_key"

    /** 两种传输：直连自己的服务端（ws），或走公共通道（ntfy）。 */
    const val MODE_WS = "ws"
    const val MODE_NTFY = "ntfy"
    const val DEFAULT_SERVER = "https://ntfy.sh"

    fun mode(ctx: Context): String = prefs(ctx).getString(KEY_MODE, MODE_WS) ?: MODE_WS

    fun url(ctx: Context): String = prefs(ctx).getString(KEY_URL, "") ?: ""
    fun token(ctx: Context): String = prefs(ctx).getString(KEY_TOKEN, "") ?: ""
    fun autostart(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_AUTOSTART, true)

    fun ntfyServer(ctx: Context): String {
        val s = prefs(ctx).getString(KEY_SERVER, DEFAULT_SERVER) ?: ""
        return s.ifEmpty { DEFAULT_SERVER }
    }

    fun ntfyTopic(ctx: Context): String = prefs(ctx).getString(KEY_TOPIC, "") ?: ""
    fun ntfyKey(ctx: Context): String = prefs(ctx).getString(KEY_NKEY, "") ?: ""

    fun save(ctx: Context, url: String, token: String, autostart: Boolean) {
        prefs(ctx).edit()
            .putString(KEY_URL, url.trim())
            .putString(KEY_TOKEN, token.trim())
            .putBoolean(KEY_AUTOSTART, autostart)
            .putString(KEY_MODE, MODE_WS)
            .apply()
    }

    fun saveNtfy(ctx: Context, server: String, topic: String, key: String) {
        prefs(ctx).edit()
            .putString(KEY_SERVER, server.trim().ifEmpty { DEFAULT_SERVER })
            .putString(KEY_TOPIC, topic.trim())
            .putString(KEY_NKEY, key.trim())
            .putString(KEY_MODE, MODE_NTFY)
            .putBoolean(KEY_AUTOSTART, true)
            .apply()
    }

    /** 回执 topic：下行是 <topic>，上行是 <topic>r，避免自己发的消息被自己读到。 */
    fun replyTopic(ctx: Context): String {
        val t = ntfyTopic(ctx)
        return if (t.isEmpty()) "" else t + "r"
    }

    /** 把裸域名/裸 IP 补成完整的 ws 地址，少一个填错的机会。 */
    fun normalizeWsUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return when {
            trimmed.startsWith("ws://") || trimmed.startsWith("wss://") -> trimmed
            trimmed.startsWith("https://") -> "wss://" + trimmed.removePrefix("https://")
            trimmed.startsWith("http://") -> "ws://" + trimmed.removePrefix("http://")
            else -> "ws://$trimmed"
        }.let { if (it.endsWith("/v1/device/ws")) it else it.trimEnd('/') + "/v1/device/ws" }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
