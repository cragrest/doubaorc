package com.windrest.doubaorc

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 前台服务：接收任务、逐步执行、回执。
 *
 * 传输有两条路：ws 直连自建中转服务，ntfy 走公共通道（双方都只做出站连接）。
 * 用前台服务是因为 Android 8 起后台 Service 会被限流，而常驻正是这个应用的前提；
 * 常驻通知同时说明它当前在做什么。
 */
class BridgeService : Service() {

    companion object {
        // 实际在连的主机，可能与配置里的不同：自动换线之后两者本来就会分开
        @Volatile
        var activeHost: String = ""

        const val ACTION_START = "com.windrest.doubaorc.START"
        const val ACTION_STOP = "com.windrest.doubaorc.STOP"

        const val ACTION_RECONNECT = "com.windrest.doubaorc.RECONNECT"

        /** 换通道后调用；服务没在跑就只是启动。 */
        fun reloadChannel(ctx: android.content.Context) {
            val i = Intent(ctx, BridgeService::class.java).setAction(ACTION_RECONNECT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }
        private const val CHANNEL_ID = "bridge_status"
        private const val NOTIF_ID = 1001
        private val BACKOFF = longArrayOf(1, 2, 4, 8, 15, 30)

        /** ntfy 单条正文上限 4096 字节，超出会被转成附件。 */
        private const val MAX_BODY = 3800

        /**
         * 银行、支付、密码管理器。默认拒绝触碰，任务显式带 allow_sensitive=true 才放行。
         */
        private val SENSITIVE_PKGS = setOf(
            "com.eg.android.AlipayGphone", "com.unionpay", "com.icbc", "com.ccb",
            "com.abchina", "com.cmbchina", "com.bankcomm.Bankcomm",
            "com.spdb.mobilebank.per", "com.chinamworld.main",
            "com.google.android.apps.walletnfcrel", "com.android.vending",
            "com.onePassword.android", "com.lastpass.lpandroid",
            "com.x8bit.bitwarden", "com.agilebits.onepassword"
        )

        /** 会产生副作用的动作；读界面和切应用不计入。 */
        private val TOUCH_ACTIONS = setOf(
            "tap", "swipe", "key", "input_text", "tap_text", "tap_id"
        )

        // 实时状态放在 companion，供界面读取；通知文本只给系统看
        @Volatile var connected: Boolean = false
            private set
        @Volatile var lastStatus: String = "未启动"

        // 任务态：当前动作、步数、上次结果
        @Volatile var busy: Boolean = false

        /** 已暂停：在下一步开始前停住，不打断正在执行的动作。 */
        @Volatile var paused: Boolean = false
        @Volatile var lastGoal: String = ""
        @Volatile var lastOk: Boolean? = null
        @Volatile var lastSteps: Int = 0
        @Volatile var lastFinishedAt: Long = 0L
            private set
        @Volatile var lastTaskSummary: String = ""
            private set

        // 诊断用：区分"连不上"和"连上了没收到"，记录重连次数、最后错误、连接时刻
        @Volatile var reconnects: Int = 0
            private set
        @Volatile var lastError: String = ""
            private set
        @Volatile var connectedSince: Long = 0L
            private set

        /** 停服务时先置为离线，避免界面短暂显示"开着"。 */
        fun markStopped() {
            connected = false
            connectedSince = 0L
            lastStatus = "已停止"
        }
        @Volatile var lastTaskAt: Long = 0L

        /** 每分钟任务上限，通道泄露时限制被刷的频率。 */
        private const val MAX_TASKS_PER_MIN = 12
        private val recentTasks = java.util.ArrayDeque<Long>()

        /** 今日完成任务数与累计步数。 */
        @Volatile var tasksToday: Int = 0
            private set
        @Volatile var stepsToday: Int = 0
            private set

        // 最近执行日志，供主页"最近一次"展开后显示
        private val logLines = java.util.Collections.synchronizedList(ArrayList<String>())

        fun logSnapshot(): List<String> = synchronized(logLines) { ArrayList(logLines) }
    }

    private fun appendLog(line: String) {
        val stamp = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis())
        val text = "$stamp  $line"
        logLines.add(text)
        while (logLines.size > 80) logLines.removeAt(0)
        getSharedPreferences("bridge", MODE_PRIVATE).edit()
            .putString("bridge_log", JSONArray(logLines.toList()).toString())
            .apply()
    }

    private val work = Executors.newSingleThreadExecutor()

    /** ws 客户端不设读超时，靠心跳判断存活。 */
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    /** ntfy 客户端必须设读超时，否则服务端静默断开时线程一直挂着。 */
    private val httpStream = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    /** 发送用短连接客户端，与长连接分开。 */
    private val httpPub = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private lateinit var exec: A11yExecutor
    private var ws: WebSocket? = null
    private var thread: Thread? = null

    /**
     * 连接代际。换通道时 +1，老线程看到自己的代际过期就退出。
     *
     * 只靠 running 布尔不够：换通道是"停了立刻再起"，老循环会以为自己还该活着，
     * 结果同一时间挂着两条流，一条在新通道、一条还在旧通道上。
     */
    @Volatile
    private var epoch = 0

