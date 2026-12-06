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
    private const val KEY_AUTOROUTE = "auto_route"
    private const val KEY_DEAD = "dead_servers"
    private const val KEY_TRUST = "trust_bound"
    private const val KEY_BOUND_TOPIC = "bound_topic"
    private const val KEY_QUALITY = "shot_quality"
    private const val KEY_SCALE = "shot_scale"

    /** 传输方式：ws 为自建服务端，ntfy 为公共通道。 */
    const val MODE_WS = "ws"
    const val MODE_NTFY = "ntfy"
    const val DEFAULT_SERVER = "https://ntfy.sh"

    /**
     * 备用端点是同一套 ntfy 协议，只是换了运营方。
     *
     * 不换协议才能做到"同一个 topic 换一台服务器照样通"：topic 与 key 在任意一个
     * ntfy 实例上都成立，所以额度用尽或实例挂掉时直接改 base url 即可。
     */
    private val FALLBACK_SERVERS = listOf(
        "https://ntfy.envs.net",
        "https://ntfy.tedomum.fr",
        "https://notify.utilibre.org",
        "https://ntfy.mzte.de"
    )

    /** "换一条"轮着用的公共实例：都是同一套协议，哪台活着都能通。 */
    private val CHANNEL_SERVERS = listOf(DEFAULT_SERVER) + FALLBACK_SERVERS

    /**
     * 换一条时换一台服务器。
     *
     * 只换 host 不换协议，所以生成出来的通道行依旧是 `host/topic#key`，
     * 命令行那边不用做任何区分。
     */
    fun nextChannelServer(ctx: Context): String {
        val n = prefs(ctx).getInt("channel_server_idx", 0)
        prefs(ctx).edit().putInt("channel_server_idx", (n + 1) % CHANNEL_SERVERS.size).apply()
        return CHANNEL_SERVERS[n % CHANNEL_SERVERS.size]
    }

    /** 自动多路：默认开。关掉后只连用户填的那一台。 */
    fun autoRoute(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_AUTOROUTE, true)
    fun setAutoRoute(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_AUTOROUTE, on).apply()
    }

    /**
     * 按顺序尝试的服务器列表：用户填的在前，备用在后，去重。
     *
     * 最近明确失败的（额度用完、5xx、连不上）会被挪到最后，实在全挂了才回到原顺序，
     * 免得每次都先去撞那台已经没额度的。
     */
    fun endpoints(ctx: Context): List<String> {
        val primary = ntfyServer(ctx).trimEnd('/')
        if (!autoRoute(ctx)) return listOf(primary)
        val all = (listOf(primary) + FALLBACK_SERVERS)
            .map { it.trimEnd('/') }
            .distinctBy { it.removePrefix("https://").removePrefix("http://") }
        val bad = deadServers(ctx)
        val (ok, dead) = all.partition { it !in bad }
        return if (ok.isEmpty()) all else ok + dead
    }

    /** 一台服务器被判定"暂时别用"的时长：额度按天恢复，但十分钟足够让一次会话绕过去。 */
    private const val DEAD_TTL = 10 * 60 * 1000L

    /**
     * 记录哪台刚刚出问题，存成 "host|时间戳" 的逗号串。
     *
     * 只刷新出错那一台的时间戳：早先的实现把 whole 表都写成 now，
     * 结果每失败一台，其他台的十分钟就重新计时，谁都熬不到过期。
     */
    fun markDead(ctx: Context, server: String) {
        val host = server.trimEnd('/')
        val now = System.currentTimeMillis()
        val kept = LinkedHashMap<String, Long>()
        for (item in rawDead(ctx).split(",")) {
            val parts = item.split("|")
            if (parts.size != 2) continue
            val ts = parts[1].toLongOrNull() ?: continue
            if (now - ts < DEAD_TTL) kept[parts[0]] = ts
        }
        kept[host] = now
        prefs(ctx).edit().putString(KEY_DEAD, kept.entries.joinToString(",") { "${it.key}|${it.value}" }).apply()
    }

    private fun rawDead(ctx: Context): String = prefs(ctx).getString(KEY_DEAD, "") ?: ""

    fun clearDead(ctx: Context) {
        prefs(ctx).edit().remove(KEY_DEAD).apply()
    }

    private fun deadServers(ctx: Context): Set<String> {
        val raw = prefs(ctx).getString(KEY_DEAD, "") ?: ""
        if (raw.isEmpty()) return emptySet()
        val now = System.currentTimeMillis()
        val alive = LinkedHashSet<String>()
        val fresh = ArrayList<String>()
        for (item in raw.split(",")) {
            val parts = item.split("|")
            if (parts.size != 2) continue
            val ts = parts[1].toLongOrNull() ?: continue
            if (now - ts < DEAD_TTL) {
                alive.add(parts[0])
                fresh.add(item)
            }
        }
        if (fresh.size != raw.split(",").size) {
            prefs(ctx).edit().putString(KEY_DEAD, fresh.joinToString(",")).apply()
        }
        return alive
    }

    // ---------------------------------------------------------------- 安全

    /**
     * 只接受绑定过的那条通道。默认开：绑定之后，别人另发一条通道也进不来，
     * 除非用户自己去设置里关掉这个限制。
     */
    fun trustBound(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_TRUST, true)
    fun setTrustBound(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_TRUST, on).apply()
    }

    fun boundTopic(ctx: Context): String = prefs(ctx).getString(KEY_BOUND_TOPIC, "") ?: ""

    /** 把当前通道记为受信任的那条。 */
    fun bindCurrent(ctx: Context) {
        prefs(ctx).edit().putString(KEY_BOUND_TOPIC, ntfyTopic(ctx)).apply()
    }

    /** 当前通道是否就是绑定时用的那条。没绑定过一律视为不信。 */
    fun isBoundChannel(ctx: Context): Boolean {
        val b = boundTopic(ctx)
        return b.isNotEmpty() && b == ntfyTopic(ctx)
    }

    // ---------------------------------------------------------------- 画质

    /** 截图默认 JPEG 质量。调低能省通道字节，也省 AI 端的解码开销。 */
    fun shotQuality(ctx: Context): Int = prefs(ctx).getInt(KEY_QUALITY, 85).coerceIn(30, 95)
    fun setShotQuality(ctx: Context, q: Int) {
        prefs(ctx).edit().putInt(KEY_QUALITY, q.coerceIn(30, 95)).apply()
    }

    fun shotScale(ctx: Context): Float = prefs(ctx).getFloat(KEY_SCALE, 1f).coerceIn(0.2f, 1f)
    fun setShotScale(ctx: Context, s: Float) {
        prefs(ctx).edit().putFloat(KEY_SCALE, s.coerceIn(0.2f, 1f)).apply()
    }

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
