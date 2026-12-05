package com.windrest.doubaorc

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import rikka.shizuku.Shizuku
import moe.shizuku.server.IRemoteProcess
import java.util.concurrent.TimeUnit

/**
 * shell 命令出口，按身份优先级取一条路：root 的 su，其次 Shizuku 借来的 shell（uid 2000），
 * 两者都没有时返回失败，不伪造成功。
 *
 * 副屏走 `settings put global overlay_display_devices`，而不是
 * DisplayManager.createVirtualDisplay：后者要系统级权限，普通应用拿不到 surface；
 * 前者是系统自身的模拟辅助显示开关，shell 身份即可写。
 */
object ShellBridge {

    data class Res(val ok: Boolean, val out: String, val err: String) {
        fun message(): String = when {
            ok -> out.ifEmpty { "完成" }
            err.isNotEmpty() -> err
            out.isNotEmpty() -> out
            else -> "执行失败"
        }
    }

    private const val OVERLAY_KEY = "overlay_display_devices"
    private const val SPEC = "1080x1920/320"

    private var appContext: Context? = null

    fun attach(ctx: Context) {
        appContext = ctx.applicationContext
    }

    private fun ctx(): Context? = appContext

    // ---------------------------------------------------------------- 身份

    @Volatile private var rootCache: Boolean? = null
    @Volatile private var rootCheckedAt = 0L

    /** root 检测结果缓存 30 秒，避免每次刷新界面都拉起 su。 */
    fun hasRoot(): Boolean {
        val now = System.currentTimeMillis()
        val c = rootCache
        if (c != null && now - rootCheckedAt < 30_000) return c
        val result = runCatching {
            val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
            val done = p.waitFor(4, TimeUnit.SECONDS)
            val text = p.inputStream.bufferedReader().readText()
            if (!done) p.destroy()
            done && text.contains("uid=0")
        }.getOrDefault(false)
        rootCache = result
        rootCheckedAt = now
        return result
    }

    /** 授权返回后立刻重查，不必等缓存过期。 */
    fun invalidateRootCache() {
        rootCache = null
        rootCheckedAt = 0L
    }