    // 多台并行时每台都有一条流，换通道时要全取消，否则旧机器上的流还挂着继续读
    private val streamCalls = java.util.Collections.synchronizedSet(mutableSetOf<okhttp3.Call>())

    /**
     * 当前正在连的端点，记 URL 而不是下标。
     *
     * 端点表会随 markDead 重排，下标指向的机器会跟着变：原来 0 是 ntfy.sh，
     * 把它挪到最后之后 0 变成 envs.net，再 +1 就跳回刚失败的那台。按 URL 记就不存在这个漂移。
     */
    @Volatile
    private var activeServer = ""

    /** 任务是从哪台收到的：回执必须发回同一台，否则对方在自己的流上永远等不到。 */
    @Volatile
    private var taskServer = ""

    private fun currentServer(): String {
        val now = activeServer
        if (now.isNotEmpty()) return now
        val first = Config.endpoints(this).firstOrNull().orEmpty()
        activeServer = first
        return first
    }

    private fun replyServer(): String = taskServer.ifEmpty { currentServer() }

    @Volatile private var running = false
    @Volatile private var cancelFlag = false
    @Volatile private var statusText = "未启动"

    override fun onCreate() {
        super.onCreate()
        ShellBridge.attach(this)
        loadTodayStats()
        exec = A11yExecutor(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                running = false
                ws?.close(1000, "user stop")
                ws = null
                getSharedPreferences("bridge", MODE_PRIVATE).edit()
                    .putBoolean("service_running", false).apply()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RECONNECT -> {
                reloadChannelNow()
                return START_STICKY
            }
            else -> start()
        }
        return START_STICKY
    }

    private fun start() {
        startForegroundCompat()
        if (running) return
        running = true
        getSharedPreferences("bridge", MODE_PRIVATE).edit()
            .putBoolean("service_running", true).apply()
        val my = epoch
        thread = Thread({ loop(my) }, "bridge-io").also { it.start() }
    }

    /**
     * 换通道后重连。
     *
     * 先让老线程看到代际过期并 cancel 掉正在读的流，再起新线程；
     * 不 join 太久——旧线程可能卡在 socket 读上，cancel 之后它会自己退。
     */
    private fun reloadChannelNow() {
        epoch += 1
        synchronized(streamCalls) {
            streamCalls.forEach { runCatching { it.cancel() } }
            streamCalls.clear()
        }
        activeServer = ""
        taskServer = ""
        val old = thread
        running = false
        runCatching { old?.join(1200) }
        start()
        updateStatus("通道已切换，重连中…")
    }

    // ------------------------------------------------------------ 连接循环

    private fun loop(my: Int) {
        if (Config.mode(this) == Config.MODE_NTFY) loopNtfyAll(my) else loopWs(my)
        if (epoch == my) updateStatus("已停止")
    }

    private fun loopWs(my: Int) {
        var attempt = 0
        while (running && epoch == my) {
            val rawUrl = Config.url(this)
            val token = Config.token(this)
            if (rawUrl.isEmpty()) {
                updateStatus("未配置服务器地址")
                Thread.sleep(5000)
                continue
            }

            val url = Config.normalizeWsUrl(rawUrl) +
                    "?device_id=" + URLEncoder.encode(deviceId(), "UTF-8") +
                    "&token=" + URLEncoder.encode(token, "UTF-8")

            val opened = CountDownLatch(1)
            var sawOpen = false

            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    sawOpen = true
                    attempt = 0
                    connected = true
                    updateStatus("已连接")
                    webSocket.send(helloJson(deviceId()))
                    opened.countDown()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleWsMessage(webSocket, text)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    updateStatus("连接失败: ${t.message}")
                    if (ws === webSocket) ws = null
                    opened.countDown()
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    updateStatus("正在断开: $reason")
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    updateStatus("已断开")
                    if (ws === webSocket) ws = null
                    opened.countDown()
                }
            }

            updateStatus("连接中…")
            val socket = http.newWebSocket(Request.Builder().url(url).build(), listener)
            ws = socket

            opened.await(20, TimeUnit.SECONDS)
            if (!sawOpen) socket.close(1000, null)

            // onClosed/onFailure 会置空 ws；轮询而非阻塞等待，以便同时响应停止指令
            while (running && ws === socket) {
                Thread.sleep(500)
            }

