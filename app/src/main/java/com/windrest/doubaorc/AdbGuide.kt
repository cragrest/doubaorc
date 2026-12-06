package com.windrest.doubaorc

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput

/**
 * 无线调试的配对引导。
 *
 * 手输配对码有四五位、还会过期，用户来回切应用很容易输错，所以把输入框做进通知里：
 * 通知展开就能填码，填完直接尝试配对，不用回到 App。
 *
 * 配对本身用 `adb pair`：免 root 场景下走 Shizuku 给的 shell 身份，
 * 有 root 就直接 su。手机上没有 adb 二进制时如实报出来，不做假的成功提示。
 */
object AdbGuide {

    const val CHANNEL_ID = "adb_pair"
    const val KEY_CODE = "pair_code"
    const val ACTION_CODE = "com.windrest.doubaorc.ADB_PAIR_CODE"
    private const val NOTIF_ID = 4107

    fun show(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "无线调试配对", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "在通知里填配对码，直接连无线调试" }
            )
        }

        val reply = RemoteInput.Builder(KEY_CODE)
            .setLabel("配对码")
            .build()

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
                "先在开发者选项里打开「无线调试」，点「使用配对码配对设备」，" +
                    "把屏幕上出现的 6 位配对码填到下面，手机会自己去配对。"
            ))
            .setContentIntent(open)
            .addAction(action)
            .setAutoCancel(true)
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

    /**
     * 用配对码连一次。配对端口每次都不一样，先从 mDNS 找到 `_adb-tls-pairing` 的地址再配对。
     */
    fun pair(ctx: Context, code: String): String {
        val clean = code.trim()
        if (clean.length !in 4..12) return "配对码看着不对（${clean.length} 位）"

        val mdns = ShellBridge.exec("adb mdns services 2>/dev/null")
        val addr = mdns.out.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.contains("_adb-tls-pairing") }
            ?.split(Regex("\\s+"))
            ?.lastOrNull()
            ?.trim()

        if (addr.isNullOrEmpty()) {
            return "没找到配对端口：先在开发者选项里点开「使用配对码配对设备」，让手机把端口亮出来再填码"
        }
        val r = ShellBridge.exec("adb pair $addr $clean", 20_000)
        return if (r.ok && !r.out.contains("Failed", true) && !r.out.contains("failed", true)) {
            "已配对 $addr"
        } else {
            "配对没成功：${r.err.ifEmpty { r.out }.take(80)}"
        }
    }

    /** 无线调试二维码里带的是服务名与密码，配对地址仍旧靠 mDNS 找。 */
    fun fromQr(ctx: Context, raw: String): String? {
        if (!raw.startsWith("WIFI:T:ADB", true)) return null
        val pwd = raw.split(";")
            .firstOrNull { it.startsWith("P:", true) }
            ?.removePrefix("P:")
            ?.removePrefix("p:")
            ?: return null
        return pair(ctx, pwd)
    }
}

class AdbCodeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val results = RemoteInput.getResultsFromIntent(intent) ?: return
        val code = results.getCharSequence(AdbGuide.KEY_CODE)?.toString().orEmpty()
        if (code.isEmpty()) return
        val msg = AdbGuide.pair(context, code)
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.notify(
            4107,
            NotificationCompat.Builder(context, AdbGuide.CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(msg)
                .setContentText("回 App 看调试状态")
                .setAutoCancel(true)
                .build()
        )
        context.getSharedPreferences("bridge", Context.MODE_PRIVATE).edit()
            .putString("adb_last_pair", msg).apply()
    }
}