    fun shizukuAvailable(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun shizukuGranted(): Boolean = runCatching {
        shizukuAvailable() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** 当前可用的最高权限，供界面显示。 */
    fun levelText(): String = when {
        hasRoot() -> "Root"
        shizukuGranted() -> "Shizuku（shell）"
        shizukuAvailable() -> "Shizuku 已安装，未授权"
        else -> "仅普通权限"
    }

    // ---------------------------------------------------------------- 执行

    fun exec(cmd: String, timeoutMs: Long = 12_000): Res = when {
        hasRoot() -> runCatching {
            drain(ProcessBuilder("su", "-c", cmd).redirectErrorStream(false).start(), timeoutMs)
        }.getOrElse { Res(false, "", "su 不可用：${it.message}") }

        shizukuGranted() -> runShizuku(cmd, timeoutMs)

        else -> Res(false, "", "没有 root，也没有可用的 Shizuku 授权")
    }

    private fun runShizuku(cmd: String, timeoutMs: Long): Res = runCatching {
        // Shizuku 的 api 模块把 newProcess 设为 hidden，这里直接调 aidl；
        // 授权仍在服务端校验，未授权的调用会被拒。
        val svc = moe.shizuku.server.IShizukuService.Stub.asInterface(Shizuku.getBinder())
            ?: return Res(false, "", "Shizuku 服务未就绪")
        val remote = svc.newProcess(arrayOf("sh", "-c", cmd), null, "/")
            ?: return Res(false, "", "Shizuku 拒绝了这次调用")
        drainRemote(remote, timeoutMs)
    }.getOrElse { Res(false, "", "Shizuku 执行失败：${it.message}") }

    private fun drainRemote(p: IRemoteProcess, timeoutMs: Long): Res {
        val out = StringBuilder()
        val err = StringBuilder()
        val ins = runCatching { android.os.ParcelFileDescriptor.AutoCloseInputStream(p.getInputStream()) }.getOrNull()
        val es = runCatching { android.os.ParcelFileDescriptor.AutoCloseInputStream(p.getErrorStream()) }.getOrNull()
        val to = Thread { runCatching { ins?.bufferedReader()?.forEachLine { out.append(it).append('\n') } } }
        val te = Thread { runCatching { es?.bufferedReader()?.forEachLine { err.append(it).append('\n') } } }
        to.start(); te.start()
        val done = runCatching { p.waitForTimeout(timeoutMs, "ms") }.getOrDefault(false)
        if (!done) runCatching { p.destroy() }
        runCatching { to.join(900) }
        runCatching { te.join(900) }
        val code = if (done) runCatching { p.exitValue() }.getOrDefault(-1) else -1
        return Res(code == 0, out.toString().trim(), err.toString().trim().ifEmpty { if (done) "" else "超时（${timeoutMs}ms）" })
    }

    private fun drain(p: Process, timeoutMs: Long): Res {
        val out = StringBuilder()
        val err = StringBuilder()
        val to = Thread { runCatching { p.inputStream.bufferedReader().forEachLine { out.append(it).append('\n') } } }
        val te = Thread { runCatching { p.errorStream.bufferedReader().forEachLine { err.append(it).append('\n') } } }
        to.start(); te.start()
        val done = runCatching { p.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!done) runCatching { p.destroy() }
        runCatching { to.join(900) }
        runCatching { te.join(900) }
        val code = if (done) runCatching { p.exitValue() }.getOrDefault(-1) else -1
        return Res(code == 0, out.toString().trim(), err.toString().trim().ifEmpty {
            if (done) "" else "超时（${timeoutMs}ms）"
        })
    }

    // ---------------------------------------------------------------- 副屏

    fun virtualDisplayRaw(): String = runCatching {
        ctx()?.let { Settings.Global.getString(it.contentResolver, OVERLAY_KEY) } ?: ""
    }.getOrDefault("")

    fun virtualDisplayOn(): Boolean = virtualDisplayRaw().isNotEmpty() && virtualDisplayRaw() != "null"

    /** 打开模拟副屏；成功后系统多出一个 display，可将应用启动到该屏。 */
    fun enableVirtualDisplay(spec: String = SPEC): Res {
        val set = exec("settings put global $OVERLAY_KEY $spec")
        if (!set.ok) return set
        return Res(true, "已请求副屏 $spec", "")
    }

    /** 系统当前显示设备摘要，只取 dumpsys 中的 mDisplayId 与 uniqueId。 */
    fun displayList(): Res = exec("dumpsys display | grep -E 'mDisplayId=|uniqueId=' | head -20")

    /** 副屏是否真的存在：settings 有值之外，还要求系统里存在 displayId >= 1。 */
    fun secondaryDisplayId(): Int {
        val raw = exec("dumpsys display | grep -m4 -o 'mDisplayId=[0-9]*'").out
        val ids = Regex("mDisplayId=(\\d+)").findAll(raw).map { it.groupValues[1].toInt() }.toList()
        return ids.filter { it > 0 }.minOrNull() ?: -1
    }

    /**
     * 把应用启动到副屏：先解析该包的入口 Activity，再用 `am start --display N -n` 显式指定，
     * 不依赖 am 自行推断组件。
     */
    fun launchOnSecondaryDisplay(pkg: String): Res {
        if (pkg.isEmpty()) return Res(false, "", "包名为空")
        val id = secondaryDisplayId()
        if (id < 0) return Res(false, "", "还没有副屏，先把开关打开")
        val comp = exec("cmd package resolve-activity --brief $pkg").out
            .lineSequence().lastOrNull { it.contains('/') } ?: return Res(false, "", "找不到 $pkg 的启动 Activity")
        val r = exec("am start --display $id -n $comp")
        return if (r.ok && !r.out.contains("Error")) Res(true, "已在副屏 $id 打开 $comp", r.out) else r
    }

    /** 当前前台应用包名，取自 dumpsys activity，不依赖无障碍。 */
    fun foregroundPackage(): String {
        val r = exec("dumpsys activity activities | grep -m2 'topResumedActivity'")
        return Regex("([a-zA-Z][a-zA-Z0-9_]+(?:\\.[a-zA-Z0-9_]+)+)/").find(r.out)
            ?.groupValues?.get(1) ?: ""
    }

    /** ADB 现状：调试开关是否打开、是否监听 tcp 端口、系统是否可调试。 */
    data class AdbState(val enabled: Boolean, val tcpPort: String, val detail: String)

    fun adbState(): AdbState {
        val enabled = exec("settings get global adb_enabled").out.trim() == "1"
        val port = exec("getprop service.adb.tcp.port").out.trim()
        val dev = exec("getprop ro.debuggable").out.trim()
        val detail = buildString {
            append(if (enabled) "调试已开" else "调试未开")
            if (port.isNotEmpty() && port != "-1") append(" · tcp $port")
            if (dev == "1") append(" · 调试版系统")
        }
        return AdbState(enabled, port, detail)
    }

    fun disableVirtualDisplay(): Res {
        val r = exec("settings put global $OVERLAY_KEY null")
        rootCheckedAt = 0L
        return if (r.ok) Res(true, "副屏已关闭", "") else r
    }

}
