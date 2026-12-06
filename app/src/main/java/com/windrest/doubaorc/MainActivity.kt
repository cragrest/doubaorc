package com.windrest.doubaorc

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.UUID
import kotlin.math.abs

/**
 * 外壳：装配三页、切页与返回手势、把服务状态整理成页面要的形状，并实现 [UiHost]
 * 中需要 Activity 的部分（剪贴板、系统设置跳转、Shizuku 与 root 授权）。
 * 页面长什么样由 OnboardView / HomeView / SettingsView 决定。
 */
class MainActivity : Activity(), UiHost {

    override lateinit var ui: Ui
        private set

    private lateinit var shell: Shell
    private lateinit var homeView: HomeView
    private lateinit var settingsView: SettingsView
    private lateinit var onboardView: OnboardView
    private lateinit var snackBar: TextView

    private val ticker = Handler(Looper.getMainLooper())
    private var page = PAGE_HOME
    private var snackToken = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)

        // 状态栏图标随主题切换，否则暗色下看不见
        window.statusBarColor = ui.p.surface
        if (!ui.dark && Build.VERSION.SDK_INT >= 23) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        if (Build.VERSION.SDK_INT >= 29) window.isStatusBarContrastEnforced = false

        ShellBridge.attach(this)
        Shizuku.addRequestPermissionResultListener(shizukuPermListener)

        onboardView = OnboardView(this)
        homeView = HomeView(this)
        settingsView = SettingsView(this)

        shell = Shell(this).apply {
            setBackgroundColor(ui.p.surface)
            addView(onboardView.root)
            addView(homeView.root)
            addView(settingsView.root)
        }
        val wrap = FrameLayout(this).apply { addView(shell) }
        snackBar = TextView(this).apply {
            textSize = Type.BODY_SM
            setTextColor(ui.p.onPrimary)
            background = ui.rr(0xF21A1D24.toInt(), Shape.PILL)
            setPadding(ui.dp(Space.L), ui.dp(Space.M), ui.dp(Space.L), ui.dp(Space.M))
            visibility = View.GONE
            gravity = Gravity.CENTER
        }
        wrap.addView(snackBar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = ui.dp(48)
        })
        setContentView(wrap)

        val first = !prefs().getBoolean("onboarded", false)
        showPage(if (first) PAGE_ONBOARD else PAGE_HOME, animate = false)
        requestNotifPermission()
        if (savedInstanceState == null) handleDeepLink(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    override fun onResume() {
        super.onResume()
        ticker.removeCallbacksAndMessages(null)
        tick()
    }

    override fun onPause() {
        super.onPause()
        ticker.removeCallbacksAndMessages(null)
    }

    /** 返回：设置页回主页，其余交给系统。 */
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (page == PAGE_SETTINGS) {
            // 二级页先退回列表，再返回主页
            if (!settingsView.back()) goHome()
            return
        }
        if (page == PAGE_ONBOARD) {
            finishOnboard(MODE_A11Y)
            return
        }
        super.onBackPressed()
    }

    private fun tick() {
        refresh()
        ticker.postDelayed({ tick() }, 900)
    }

    // ============================================================ 切页

    private fun showPage(target: Int, fromSwipe: Boolean = false, animate: Boolean = true) {
        val pages = listOf(
            onboardView.root to PAGE_ONBOARD,
            homeView.root to PAGE_HOME,
            settingsView.root to PAGE_SETTINGS
        )
        val reduce = !animate || reduceMotion()
        val forward = target > page
        val w = resources.displayMetrics.widthPixels.toFloat()
        val prevRoot = pages.firstOrNull { it.second == page }?.first
        val nextRoot = pages.first { it.second == target }.first

        for ((v, id) in pages) {
            if (id != target) {
                v.animate().cancel()
                v.visibility = View.GONE
                v.alpha = 1f
                v.translationX = 0f
                v.scaleX = 1f
                v.scaleY = 1f
            }
        }
        page = target
        nextRoot.visibility = View.VISIBLE
        nextRoot.bringToFront()

        if (reduce || fromSwipe) {
            nextRoot.alpha = 1f
            nextRoot.translationX = 0f
            nextRoot.scaleX = 1f
        } else {
            // 新旧两页同时位移，保留前后层级
            nextRoot.alpha = 0f
            nextRoot.translationX = if (forward) w * 0.18f else -w * 0.10f
            nextRoot.scaleX = 0.988f
            nextRoot.scaleY = 0.988f
            nextRoot.animate().alpha(1f).translationX(0f).scaleX(1f).scaleY(1f)
                .setDuration(Motion.duration(this, Motion.PAGE_IN)).setInterpolator(Motion.decel()).start()
            prevRoot?.takeIf { it !== nextRoot }?.animate()?.alpha(0.9f)?.setDuration(Motion.duration(this, Motion.PAGE_OUT))?.start()
        }
        refresh()
    }

    override fun openSettings() = showPage(PAGE_SETTINGS)

    override fun openScan() {
        try {
            startActivityForResult(Intent(this, ScanActivity::class.java), REQ_SCAN)
        } catch (t: Throwable) {
            note("打不开扫一扫：${t.message ?: t.javaClass.simpleName}")
        }
    }

    /**
     * 扫到的通道直接落库并重连。
     *
     * 扫码替代的是"把提示词粘给豆包"这一步：格式固定，扫进来就能用，不需要再复制一段话。
     */
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SCAN || resultCode != RESULT_OK) return
        val raw = data?.getStringExtra(ScanActivity.EXTRA_TEXT).orEmpty()
        if (raw.isEmpty()) return
        // 无线调试的二维码走配对流程，不当作通道写进配置
        if (raw.startsWith("WIFI:T:ADB", true)) {
            val pwd = AdbGuide.parseQr(raw)
            if (pwd == null) {
                note("这个二维码没带配对密码")
            } else {
                AdbGuide.pairAsync(this, pwd)
                note("正在配对，结果看通知")
            }
            return
        }
        applyChannelPaste(raw)
        if (Config.ntfyTopic(this).isNotEmpty()) {
            useChannel()
            showPage(PAGE_HOME)
        }
    }

    override fun goHome() = showPage(PAGE_HOME)

    private fun reduceMotion(): Boolean =
        Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    // ============================================================ 状态 → 视图

    private fun refresh() {
        val a11yOn = A11yService.instance != null
        val running = prefs().getBoolean("service_running", false)
        val connected = BridgeService.connected
        val busy = BridgeService.busy
        val shellOnly = !a11yOn && (ShellBridge.hasRoot() || ShellBridge.shizukuGranted())

        val (title, color) = when {
            shellOnly -> "Shell 模式（读屏受限）" to ui.p.ok
            !a11yOn -> "缺无障碍权限" to ui.p.error
            busy -> "AI 正在操作" to ui.p.warn
            connected -> "已就绪" to ui.p.ok
            running -> "正在连接…" to ui.p.warn
            else -> "未启动" to ui.p.muted
        }
        val subtitle = when {
            shellOnly -> "Shizuku/Root 已就绪：能点、能输入、能开应用；读屏与截图仍建议开无障碍"
            !a11yOn -> "去开启无障碍，AI 才能看到并点击界面"
            busy -> BridgeService.lastStatus
            connected -> "空闲，等任务 · ${BridgeService.activeHost.ifEmpty { "通道" }}"
            running -> "正在连通道，稍等"
            else -> "打开开关就能接任务"
        }
        val ago = (System.currentTimeMillis() - BridgeService.lastFinishedAt) / 1000
        val whenText = when {
            ago < 60 -> "${ago} 秒前"
            ago < 3600 -> "${ago / 60} 分钟前"
            else -> "${ago / 3600} 小时前"
        }
        val last = BridgeService.lastOk
        val lastLine = when {
            last == null -> ""
            last -> "成功 · ${BridgeService.lastSteps} 步 · $whenText"
            else -> "失败 · 已停下，等你处理"
        }
        val onlineMs = if (BridgeService.connectedSince > 0)
            System.currentTimeMillis() - BridgeService.connectedSince else 0L
        val facts = buildList {
            if (onlineMs > 0) add("已在线 ${Durations.human(onlineMs)}")
            if (BridgeService.tasksToday > 0) add("今日 ${BridgeService.tasksToday} 次")
            if (BridgeService.stepsToday > 0) add("${BridgeService.stepsToday} 步")
        }.joinToString(" · ")

        val state = HomeState(
                title = title,
                subtitle = subtitle,
                dotColor = color,
                mode = if (execMode() == MODE_ROOT) "Root · 平行空间（未启用）" else "免 Root · 无障碍",
                device = deviceId(),
                running = running,
                canToggle = a11yOn || shellOnly || !running,
                busy = busy,
                paused = BridgeService.paused,
                a11yOn = a11yOn,
                lastGoal = BridgeService.lastGoal.take(30),
                lastOk = last,
                lastLine = lastLine,
                facts = facts,
                hasChannel = channelText().isNotEmpty(),
                error = if (!connected && !busy) BridgeService.lastError.take(90) else ""
            )
        homeView.tickLog()
        // 三个界面各自兜住异常：任何一次系统查询（Shizuku 掉线、su 不存在、厂商 ROM 的
        // PackageManager 抛 SecurityException）都不能让后面的视图停在旧值上。
        // 以前一次抛错停在设置页中段，通道那一行就永远显示上一条通道，而复制走的是另一条路径。
        safeBind("home") { homeView.bind(state) }
        if (page == PAGE_SETTINGS) safeBind("settings") { settingsView.bind() }
        if (page == PAGE_ONBOARD) safeBind("onboard") { onboardView.bind() }
    }

    /**
     * 一次界面刷新炸掉时，用户看到的现象是"某个值不更新"，而堆栈哪儿都不留。
     *
     * 每个区域各自兜住，互不牵连；现场写进 cacheDir/ui-error.txt，能跟着诊断一起导出来。
     */
    private fun safeBind(area: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            runCatching {
                val f = java.io.File(cacheDir, "ui-error.txt")
                f.writeText("$area ${System.currentTimeMillis()}\n" + android.util.Log.getStackTraceString(t))
            }
        }
    }

    // ============================================================ 交互

    private val shizukuPermListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            note(if (grantResult == PackageManager.PERMISSION_GRANTED) "Shizuku 已授权" else "Shizuku 授权被拒绝")
            refresh()
        }

    override fun requestShizuku() {
        if (ShellBridge.shizukuGranted()) {
            note("Shizuku 权限已就绪")
            return
        }
        if (!ShellBridge.shizukuAvailable()) {
            note("没检测到运行中的 Shizuku，先安装并启动它")
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
            }
            return
        }
        runCatching { Shizuku.requestPermission(REQ_SHIZUKU) }
            .onFailure { note("发起授权失败：${it.message}") }
    }

    fun explainRoot() {
        note(
            if (ShellBridge.hasRoot()) "Root 可用，能直接执行系统命令"
            else "没检测到 su。刷过 Magisk/KernelSU 才有；没有也能用 Shizuku"
        )
    }

    /** 拉起一次 su 触发系统授权，结果如实回报。 */
    override fun requestRoot() {
        if (ShellBridge.hasRoot()) {
            note("Root 已就绪")
            return
        }
        Thread {
            val r = runCatching {
                val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
                val done = p.waitFor(8, java.util.concurrent.TimeUnit.SECONDS)
                val out = p.inputStream.bufferedReader().readText()
                if (!done) p.destroy()
                done && out.contains("uid=0")
            }.getOrDefault(false)
            runOnUiThread {
                note(if (r) "Root 已授权" else "没拿到 Root：没有 su，或你点了拒绝")
                ShellBridge.invalidateRootCache()
                refresh()
            }
        }.start()
    }

    override fun toggleDisplay(on: Boolean) {
        val r = if (on) ShellBridge.enableVirtualDisplay() else ShellBridge.disableVirtualDisplay()
        note(r.message())
        ticker.postDelayed({ refresh() }, 1500)
    }

    override fun toggleBridge() {
        val noA11y = A11yService.instance == null
        val shell = ShellBridge.hasRoot() || ShellBridge.shizukuGranted()
        if (noA11y && !shell) {
            note("还没开无障碍")
            openA11ySettings()
            return
        }
        if (noA11y && shell) {
            // 有 Shizuku 或 root 时能点能输入，只是读不了屏，此时不强制开无障碍
            note("走 shell 输入；读屏仍建议开无障碍")
        }
        if (prefs().getBoolean("service_running", false)) {
            stopAll()
            return
        }
        if (Config.ntfyTopic(this).isEmpty()) {
            note("先去设置里生成通道")
            showPage(PAGE_SETTINGS)
            return
        }
        startBridge()
        // 启动后把安装提示词放进剪贴板，切到豆包直接粘贴
        if (channelText().isNotEmpty()) {
            copyInstallPrompt()
            note("已启动，安装提示词已复制")
        }
        note("已启动，正在连通道")
        ticker.postDelayed({ refresh() }, 800)
    }

    /** 停止服务并中断当前任务。 */
    override fun stopAll() {
        // 先落本地状态再停服务：等 onDestroy 期间 bind() 仍会读到"开着"，开关会弹回
        prefs().edit().putBoolean("service_running", false).apply()
        BridgeService.markStopped()
        BridgeService.paused = false
        startService(Intent(this, BridgeService::class.java).setAction(BridgeService.ACTION_STOP))
        note("已停止")
        refresh()
        ticker.postDelayed({ refresh() }, 600)
    }

    override fun togglePause(): Boolean {
        BridgeService.paused = !BridgeService.paused
        note(if (BridgeService.paused) "已暂停，下一步之前停住" else "继续执行")
        refresh()
        return BridgeService.paused
    }

    override fun copyPlain(text: String) {
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("doubaorc", text))
        note("已复制")
    }

    override fun newPreset() {
        val input = android.widget.EditText(this).apply {
            hint = "一句话，是你对豆包说的"
            setPadding(ui.dp(Space.L), ui.dp(Space.M), ui.dp(Space.L), ui.dp(Space.M))
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("新场景")
            .setMessage("存一句话，下次点一下就复制，直接发给豆包。")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val t = input.text?.toString()?.trim().orEmpty()
                if (t.isEmpty()) {
                    note("没写内容，没保存")
                } else {
                    Presets.add(this, t)
                    if (page == PAGE_SETTINGS) settingsView.openPage(SettingsView.PRESETS)
                    note("已保存")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 全局动作：无障碍可发的四个，不经过通道。 */
    override fun quickKey(code: String) {
        val svc = A11yService.instance
        if (svc == null) {
            note("先开无障碍")
            return
        }
        val global = when (code) {
            "home" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            else -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
        }
        svc.performGlobalAction(global)
        note("已发送")
    }

    private fun startBridge() {
        val svc = Intent(this, BridgeService::class.java).setAction(BridgeService.ACTION_START)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc) else startService(svc)
    }

    override fun genChannel() {
        val topic = "rc" + UUID.randomUUID().toString().replace("-", "").take(14)
        val key = UUID.randomUUID().toString().replace("-", "")
        // 每次换一条就换一台实例，某台抽风时用户多点两下就能换到活的那台
        Config.saveNtfy(this, Config.nextChannelServer(this), topic, key)
        // 自己生成的通道就直接认下：key 是本机随机出来的，不存在"别人塞一条"的问题
        Config.bindCurrent(this)
        if (prefs().getBoolean("service_running", false)) BridgeService.reloadChannel(this)
        refresh()
        note("通道已生成，复制给豆包")
    }

    /**
     * 引导第 3 步：把提示词送进豆包。
     *
     * 走 [OnboardRun] 的脚本：开豆包、新建对话、切工作任务、点输入框、填词、发送，
     * 每一步都是真实手势加落点，不是一次性 SET_TEXT 糊过去。
     * 提示词先复制到剪贴板兜底，脚本半路停下用户还能自己粘。
     */
    override fun autoSendPrompt() {
        copyConnectPrompt()
        if (A11yService.instance == null) {
            note("没开无障碍，提示词已复制，手动粘贴即可")
            return
        }
        val ch = channelText()
        if (ch.isEmpty()) return
        val text = PromptText.connect(ch, deviceId())
        OnboardRun.run(
            this, text,
            step = { s -> runOnUiThread { note("正在：$s") } },
            done = { msg -> runOnUiThread { note(msg) } }
        )
    }

    /**
     * 把当前界面元素复制出来。
     *
     * 界面改版时脚本会点空，与其靠截图猜，不如让用户把这段贴回来，照着改措辞。
     */
    override fun probeUi() {
        if (A11yService.instance == null) {
            note("先开无障碍，才能读界面")
            return
        }
        note("正在读界面…")
        Thread {
            val dump = runCatching { A11yExecutor(this).probe() }.getOrDefault("")
            if (dump.isEmpty()) {
                runOnUiThread { note("没读到界面元素") }
                return@Thread
            }
            runCatching { java.io.File(cacheDir, "ui-probe.txt").writeText(dump) }
            runOnUiThread {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("doubaorc", dump))
                note("界面元素已复制（${dump.lines().size} 行），贴给豆包即可")
            }
        }.start()
    }

    override fun openAdbGuide() {
        AdbGuide.show(this)
        // 顺带把用户送到开发者选项：找不到无线调试页就停在开发者选项，不硬跳
        runCatching { startActivity(AdbGuide.wirelessIntent()) }
            .onFailure { runCatching { startActivity(AdbGuide.devOptionsIntent()) } }
        note("通知里填配对码；也可以扫无线调试的二维码")
    }

    override fun useChannel() {
        if (Config.ntfyTopic(this).isEmpty()) {
            note("还没有通道")
            return
        }
        // 服务可能已经在别的通道上跑着：只发 START 会被 start() 里的 running 挡掉，
        // 于是界面显示已就绪，实际还挂在旧通道上——用 RECONNECT 才会真的换过去
        BridgeService.reloadChannel(this)
        note(
            if (Config.trustBound(this) && !Config.isBoundChannel(this))
                "已连，但这条不是绑定通道，任务会被拒；去设置 → 安全重绑或关掉限制"
            else "正在用这个通道连"
        )
        // 先刷一次，卡片当场换掉；800ms 后再刷一次，等 activeHost 更新出"正在连哪台"
        refresh()
        ticker.postDelayed({ refresh() }, 800)
    }

    override fun applyChannelPaste(raw: String) {
        val parsed = parseChannel(raw)
        if (parsed == null) {
            note("没认出通道数据，需要 ntfy.sh/topic#key 或 JSON")
            return
        }
        Config.saveNtfy(this, parsed[0], parsed[1], parsed[2])
        refresh()
        note("已填入，点「用这个连接」")
    }

    /**
     * 接受 `host/topic#key`、`https://host:8080/topic#key` 与 `{"server","topic","key"}`。
     *
     * host 不限于 ntfy.sh：自建实例、内网穿透的公网域名都能填，
     * 只要能提供同一套 ntfy 接口（`POST /<topic>` 发、`GET /<topic>/json` 收）。
     */
    private fun parseChannel(raw: String): Array<String>? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        if (s.startsWith("{")) {
            return try {
                val o = JSONObject(s)
                val topic = o.optString("topic")
                if (topic.isEmpty()) null
                else arrayOf(o.optString("server", Config.DEFAULT_SERVER), topic, o.optString("key"))
            } catch (_: Throwable) {
                null
            }
        }
        val hash = s.indexOf('#')
        if (hash <= 0) return null
        val left = s.substring(0, hash).trim().removePrefix("`").removeSuffix("`")
        val key = s.substring(hash + 1).trim().removePrefix("`")
        if (key.isEmpty()) return null
        if (!left.contains("/")) return arrayOf(Config.DEFAULT_SERVER, left, key)

        // 没写协议就按 https 补，写了的保留（内网穿透常见 http）
        val url = if (left.startsWith("http://") || left.startsWith("https://")) left else "https://$left"
        val uri = try {
            java.net.URI(url)
        } catch (_: Throwable) {
            return null
        }
        val host = uri.host ?: return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val topic = uri.path.trim('/')
        if (topic.isEmpty()) return null
        return arrayOf("${uri.scheme}://$host$port", topic, key)
    }

    override fun channelText(): String {
        val topic = Config.ntfyTopic(this)
        if (topic.isEmpty()) return ""
        val host = Config.ntfyServer(this).removePrefix("https://").removePrefix("http://")
        return "$host/$topic#${Config.ntfyKey(this)}"
    }

    override fun setExecMode(mode: String) {
        prefs().edit().putString("exec_mode", mode).apply()
        refresh()
        if (mode == MODE_ROOT) note("Root 模式尚未启用，先用无障碍")
    }

    override fun execMode(): String = prefs().getString("exec_mode", MODE_A11Y) ?: MODE_A11Y

    override fun deviceId(): String {
        var id = prefs().getString("device_id", "") ?: ""
        if (id.isEmpty()) {
            id = "android-" + UUID.randomUUID().toString().replace("-", "").take(8)
            prefs().edit().putString("device_id", id).apply()
        }
        return id
    }

    /**
     * 通过外部链接更换通道。
     *
     * 链接可被任意应用或网页触发，而换通道等于换掉谁能操作这台手机，所以不静默应用：
     * 列出服务器与主题名，由用户确认。这是整个授权链上唯一的确认点。
     */
    private fun handleDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "doubaorc" && data.scheme != "agentbridge") return
        val topic = data.getQueryParameter("topic") ?: return
        val key = data.getQueryParameter("key") ?: ""
        val server = data.getQueryParameter("server") ?: Config.DEFAULT_SERVER
        val auto = data.getQueryParameter("auto") in listOf("1", "true")
        val host = server.removePrefix("https://").removePrefix("http://")

        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(ui.dp(Space.XL), ui.dp(Space.L), ui.dp(Space.XL), 0)
            addView(ui.paragraph("有链接想改这台手机的通道。接受之后，拿着这条通道的人就能操作这台手机。", ui.p.body))
            addView(ui.paragraph("$host/$topic", ui.p.ink, Type.BODY_SM).apply {
                setPadding(0, ui.dp(Space.M), 0, 0); typeface = Type.bold
            })
            addView(ui.caption("不是你发起的就选取消。").apply { setPadding(0, ui.dp(6), 0, 0) })
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("要接受这条通道吗")
            .setView(box)
            .setPositiveButton("接受") { _, _ ->
                Config.saveNtfy(this, server, topic, key)
                if (auto) startBridge()
                showPage(PAGE_HOME)
                refresh()
                note("通道已更新")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    override fun selfTest(out: TextView) {
        val svc = A11yService.instance
        if (svc == null) {
            out.text = "无障碍没开，读不到屏幕"
            out.setTextColor(ui.p.error)
            return
        }
        try {
            val win = svc.rootInActiveWindow
            if (win == null) {
                out.text = "读不到当前窗口，回桌面再试一次"
                out.setTextColor(ui.p.error)
                return
            }
            var count = 0
            fun walk(n: AccessibilityNodeInfo?) {
                if (n == null || count > 400) return
                count++
                for (i in 0 until n.childCount) walk(n.getChild(i))
            }
            walk(win)
            val pkg = win.packageName?.toString() ?: "未知"
            out.text = "成功：读到 $count 个控件 · 当前 $pkg"
            out.setTextColor(ui.p.ok)
        } catch (t: Throwable) {
            out.text = "失败：" + (t.message ?: t.javaClass.simpleName)
            out.setTextColor(ui.p.error)
        }
    }

    override fun finishOnboard(mode: String) {
        prefs().edit()
            .putBoolean("onboarded", true)
            .putString("exec_mode", mode)
            .apply()
        if (mode == MODE_ROOT) note("Root 模式还在打磨，先用无障碍跑起来")
        if (Config.ntfyTopic(this).isNotEmpty() && A11yService.instance != null) startBridge()
        showPage(PAGE_HOME)
    }

    override fun setCursor(on: Boolean) {
        A11yService.instance?.applyCursorSetting(on) ?: Config.setCursorEnabled(this, on)
        note(if (on) "AI 光标已打开" else "AI 光标已关闭")
    }

    override fun setFloatProgress(on: Boolean) {
        if (A11yService.instance == null) {
            Config.setFloatProgress(this, on)
            note(if (on) "已开启，等无障碍开好后显示" else "已关闭悬浮窗")
        } else {
            A11yService.instance?.applyProgressSetting(on)
            note(if (on) "悬浮窗已打开" else "悬浮窗已关闭")
        }
        refresh()
    }

    // ============================================================ 跳转与复制

    override fun openA11ySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Throwable) {
            note("请到系统设置里手动开启无障碍")
        }
    }

    override fun openBatterySettings() {
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Throwable) {
            openAppDetail()
        }
    }

    override fun openAppDetail() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (_: Throwable) {
            note("打不开应用详情页")
        }
    }

    override fun batteryLabel(): String = try {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) "未限制" else "未设置"
    } catch (_: Throwable) {
        "未知"
    }

    override fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (_: Throwable) {
        "?"
    }

    override fun copyDeviceId() {
        copy(deviceId())
        note("设备 ID 已复制")
    }

    override fun copyChannel() {
        val t = channelText()
        if (t.isEmpty()) note("还没有通道") else {
            copy(t)
            note("通道数据已复制，粘给 AI 就能配对")
        }
    }

    /** 生成通道并复制连接提示词，一次完成。 */
    override fun setupAndCopyPrompt() {
        if (channelText().isEmpty()) genChannel()
        copyConnectPrompt()
    }

    override fun copyInstallPrompt() {
        copy(PromptText.install())
        note("已复制，粘给豆包就会自己装")
    }

    override fun copyConnectPrompt() {
        val c = channelText()
        if (c.isEmpty()) {
            note("还没有通道，先点上面的「生成新通道」")
            return
        }
        copy(PromptText.connect(c, deviceId()))
        note("已复制，含当前通道与设备 ID")
    }

    private fun copy(text: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("doubaorc", text))
    }

    private fun requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
                }
            } catch (_: Throwable) {
            }
        }
    }

    // ============================================================ 反馈

    /**
     * 轻提示用自绘胶囊，2 秒淡出。
     *
     * 不用 Toast：它固定贴在底部，正好压住主开关，而且不随主题变化，暗色下是一块白板。
     */
    override fun note(text: String) {
        snackToken++
        val token = snackToken
        snackBar.text = text
        snackBar.visibility = View.VISIBLE
        snackBar.alpha = 0f
        snackBar.translationY = ui.dp(20).toFloat()
        snackBar.animate().alpha(1f).translationY(0f)
            .setDuration(Motion.duration(this, Motion.STATE)).start()
        ticker.postDelayed({
            if (token != snackToken) return@postDelayed
            snackBar.animate().alpha(0f).translationY(ui.dp(12).toFloat())
                .setDuration(160)
                .withEndAction { if (token == snackToken) snackBar.visibility = View.GONE }
                .start()
        }, 2100)
    }

    /** 页面与 Activity 共用同一份偏好。 */
    override fun prefs() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun openRepo() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/cragrest/doubaorc")))
        } catch (_: Throwable) {
            note("这台机器上没有能打开链接的应用")
        }
    }

    // ============================================================ 容器与手势

    /**
     * 根容器，兼管从左缘右滑返回。
     *
     * 手势放在 dispatchTouchEvent：设置页是 ScrollView，会在手指落下时接走事件，
     * 子 View 的监听器收不到后续 MOVE。只有容器能在落点位于边缘时接管这一串事件，
     * 其他位置照常放行。
     */
    private inner class Shell(ctx: Context) : FrameLayout(ctx) {

        private var tracking = false
        private var dragging = false
        private var downX = 0f
        private var downY = 0f
        private var lastX = 0f
        private var lastAt = 0L
        private var velocity = 0f

        private val edge: Float get() = ui.dp(26).toFloat()
        private val slop: Float get() = ui.dp(10).toFloat()
        private val widthPx: Float get() = resources.displayMetrics.widthPixels.toFloat()

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (page != PAGE_SETTINGS) return super.dispatchTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x; downY = ev.y; lastX = ev.x
                    lastAt = System.currentTimeMillis()
                    velocity = 0f
                    dragging = false
                    tracking = ev.x <= edge
                }
                MotionEvent.ACTION_MOVE -> if (tracking) {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (!dragging && dx > slop && abs(dx) > abs(dy) * 1.4f) {
                        dragging = true
                        homeView.root.visibility = View.VISIBLE
                        homeView.root.animate().cancel()
                        homeView.root.translationX = 0f
                    }
                    if (dragging) {
                        val now = System.currentTimeMillis()
                        if (now > lastAt) {
                            velocity = 0.7f * velocity + 0.3f * ((ev.x - lastX) / (now - lastAt) * 1000f)
                        }
                        lastX = ev.x; lastAt = now
                        val offset = dragOffset(dx.coerceAtLeast(0f))
                        settingsView.root.translationX = offset
                        val pr = offset / widthPx
                        homeView.root.translationX = -widthPx * 0.16f * pr
                        homeView.root.scaleX = 0.94f + 0.06f * pr
                        homeView.root.scaleY = homeView.root.scaleX
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        tracking = false
                        dragging = false
                        val offset = settingsView.root.translationX
                        if (offset > widthPx * 0.30f || velocity > ui.dp(520).toFloat()) completeBack() else springBack()
                        return true
                    }
                    tracking = false
                }
            }
            return super.dispatchTouchEvent(ev)
        }

        /** 前 42% 跟手，之后越拖越沉：告诉用户"已经够远了，松手就回去"。 */
        private fun dragOffset(raw: Float): Float {
            val limit = widthPx * 0.42f
            return if (raw <= limit) raw else limit + (raw - limit) * 0.42f
        }

        private fun completeBack() {
            if (reduceMotion()) {
                resetDrag()
                showPage(PAGE_HOME, fromSwipe = true, animate = false)
                return
            }
            settingsView.root.animate().translationX(widthPx).alpha(0.92f)
                .setDuration(Motion.duration(this@MainActivity, Motion.PAGE_OUT)).setInterpolator(Motion.decel())
                .withEndAction {
                    resetDrag()
                    showPage(PAGE_HOME, fromSwipe = true)
                }.start()
        }

        private fun springBack() {
            settingsView.root.animate().translationX(0f)
                .setDuration(Motion.duration(this@MainActivity, Motion.PAGE_IN)).setInterpolator(OvershootInterpolator(0.9f)).start()
            homeView.root.animate().translationX(0f).scaleX(1f).scaleY(1f)
                .setDuration(220).withEndAction { homeView.root.visibility = View.GONE }.start()
        }

        private fun resetDrag() {
            settingsView.root.translationX = 0f
            settingsView.root.alpha = 1f
            homeView.root.translationX = 0f
            homeView.root.scaleX = 1f
            homeView.root.scaleY = 1f
            homeView.root.visibility = View.GONE
        }
    }

    companion object {
        const val PREFS = "bridge"
        const val MODE_A11Y = "a11y"
        const val MODE_ROOT = "root"
        const val PAGE_ONBOARD = 0
        const val PAGE_HOME = 1
        const val PAGE_SETTINGS = 2
        const val REQ_SHIZUKU = 1001
        private const val REQ_SCAN = 73
    }
}
