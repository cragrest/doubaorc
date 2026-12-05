package com.windrest.doubaorc

import android.content.Context

/**
 * 配置存储。用 SharedPreferences：单设备、单用户，值不大，加密存储的额外依赖不值得。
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
    private const val KEY_CURSOR = "show_cursor"
    private const val KEY_RESTORE = "restore_app"

    /** 传输方式：ws 为自建服务端，ntfy 为公共通道。 */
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

    /** 是否在屏幕上画出执行落点。默认开。 */
    fun floatProgress(ctx: Context): Boolean = prefs(ctx).getBoolean("float_progress", true)

    fun setFloatProgress(ctx: Context, on: Boolean) =
        prefs(ctx).edit().putBoolean("float_progress", on).apply()

    fun cursorEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_CURSOR, true)
    fun setCursorEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_CURSOR, on).apply()
    }

    /** 执行完是否把原来前台的应用拉回来。默认开。 */
    fun restoreEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_RESTORE, true)
    fun setRestoreEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_RESTORE, on).apply()
    }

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

    /** 回执 topic 加后缀 r，避免本端发出的消息被本端读到。 */
    fun replyTopic(ctx: Context): String {
        val t = ntfyTopic(ctx)
        return if (t.isEmpty()) "" else t + "r"
    }

    /** 把裸域名或裸 IP 补成完整的 ws 地址。 */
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
