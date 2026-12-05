package com.windrest.doubaorc

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 开机与升级后拉起服务。
 *
 * 只在开关打开且通道已配置时启动，避免装完就在后台常驻。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return

        if (!Config.autostart(context)) return
        // ntfy 模式下 url 为空，判据要按当前传输方式取，否则开机不自启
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