            if (!running) break
            attempt += 1
            val delay = BACKOFF[minOf(attempt - 1, BACKOFF.size - 1)]
            updateStatus("${delay}s 后重连")
            Thread.sleep(delay * 1000)
        }
    }

    /**
     * 同时订阅所有端点。
     *
     * 限流是按 IP 算的，而"我这边的 IP"和"豆包那台机器的 IP"不是同一个——
     * 一边被限流不代表另一边也满。既然两端都只做出站，多连几台的成本只是几个线程，
     * 换来的是任何一台还活着就能收到指令。哪台先送到就在哪台回执，不合并去重靠 task_id。
     */
    private fun loopNtfyAll(my: Int) {
        val servers = Config.endpoints(this)
        servers.forEach { s ->
            Thread({ watchNtfy(my, s) }, "ntfy-" + s.substringAfter("://").take(20)).start()
        }
        // 主管线只负责看代际：换通道时 epoch 一变，所有 worker 自己退
        while (running && epoch == my) Thread.sleep(400)
    }

    /** 单台订阅循环。每台各自重连、各自记 since，互不影响。 */
    private fun watchNtfy(my: Int, fixedServer: String) {
        var attempt = 0
        var since = ""
        // 连上过再断，多半是换网或省电掐流，原地重连即可，不必换服务器也不必报错。
        // 但这条只对"流还开着时出的错"成立：流被干净收尾之后必须复位，
        // 否则下一轮连不上也当成抖动，会永远赖在一台已经挂掉的机器上。
        var streamed = false

        while (running && epoch == my) {
            val server = fixedServer.trimEnd('/')
            val topic = Config.ntfyTopic(this)
            val key = Config.ntfyKey(this)
            if (topic.isEmpty()) {
                updateStatus("未配置公共通道")
                Thread.sleep(5000)
                continue
            }

            val url = buildString {
                append(server).append('/').append(URLEncoder.encode(topic, "UTF-8"))
                append("/json?poll=0")
                if (since.isEmpty()) append("&since=10m") else append("&since=").append(since)
            }

            updateStatus("连接中…")
            try {
                val call = httpStream.newCall(Request.Builder().url(url).build())
                streamCalls.add(call)
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        // 429/5xx 大多是额度或实例过载：记下来，下一轮自动绕开
                        if (resp.code == 429 || resp.code >= 500) Config.markDead(this, server)
                        updateStatus("通道返回 ${resp.code}")
                        throw IOException("http ${resp.code}")
                    }
                    attempt = 0
                    streamed = true
                    activeHost = server.removePrefix("https://").removePrefix("http://")
                    updateStatus("已连接")
                    val src = resp.body?.source() ?: throw IOException("没有响应体")

                    while (running && epoch == my) {
                        val line = src.readUtf8Line() ?: break
                        if (line.isBlank()) continue

                        val ev = try {
                            JSONObject(line)
                        } catch (t: Throwable) {
                            continue
                        }

                        val id = ev.optString("id")
                        if (id.isNotEmpty()) since = id

                        // open、keepalive、poll_limit 等事件忽略
                        if (ev.optString("event") != "message") continue

                        val raw = ev.optString("message")
                        if (raw.isEmpty()) continue

                        val opened = NtfyCodec.open(raw, key) ?: continue

                        // 收到第一条能解开的消息才认这条通道：能验签就说明对方手里有同一把 key，
                        // 比"连上了"强得多——连接成功只证明网络通，不证明找对了人。
                        bindOnFirstMessage()

                        when (opened.first) {
                            "task" -> {
                                // 安全闸：只认绑定时那条通道，除非用户自己关掉限制
                                taskServer = server
                                if (Config.trustBound(this) && !Config.isBoundChannel(this)) {
                                    appendLog("拒收：通道未绑定")
                                    work.execute {
                                        publish(
                                            server, Config.replyTopic(this),
                                            NtfyCodec.envelope(
                                                "result", opened.second, 0,
                                                JSONObject().put("ok", false)
                                                    .put("error", "这台手机只接受绑定过的通道，去设置里换回它，或关掉这条限制"),
                                                key
                                            )
                                        )
                                    }
                                    continue
                                }
                                val now = System.currentTimeMillis()
                                synchronized(recentTasks) {
                                    recentTasks.addLast(now)
                                    while (recentTasks.isNotEmpty() && now - recentTasks.first() > 60_000)
                                        recentTasks.removeFirst()
                                    if (recentTasks.size > MAX_TASKS_PER_MIN) {
                                        appendLog("限速：一分钟内任务过多，已拒收")
                                        work.execute {
                                            publish(
                                                server, Config.replyTopic(this),
                                                NtfyCodec.envelope(
                                                    "result", "", 0,
                                                    JSONObject().put("ok", false)
                                                        .put("error", "任务过于频繁，请稍后再试"),
                                                    key
                                                )
                                            )
                                        }
                                        // 丢弃本条，不入队
                                    } else {
                                        work.execute { runTaskNtfy(opened.third) }
                                    }
                                }
                            }
                            "cancel" -> cancelFlag = true
                            "pause" -> {
                                paused = true
                                updateStatus("已暂停")
                                A11yService.instance?.progress?.update("已暂停")
                            }
                            "resume" -> {
                                paused = false
                                updateStatus("执行中")
                            }
                            "ping" -> publish(
                                server, Config.replyTopic(this),
                                NtfyCodec.envelope("pong", "", 0, JSONObject(), key)
                            )
                        }
                    }
                }
                // 服务端收尾（EOF）不是异常，但也说明这一轮连接结束了
                streamed = false
            } catch (t: Throwable) {
                if (streamed && t is IOException) {
                    // 已经跑通过，断线只当网络抖动：不记错误、不换线，1 秒后原地重连
                    streamed = false
                    if (running) updateStatus("重连中…")
                    Thread.sleep(1000)
                    continue
                }
                // 从头就连不上也算这台不行，暂时排到队尾
                Config.markDead(this, server)
                lastError = "${t.javaClass.simpleName}: ${t.message ?: ""}".take(120)
                if (running) updateStatus("通道断开: ${t.message ?: t.javaClass.simpleName}")
                // 多台并行时不必再"换线"：这一台自己退避重试，别的台照常收
                since = ""
            }

            if (!running) break
            attempt += 1
            reconnects = attempt - 1
            val delay = BACKOFF[minOf(attempt - 1, BACKOFF.size - 1)]
            updateStatus("${delay}s 后重连")
            Thread.sleep(delay * 1000)
        }
    }

    // ------------------------------------------------------------ WS 消息

    private fun helloJson(deviceId: String): String {
        val info = exec.supportedActions()
        return JSONObject()
            .put("type", "hello")
            .put("device_id", deviceId)
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("driver", "accessibility")
            .put("capabilities", JSONArray(info))
            .toString()
    }

    private fun handleWsMessage(socket: WebSocket, text: String) {
        val msg = try {
            JSONObject(text)
        } catch (t: Throwable) {
            return
        }
        val send: (JSONObject) -> Unit = { socket.send(it.toString()) }
        when (msg.optString("type")) {
            "ping" -> socket.send(
                JSONObject().put("type", "pong")
                    .put("ts", System.currentTimeMillis()).toString()
            )
            "run_task" -> work.execute { runTask(msg, send) }
            "cancel" -> cancelFlag = true
            "ack" -> {}
        }
    }

    private fun beginTask(goal: String, steps: Int) {
        busy = true
        paused = false
        stepLog.clear()
        lastGoal = goal
        lastSteps = steps
        A11yService.instance?.progress?.update(goal.take(14).ifEmpty { "开始执行" })
    }

    /** 悬浮窗只显示可读描述，不显示动作名。 */
    private fun stepLabel(action: String, args: JSONObject): String = when (action) {
        "tap", "tap_text", "tap_id" -> "点击" + (args.optString("text").ifEmpty {
            args.optString("resource_id").takeLast(12)
        }.let { if (it.isEmpty()) "" else "「${it.take(10)}」" })
        "input_text" -> "输入「${args.optString("text").take(8)}」"
        "swipe" -> "滑动"
        "ui_dump" -> "读界面"
        "open_app" -> "打开 " + args.optString("package").substringAfterLast('.')
        "wait_until" -> "等界面到位"
        "screenshot" -> "截图"
        "key" -> "按键"
        else -> action
    }

    private fun endTask(ok: Boolean) {
        busy = false
        lastOk = ok
        lastFinishedAt = System.currentTimeMillis()
        lastTaskAt = lastFinishedAt
        tasksToday += 1
        val p = getSharedPreferences("bridge", MODE_PRIVATE)
        val day = p.getString("stat_day", "") ?: ""
        val today = android.text.format.DateFormat.format("yyyyMMdd", System.currentTimeMillis()).toString()
        val base = if (day == today) p.getInt("stat_tasks", 0) else 0
        val baseSteps = if (day == today) p.getInt("stat_steps", 0) else 0
        p.edit().putString("stat_day", today).putInt("stat_tasks", base + 1)
            .putInt("stat_steps", baseSteps + lastSteps).apply()
        tasksToday = base + 1
        stepsToday = baseSteps + lastSteps
        // 仅本机留一条记录，供任务记录页回看
        if (lastGoal.isNotEmpty()) TaskHistory.add(this, lastGoal, ok, lastSteps, stepLog.toList())
        A11yService.instance?.progress?.hide()
    }

    private fun loadTodayStats() {
        val p = getSharedPreferences("bridge", MODE_PRIVATE)
        val today = android.text.format.DateFormat.format("yyyyMMdd", System.currentTimeMillis()).toString()
        tasksToday = if (p.getString("stat_day", "") == today) p.getInt("stat_tasks", 0) else 0
        stepsToday = if (p.getString("stat_day", "") == today) p.getInt("stat_steps", 0) else 0
    }

    private fun runTask(msg: JSONObject, send: (JSONObject) -> Unit) {
        val taskId = msg.optString("task_id")
        val steps = msg.optJSONArray("steps") ?: JSONArray()
        val startIndex = msg.optInt("cursor", 0)
        cancelFlag = false

        updateStatus("执行中：${msg.optString("goal").take(24)}")
        beginTask(msg.optString("goal").ifEmpty { "未命名任务" }, steps.length())

        val outcome = runSteps(steps, startIndex, msg.optBoolean("allow_sensitive", false), send)
        endTask(outcome.failedStep == null && !outcome.cancelled)

        val done = JSONObject()
            .put("type", "task_done")
            .put("task_id", taskId)
            .put("ok", outcome.failedStep == null && !outcome.cancelled)
            .put("failed_step", outcome.failedStep)
        outcome.failedStep?.let { done.put("failed_step", it) }
        if (outcome.cancelled) done.put("cancelled", true)
        send(done)

        updateStatus(
            when {
                outcome.cancelled -> "空闲（上次任务已取消）"
                outcome.failedStep == null -> "空闲（上次任务完成）"
                else -> "空闲（上次任务失败于 ${outcome.failedStep}）"
            }
        )
    }

    // ------------------------------------------------------------ ntfy 任务

    private fun runTaskNtfy(payload: JSONObject) {
        val taskId = payload.optString("task_id")
        val steps = payload.optJSONArray("steps") ?: JSONArray()
        val startIndex = payload.optInt("cursor", 0)

        if (taskId.isEmpty()) return

        // 任务带 device_id 时只接受本机，缩小通道泄露后的影响
        val target = payload.optString("device_id", "")
        if (target.isNotEmpty() && target != deviceId()) {
            sendAck(taskId, accepted = false, reason = "设备不匹配：任务发给 $target，本机是 ${deviceId()}")
            markDone(taskId)
            return
        }

        // 无障碍被系统或厂商策略关掉时任务必然失败，先直接拒收
        if (A11yService.instance == null) {
            sendAck(taskId, accepted = false, reason = "无障碍服务未开启，请在系统设置里重新授权豆包远控")
            markDone(taskId)
            return
        }
        // 首次连接会重放十分钟内的历史消息，已执行的 id 不能再跑
        if (taskId in loadDoneIds()) {
            updateStatus("跳过已执行任务 ${taskId.take(8)}")
            return
        }

        lastTaskAt = System.currentTimeMillis()

        // 超过 ttl 的任务直接丢弃，旧消息重放不会真的操作界面
        val ttl = payload.optLong("ttl", 600L)
        val created = payload.optLong("created_ms", 0L)
        if (created > 0 && System.currentTimeMillis() - created > ttl * 1000) {
            sendAck(taskId, accepted = false,
                reason = "任务已过期（发出 ${(System.currentTimeMillis() - created) / 1000} 秒，ttl=${ttl}s）")
            markDone(taskId)
            return
        }

        // 先回 ack：没有它，发送端分不清没送到、没执行还是结果丢了
        sendAck(taskId, accepted = true, steps = steps.length())

        cancelFlag = false
        appendLog("任务开始：${payload.optString("goal").ifEmpty { "未命名任务" }.take(30)}")
        updateStatus("执行中：${payload.optString("goal").take(24)}")
        beginTask(payload.optString("goal").ifEmpty { "未命名任务" }, steps.length())

        val batcher = ResultBatcher(this, taskId)
        val outcome = runSteps(steps, startIndex,
            payload.optBoolean("allow_sensitive", false)) { batcher.add(it) }

        batcher.flush()
        appendLog(if (outcome.cancelled) "任务已停止" else if (outcome.failedStep == null) "任务完成" else "停在 ${outcome.failedStep}")
        batcher.done(outcome.failedStep == null && !outcome.cancelled, outcome.failedStep, outcome.cancelled)
        markDone(taskId)
        endTask(outcome.failedStep == null && !outcome.cancelled)

        updateStatus(
            when {
                outcome.cancelled -> "空闲（上次任务已取消）"
                outcome.failedStep == null -> "空闲（上次任务完成）"
                else -> "空闲（上次任务失败于 ${outcome.failedStep}）"
            }
        )
    }

    /** 本次任务的步骤明细，结束时写入本机记录，供回放。 */
    private val stepLog = java.util.Collections.synchronizedList(ArrayList<String>())

    private class RunOutcome(val failedStep: String?, val cancelled: Boolean)

    /** 成功时附一句界面观察。 */
    private fun stepBrief(r: StepResult): String {
        val d = r.detail
        return when {
            d.has("matched") -> if (d.optBoolean("matched")) "匹配到目标" else "没匹配到"
            d.has("nodes") -> "${d.optInt("count")} 个控件"
            d.has("waited_ms") -> "等待 ${d.optInt("waited_ms")}ms"
            d.has("package") -> d.optString("package")
            d.has("x") -> "(${d.optInt("x")},${d.optInt("y")})"
            else -> ""
        }
    }

    /**
     * 执行主循环，与传输层无关。
     *
     * 每步结果通过 emit 交给调用方：ws 直接发送，ntfy 攒批发布。
     */
    private fun runSteps(
        steps: JSONArray,
        startIndex: Int,
        allowSensitive: Boolean,
        emit: (JSONObject) -> Unit
    ): RunOutcome {
        var failedStep: String? = null

        for (i in startIndex until steps.length()) {
            // 暂停只在新一步开始前生效，不打断进行中的动作
            while (paused && !cancelFlag) {
                try {
                    Thread.sleep(150)
                } catch (ie: InterruptedException) {
                    return RunOutcome(null, true)
                }
            }
            if (cancelFlag) return RunOutcome(null, true)

            val step = steps.optJSONObject(i) ?: continue
            val stepId = step.optString("step_id", "s$i")
            val action = step.optString("action")
            val args = step.optJSONObject("args") ?: JSONObject()
            val timeout = step.optLong("timeout_ms", 20_000)

            // 进度显示到"第几步、正在做什么"
            updateStatus("执行中 ${i + 1}/${steps.length()} · $action")
            A11yService.instance?.progress?.update("${i + 1}/${steps.length()} · ${stepLabel(action, args)}")

            // 敏感应用守门只作用于有副作用的动作
            if (!allowSensitive && action in TOUCH_ACTIONS) {
                val pkg = exec.currentPackage()
                if (pkg in SENSITIVE_PKGS) {
                    emit(JSONObject()
                        .put("index", i)
                        .put("step_id", stepId)
                        .put("ok", false)
                        .put("duration_ms", 0)
                        .put("error", "前台是敏感 App（$pkg），默认不执行。确认要动请给任务加 allow_sensitive=true")
                        .put("detail", JSONObject()
                            .put("package", pkg)
                            .put("needs_confirm", true)
                            .put("sensitive", true)))
                    failedStep = stepId
                    break
                }
            }

            val result = if (action == "diag") diagResult()
            else exec.execute(action, args, timeout)

            val payload = JSONObject()
                .put("index", i)
                .put("step_id", stepId)
                .put("ok", result.ok)
                .put("detail", result.detail)
                .put("duration_ms", result.durationMs)
            result.error?.let { payload.put("error", it) }
            // 失败时附带当前界面摘要：控件消失、被弹窗遮挡、等待不足都可能，没有现场只能猜
            if (!result.ok && action != "ui_dump") payload.put("snapshot", currentScreenBrief())
            emit(payload)
            appendLog(buildString {
                append(action)
                append(if (result.ok) " ✓" else " ✗ ")
                append(result.error?.take(40) ?: stepBrief(result))
            })
            stepLog.add(
                "${i + 1}. ${stepLabel(action, args)}" +
                    if (result.ok) "" else " · 失败：${result.error?.take(40) ?: "未知"}"
            )

            if (!result.ok) {
                // 失败即止，除非步骤标了 continue_on_fail
                val note = step.optString("note", "")
                if (!note.contains("continue_on_fail")) {
                    failedStep = stepId
                    break
                }
            }
        }
        return RunOutcome(failedStep, false)
    }

    /**
     * 回执攒批：凑满 3 条或 1 秒发一次，单条控制在 4096 字节内。
     * ntfy 按条计额度，百步任务逐步发送会很快用完当日额度。
     */
    private inner class ResultBatcher(
        private val ctx: Context,
        private val taskId: String
    ) {
        private val buf = mutableListOf<JSONObject>()
        private var lastFlush = System.currentTimeMillis()
        private var seq = 0

        fun add(stepResult: JSONObject) {
            val r = slimNodes(stepResult)
            // 装不下就先发已有内容，避免大的 ui_dump 结果把同包其他步骤挤掉
            if (buf.isNotEmpty() && estimate(r) > 2600) flush()
            buf.add(r)
            if (buf.size >= 2 || System.currentTimeMillis() - lastFlush > 800) flush()
        }

        private fun estimate(extra: JSONObject? = null): Int {
            var chars = 0
            for (o in buf) chars += o.toString().length
            extra?.let { chars += it.toString().length }
            return (chars * 14) / 10   // base64 + 信封开销约 1.4 倍
        }

        /**
         * 按字节预算截断节点树。
         *
         * 不能用固定条数：单个节点带 text/desc/bounds/center，60 条就会超出上限，
         * 最终降级到连 nodes 字段都没有。这里先精简每条，再累加到预算为止，
         * 并把 count 与 shown 一并返回，让调用方知道只看到了前几个。
         */
        private fun slimNodes(stepResult: JSONObject): JSONObject {
            val detail = stepResult.optJSONObject("detail") ?: return stepResult
            val nodes = detail.optJSONArray("nodes") ?: return stepResult
            if (nodes.length() == 0) return stepResult

            val total = detail.optInt("count", nodes.length())
            val kept = JSONArray()
            var chars = 0
            var i = 0
            while (i < nodes.length()) {
                val n = nodes.optJSONObject(i) ?: break
                val compact = compactNode(n)
                val s = compact.toString()
                // 1800 字符经 base64 约 2.5KB，给信封和其他步骤留余量
                if (chars + s.length > 1800) break
                chars += s.length
                kept.put(compact)
                i += 1
            }

            val slim = JSONObject()
                .put("nodes", kept)
                .put("count", total)
                .put("shown", kept.length())
                .put("truncated", kept.length() < total)
                .put("channel_truncated", kept.length() < total)
            stepResult.put("detail", slim)
            return stepResult
        }

        private fun compactNode(n: JSONObject): JSONObject = JSONObject()
            .put("i", n.optInt("i"))
            .put("class", n.optString("class").take(20))
            .put("text", n.optString("text").take(36))
            .put("desc", n.optString("desc").take(18))
            .put("id", n.optString("id").take(48))
            .put("clickable", n.optBoolean("clickable"))
            .put("bounds", n.optJSONArray("bounds"))
            .put("center", n.optJSONArray("center"))

        fun flush() {
            if (buf.isEmpty()) return
            val batch = JSONArray()
            var i = 0
            while (i < buf.size) {
                batch.put(buf[i]); i += 1
            }
            val payload = JSONObject()
                .put("type", "batch")
                .put("task_id", taskId)
                .put("results", batch)

            val env = NtfyCodec.envelope("batch", taskId, seq, payload, Config.ntfyKey(ctx))
            seq += 1
            buf.clear()
            lastFlush = System.currentTimeMillis()

            if (env.length <= MAX_BODY) {
                publish(replyServer(), Config.replyTopic(ctx), env)
            } else {
                // 分片：单张截图的 base64 就会超出 4096 字节。整条 payload 切成若干块，
                // 接收端按 part 拼回，拼不齐视为未送达，不给出半张图。
                val full = payload.toString()
                // 片长要按真实信封量一次：base64 之后会比原片大三分之一，再叠签名与字段，
                // 2600 的片子拼出来常在 3.7–3.9KB，偶尔就越过上限，结果是整张截图被降级成
                // 一句 truncated_detail —— 图还在手机里，AI 却永远看不到。这里逐级退让。
                var chunk = 2600
                for (size in intArrayOf(2600, 2000, 1500, 1100, 800, 600)) {
                    val probePiece = JSONObject()
                        .put("type", "chunk").put("task_id", taskId).put("part", 0)
                        .put("total", 99).put("bytes", full.length)
                        .put("data", full.substring(0, minOf(size, full.length)))
                    val probeEnv = NtfyCodec.envelope("chunk", taskId, seq, probePiece, Config.ntfyKey(ctx))
                    if (probeEnv.length <= MAX_BODY) { chunk = size; break }
                    chunk = size
                }
                val total = (full.length + chunk - 1) / chunk
                var part = 0
                var sentAll = true
                while (part < total) {
                    val from = part * chunk
                    val to = minOf(full.length, from + chunk)
                    val piece = JSONObject()
                        .put("type", "chunk")
                        .put("task_id", taskId)
                        .put("part", part)
                        .put("total", total)
                        .put("bytes", full.length)
                        .put("data", full.substring(from, to))
                    val env = NtfyCodec.envelope("chunk", taskId, seq, piece, Config.ntfyKey(ctx))
                    seq += 1
                    if (env.length > MAX_BODY) {
                        sentAll = false
                        break
                    }
                    publish(replyServer(), Config.replyTopic(ctx), env)
                    part += 1
                }
                if (sentAll) {
                    buf.clear()
                    lastFlush = System.currentTimeMillis()
                    return
                }
                // 单片也放不下时退回最简摘要
                val slim = JSONArray()
                var k = 0
                while (k < batch.length()) {
                    val o = batch.optJSONObject(k)
                    if (o != null) {
                        slim.put(
                            JSONObject()
                                .put("index", o.optInt("index"))
                                .put("step_id", o.optString("step_id"))
                                .put("ok", o.optBoolean("ok"))
                                .put("error", o.optString("error"))
                                .put("truncated_detail", true)
                        )
                    }
                    k += 1
                }
                val slimPayload = JSONObject()
                    .put("type", "batch")
                    .put("task_id", taskId)
                    .put("results", slim)
                val slimEnv = NtfyCodec.envelope("batch", taskId, seq, slimPayload, Config.ntfyKey(ctx))
                seq += 1
                publish(replyServer(), Config.replyTopic(ctx), slimEnv)
            }
        }

        fun done(ok: Boolean, failedStep: String?, cancelled: Boolean) {
            val payload = JSONObject()
                .put("type", "task_done")
                .put("task_id", taskId)
                .put("ok", ok)
            failedStep?.let { payload.put("failed_step", it) }
            if (cancelled) payload.put("cancelled", true)
            val env = NtfyCodec.envelope("task_done", taskId, 999, payload, Config.ntfyKey(ctx))
            publish(replyServer(), Config.replyTopic(ctx), env)
        }
    }

    /** 收到或拒收都要回 ack，便于区分未送达与执行失败。 */
    private fun sendAck(taskId: String, accepted: Boolean, steps: Int = 0, reason: String = "") {
        val p = JSONObject()
            .put("type", "ack")
            .put("task_id", taskId)
            .put("accepted", accepted)
            .put("steps", steps)
            .put("ts", System.currentTimeMillis())
        if (reason.isNotEmpty()) p.put("reason", reason)
        val env = NtfyCodec.envelope("ack", taskId, 0, p, Config.ntfyKey(this))
        publish(replyServer(), Config.replyTopic(this), env)
    }

    /** 失败现场：带回当前屏幕的前几个控件。 */
    private fun currentScreenBrief(): JSONObject {
        val d = exec.execute("ui_dump", JSONObject(), 3000).detail
        val nodes = d.optJSONArray("nodes")
            ?: return JSONObject().put("available", false).put("why", "读不到界面")
        val out = JSONArray()
        var i = 0
        while (i < nodes.length() && i < 8) {
            val n = nodes.optJSONObject(i) ?: break
            out.put(
                JSONObject()
                    .put("i", n.optInt("i"))
                    .put("class", n.optString("class").take(18))
                    .put("text", n.optString("text").take(30))
                    .put("id", n.optString("id").take(22))
                    .put("clickable", n.optBoolean("clickable"))
            )
            i += 1
        }
        return JSONObject()
            .put("available", true)
            .put("count", d.optInt("count", nodes.length()))
            .put("nodes", out)
    }

    /** 诊断信息：连接状态、重连次数、最后错误、无障碍状态。 */
    private fun diagResult(): StepResult {
        val d = JSONObject()
            .put("connected", connected)
            .put("mode", Config.mode(this))
            .put("server", Config.ntfyServer(this))
            // 实际在连的那台：它和配置里的 server 不一致，就说明已经换过线了
            .put("active_server", currentServer())
            // topic 不是秘密，key 才是；报全了才看得出两端是不是同一个通道
            .put("topic", Config.ntfyTopic(this))
            .put("bound", Config.boundTopic(this))
            .put("trust_bound", Config.trustBound(this))
            .put("uptime_ms", if (connectedSince > 0) System.currentTimeMillis() - connectedSince else 0)
            .put("reconnects", reconnects)
            .put("last_error", lastError)
            .put("last_task_at", lastTaskAt)
            .put("done_cache", loadDoneIds().size)
            .put("a11y", A11yService.instance != null)
            .put("sdk", Build.VERSION.SDK_INT)
        return StepResult(true, d, null, 0)
    }

    private fun publish(server: String, topic: String, body: String): Boolean {
        if (topic.isEmpty()) return false
        if (post(server, topic, body)) return true
        // 这一台发不出去就换下一台：回执本身是幂等重发安全的，多投一条不会被执行两次
        for (other in Config.endpoints(this)) {
            if (other.trimEnd('/') == server.trimEnd('/')) continue
            if (post(other, topic, body)) {
                // 只把这一条发出去，不动正在挂着的那条流：换台要连同 since 一起重置，
                // 那是 loopNtfy 的事，这里插一脚只会让流和 since 对不上
                return true
            }
        }
        return false
    }

    private fun post(server: String, topic: String, body: String): Boolean {
        val url = server.trimEnd('/') + "/" + URLEncoder.encode(topic, "UTF-8")
        return try {
            val req = Request.Builder()
                .url(url)
                .post(body.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                .build()
            httpPub.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    // 429 是额度或频率打满，记下来让下一轮换线；其它失败只是这一条没发出去
                    if (resp.code == 429) Config.markDead(this, server)
                    return@use false
                }
                // 新版 ntfy 会带 RateLimit 头，剩余为 0 时提前换线，别等下一条 429
                val limit = resp.header("RateLimit")
                val remaining = Regex("remaining\\s*=\\s*(\\d+)").find(limit ?: "")
                    ?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (remaining != null && remaining <= 0) Config.markDead(this, server)
                true
            }
        } catch (t: Throwable) {
            updateStatus("回执发送失败: ${t.message ?: "unknown"}")
            false
        }
    }

    // ------------------------------------------------------------ 去重

    private fun loadDoneIds(): MutableSet<String> {
        val raw = getSharedPreferences("bridge", MODE_PRIVATE).getString("done_ids", "[]") ?: "[]"
        val out = LinkedHashSet<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) out.add(arr.optString(i))
        } catch (_: Throwable) {
        }
        return out
    }

    private fun markDone(taskId: String) {
        val set = loadDoneIds()
        set.add(taskId)
        val arr = JSONArray()
        // 保留最近 120 条，覆盖 12 小时缓存窗口
        val keep = if (set.size > 120) set.toList().takeLast(120) else set.toList()
        for (id in keep) arr.put(id)
        getSharedPreferences("bridge", MODE_PRIVATE).edit()
            .putString("done_ids", arr.toString()).apply()
    }

    // ------------------------------------------------------------ 通知

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("豆包远控")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    private fun startForegroundCompat() {
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    /**
     * 首条消息到达即绑定。
     *
     * 引导第 3 步等的是"豆包回了第一条"，不是"通道连上了"：连接成功只说明网络通，
     * 把绑定判据放在这里，用户看到第 4 步时才真的有人能给他下指令。
     */
    private fun bindOnFirstMessage() {
        if (Config.boundTopic(this).isNotEmpty()) return
        Config.bindCurrent(this)
        getSharedPreferences("bridge", MODE_PRIVATE).edit()
            .putBoolean("bound_once", true).apply()
        appendLog("已绑定当前通道")
    }

    private fun updateStatus(text: String) {
        statusText = text
        lastStatus = text
        val was = connected
        connected = text == "已连接" || text.startsWith("执行中") || text.startsWith("空闲")
        // 记录连接建立时刻，供诊断计算 uptime
        if (connected && !was) connectedSince = System.currentTimeMillis()
        if (!connected) connectedSince = 0L
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIF_ID, buildNotification())
        } catch (_: Throwable) {
        }
    }

    private fun deviceId(): String {
        val p = getSharedPreferences("bridge", Context.MODE_PRIVATE)
        var id = p.getString("device_id", null)
        if (id.isNullOrEmpty()) {
            id = "android-" + UUID.randomUUID().toString().take(8)
            p.edit().putString("device_id", id).apply()
        }
        return id
    }

    override fun onDestroy() {
        running = false
        ws?.close(1000, "service destroyed")
        ws = null
        getSharedPreferences("bridge", MODE_PRIVATE).edit()
            .putBoolean("service_running", false).apply()
        thread?.interrupt()
        work.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
