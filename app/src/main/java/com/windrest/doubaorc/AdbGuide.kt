package com.windrest.doubaorc

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 无线调试的配对引导。
 *
 * 配对要三样东西同时对上：6 位码、配对端口、以及对话框还开着。
 * 端口每次都变，只能现场找——先问系统的 mDNS（NsdManager），问不到再退回
 * `adb mdns services`；两条都不通就如实说没找到，不编造一个"配对成功"。
 *
 * 配对码走通知里的 RemoteInput：中文输入法会带全角数字和空格进来，所以先归一化再比长度。
 */
object AdbGuide {

    const val CHANNEL_ID = "adb_pair"
    const val KEY_CODE = "pair_code"
    const val ACTION_CODE = "com.windrest.doubaorc.ADB_PAIR_CODE"
    private const val NOTIF_ID = 4107
    private const val PREF_LAST = "adb_last_pair"

    private const val PAIR_SVC = "_adb-tls-pairing._tcp"
    private const val CONNECT_SVC = "_adb-tls-connect._tcp"

    fun show(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "无线调试配对", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "在通知里填配对码，直接连无线调试" }
            )
        }

        val reply = RemoteInput.Builder(KEY_CODE)
            .setLabel("6 位配对码")
            .build()

        // FLAG_MUTABLE 是 RemoteInput 的硬要求：系统要把填进去的文字塞回 Intent
        val submit = PendingIntent.getBroadcast(
            ctx, 1,
            Intent(ctx, AdbCodeReceiver::class.java).setAction(ACTION_CODE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )

        val action = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send, "填入配对码", submit
        ).addRemoteInput(reply).build()

        val open = PendingIntent.getActivity(
            ctx, 2, devOptionsIntent(), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("无线调试：还差配对码")
            .setContentText("点「填入配对码」输入手机上显示的那 6 位")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "开发者选项 → 无线调试 → 使用配对码配对设备，屏幕上会出现 6 位码。" +
                    "把它填到下面，手机会自己找端口并配对。对话框别急着关，端口只在它开着时广播。"
            ))
            .setContentIntent(open)
            .addAction(action)
            // 不要自动消：配对结果要用同一个通知回写
            .setAutoCancel(false)
            .setOngoing(false)
            .build()
        nm.notify(NOTIF_ID, n)
    }

    fun devOptionsIntent(): Intent =
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 无线调试页在部分机型上是独立 Activity，找不到就退回开发者选项。 */
    fun wirelessIntent(): Intent =
        Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun lastResult(ctx: Context): String =
        ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE).getString(PREF_LAST, "").orEmpty()

    /**
     * 全角数字转半角、只留数字。
     * 配对码是纯数字，混进来的空格、换行、全角字符都是"码明明对却配不上"的常见来源。
     */
    fun normalizeCode(raw: String): String = buildString {
        for (c in raw) {
            when (c) {
                in '0'..'9' -> append(c)
                in '０'..'９' -> append('0' + (c - '０'))
            }
        }
    }

    /** adb 在 shell 或 root 上是秒级的阻塞调用，只能在后台线程跑。 */
    fun pairAsync(ctx: Context, code: String) {
        val app = ctx.applicationContext
        Thread { runPair(app, code) }.start()
    }

    fun runPair(ctx: Context, rawCode: String) {
        val code = normalizeCode(rawCode)
        if (code.length != 6) {
            finish(ctx, "配对码应是 6 位数字", "读到 ${code.length} 位，重新点一次「填入配对码」")
            return
        }
        if (!ShellBridge.hasRoot() && !ShellBridge.shizukuGranted()) {
            finish(ctx, "配对要 shell 身份", "先给 Shizuku 授权，或用 root")
            return
        }
        val adb = adbPath()
        if (adb == null) {
            finish(ctx, "系统里没有 adb", "这条路走不通：改用电脑执行 adb pair，或扫码")
            return
        }
        if (!supportsPair(adb)) {
            finish(ctx, "这台的 adb 不认识 pair", "版本太旧，只能用电脑配对")
            return
        }

        progress(ctx, "正在找配对端口", "别关掉「使用配对码配对设备」那一页")
        val addr = pairingAddr(ctx, adb)
        if (addr == null) {
            finish(ctx, "没找到配对端口", "对话框要开着，手机与配对端在同一 Wi-Fi")
            return
        }

        progress(ctx, "正在配对 $addr", "握手几秒，别退出")
        val r = ShellBridge.exec("$adb pair $addr $code", 25_000)
        val text = oneLine(r.out, r.err)
        if (!text.contains("Successfully paired", ignoreCase = true)) {
            finish(ctx, "配对没成功", text.ifEmpty { "没有任何输出，码可能过期了，重开对话框" }.take(120))
            return
        }

        val conn = serviceAddr(ctx, adb, CONNECT_SVC)
        if (conn == null) {
            finish(ctx, "已配对，没找到连接端口", "回无线调试页看一眼 IP 和端口")
            return
        }
        val c = ShellBridge.exec("$adb connect $conn", 15_000)
        val ct = oneLine(c.out, c.err)
        if (ct.contains("connected", ignoreCase = true)) {
            finish(ctx, "已配对并连上", conn)
        } else {
            finish(ctx, "已配对，连接没成功", ct.take(90).ifEmpty { conn })
        }
    }

    // ---------------------------------------------------------------- 找端口

    private fun pairingAddr(ctx: Context, adb: String): String? =
        serviceAddr(ctx, adb, PAIR_SVC)

    /**
     * 先走系统 mDNS：它不需要 adb 服务端，命中率高；
     * 再退回 `adb mdns services`，这条要先有 adb server，所以连续试几次。
     */
    private fun serviceAddr(ctx: Context, adb: String, svc: String): String? {
        viaNsd(ctx, svc, 7_000)?.let { return it }
        repeat(3) { i ->
            viaAdb(adb, svc)?.let { return it }
            if (i < 2) runCatching { Thread.sleep(1_500) }
        }
        return null
    }

    private fun viaNsd(ctx: Context, svc: String, timeoutMs: Long): String? {
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return null
        val latch = CountDownLatch(1)
        val started = AtomicBoolean(false)
        val hit = AtomicReference<String?>(null)

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onServiceLost(info: NsdServiceInfo?) {}
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                latch.countDown()
            }
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {
                latch.countDown()
            }
            override fun onServiceFound(info: NsdServiceInfo) {
                // 同时只挂一个 resolve，多开会互相顶掉
                if (!started.compareAndSet(false, true)) return
                runCatching {
                    @Suppress("DEPRECATION")
                    nsd.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(i: NsdServiceInfo?, errorCode: Int) {
                            started.set(false)
                        }
                        override fun onServiceResolved(r: NsdServiceInfo) {
                            val host = r.host?.hostAddress
                            if (host != null && r.port > 0) hit.set(format(host, r.port))
                            latch.countDown()
                        }
                    })
                }.onFailure { started.set(false) }
            }
        }

        val startedOk = runCatching {
            nsd.discoverServices(svc, NsdManager.PROTOCOL_DNS_SD, listener)
        }.isSuccess
        if (!startedOk) return null

        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        runCatching { nsd.stopServiceDiscovery(listener) }
        return hit.get()
    }

    private fun viaAdb(adb: String, svc: String): String? {
        // server 没起来时 mdns 子命令只会吐一行错，白等；先确保起来，失败也无所谓
        ShellBridge.exec("$adb start-server 2>&1 | tail -1", 8_000)
        val marker = svc.substringBefore("._tcp")
        val r = ShellBridge.exec("$adb mdns services 2>&1", 8_000)
        return r.out.lineSequence()
            .map { it.trim() }
            .filter { it.contains(marker) }
            .mapNotNull { line -> line.split(Regex("\\s+")).lastOrNull { it.contains(':') } }
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.endsWith(":") }
    }

    /** IPv6 地址在 adb 里要加方括号，否则冒号会和端口分隔符混在一起。 */
    private fun format(host: String, port: Int): String =
        if (host.contains(':')) "[${host.trim('[', ']')}]:$port" else "$host:$port"

    // ---------------------------------------------------------------- adb 自身

    private fun adbPath(): String? {
        val r = ShellBridge.exec(
            "command -v adb || ls /system/bin/adb /system/xbin/adb /vendor/bin/adb 2>/dev/null | head -1"
        )
        return r.out.lineSequence()
            .map { it.trim() }
            .firstOrNull { it == "adb" || it.endsWith("/adb") }
    }

    /** 平台工具 30 以前没有 pair，跑出来只会是 unknown command。 */
    private fun supportsPair(adb: String): Boolean {
        val r = ShellBridge.exec("$adb pair 2>&1 | head -3", 8_000)
        val t = (r.out + "\n" + r.err).lowercase()
        return !t.contains("unknown command") && !t.contains("unrecognized")
    }

    // ---------------------------------------------------------------- 通知回写

    private fun oneLine(vararg parts: String): String =
        parts.joinToString("\n").lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" / ")

    private fun progress(ctx: Context, title: String, text: String) = post(ctx, title, text, false)

    private fun finish(ctx: Context, title: String, text: String) {
        post(ctx, title, text, true)
        ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE).edit()
            .putString(PREF_LAST, "$title · $text")
            .apply()
    }

    private fun post(ctx: Context, title: String, text: String, done: Boolean) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val b = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(
                PendingIntent.getActivity(
                    ctx, 2, devOptionsIntent(),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setAutoCancel(done)
            .setOngoing(!done)
        runCatching { nm.notify(NOTIF_ID, b.build()) }
    }

    /** 无线调试二维码里带的是服务名与密码，配对地址仍旧靠 mDNS 找。 */
    fun parseQr(raw: String): String? {
        if (!raw.startsWith("WIFI:T:ADB", ignoreCase = true)) return null
        val pwd = raw.split(";")
            .firstOrNull { it.startsWith("P:", ignoreCase = true) }
            ?.substring(2)
            ?.trim()
            ?: return null
        return pwd.ifEmpty { null }
    }
}

class AdbCodeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val results = RemoteInput.getResultsFromIntent(intent) ?: return
        val code = results.getCharSequence(AdbGuide.KEY_CODE)?.toString().orEmpty()
        if (code.isEmpty()) return
        // 配对要几十秒，接收器返回后进程随时可能被收走，用 goAsync 撑住
        val pending = goAsync()
        val app = context.applicationContext
        Thread {
            try {
                AdbGuide.runPair(app, code)
            } finally {
                runCatching { pending.finish() }
            }
        }.start()
    }
}
