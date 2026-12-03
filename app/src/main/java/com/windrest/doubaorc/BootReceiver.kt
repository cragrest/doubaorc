package com.windrest.doubaorc

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 开机自启。这是 App 形态相对 Termux 的核心好处之一：
 * `while true` 那种穷人守护活不过重启，这里能。
 *
 * 只在用户配过通道 + 打开了自启开关时才拉起，
 * 避免装完就莫名其妙在后台跑。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return

        if (!Config.autostart(context)) return
        // 走公共通道时 url 是空的，判据要按当前传输方式选，否则 ntfy 模式下开机不会自启
        val hasTarget = if (Config.mode(context) == Config.MODE_NTFY) {
            Config.ntfyTopic(context).isNotEmpty()
        } else {
            Config.url(context).isNotEmpty()
        }
        if (!hasTarget) return

        val svc = Intent(context, BridgeService::class.java)
            .setAction(BridgeService.ACTION_START)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(svc)
        } else {
            context.startService(svc)
        }
    }
}
