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
 * 前台服务：把任务转成无障碍动作。
 *
 * 两条传输路可选：
 *   1. ws   —— 直连自己的中转服务（电脑/服务器上跑 server_standalone.py）
 *   2. ntfy —— 走公共通道，双方都只做出站连接，不需要任何一方有公网入站地址
 *
 * 为什么用前台服务而不是普通 Service：Android 8 起后台 Service 会在几分钟内被限制，
 * 而这个东西的全部价值就是"一直在"。前台通知是代价，也是它合法存在的凭据 ——
 * 用户随时能看到"它正在连哪里、正在跑什么"。
 */
class BridgeService : Service() {

    companion object {
        const val ACTION_START = "com.windrest.doubaorc.START"
        const val ACTION_STOP = "com.windrest.doubaorc.STOP"
        private const val CHANNEL_ID = "bridge_status"
        private const val NOTIF_ID = 1001
        private val BACKOFF = longArrayOf(1, 2, 4, 8, 15, 30)

        /** ntfy 正文上限 4096 字节，超了它会自动转成附件，我们这边就不方便读了。 */
        private const val MAX_BODY = 3800

        /**
         * 银行、支付、密码管理器。
         *
         * 这些 App 里的任何一次点击都可能真的扣钱或泄露凭据，而通道数据一旦泄露，
         * 别人也能发任务。所以默认拒绝触碰，只有任务显式带 allow_sensitive=true 才放行。
         */
        private val SENSITIVE_PKGS = setOf(
            "com.eg.android.AlipayGphone", "com.unionpay", "com.icbc", "com.ccb",
            "com.abchina", "com.cmbchina", "com.bankcomm.Bankcomm",
            "com.spdb.mobilebank.per", "com.chinamworld.main",
            "com.google.android.apps.walletnfcrel", "com.android.vending",
            "com.onePassword.android", "com.lastpass.lpandroid",
            "com.x8bit.bitwarden", "com.agilebits.onepassword"
        )

        /** 会真正"动手"的动作。读界面和切 App 不算，那不会造成损失。 */
        private val TOUCH_ACTIONS = setOf(
            "tap", "swipe", "key", "input_text", "tap_text", "tap_id"
        )

        // 供控制面板读取的实时状态。放在 companion 里而不是通知文本里，
        // 是因为通知只是给系统看的，用户真正判断"能不能用了"要看这两个字段。
        @Volatile var connected: Boolean = false
            private set
        @Volatile var lastStatus: String = "未启动"

        // 给界面用的任务态：正在做什么、第几步、上一次成没成。
        // 通知只显示一行，用户要判断"它在干嘛 / 上次成没成"需要这些字段。
        @Volatile var busy: Boolean = false
        @Volatile var lastGoal: String = ""
        @Volatile var lastOk: Boolean? = null
        @Volatile var lastSteps: Int = 0
        @Volatile var lastFinishedAt: Long = 0L
            private set
        @Volatile var lastTaskSummary: String = ""
            private set

        // 诊断用：出问题时"连不上"和"连上了但没收到"是两件事，
        // 光看 connected 分不清，所以把重连次数、最后一次错误、连上时刻都记下来。
        @Volatile var reconnects: Int = 0
            private set
        @Volatile var lastError: String = ""
            private set
        @Volatile var connectedSince: Long = 0L
            private set
        @Volatile var lastTaskAt: Long = 0L
            private set
    }

    private val work = Executors.newSingleThreadExecutor()

    /** WS 用：不能有读超时，长连接靠心跳判活。 */
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    /** ntfy 用：必须有读超时，否则服务器静默死掉时线程会永远挂着。 */
    private val httpStream = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    /** 发消息用，短连接，不共用长连接客户端。 */
    private val httpPub = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private lateinit var exec: A11yExecutor
    private var ws: WebSocket? = null
    private var thread: Thread? = null

    @Volatile private var running = false
    @Volatile private var cancelFlag = false
    @Volatile private var statusText = "未启动"

    override fun onCreate() {
        super.onCreate()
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
        thread = Thread({ loop() }, "bridge-io").also { it.start() }
    }

    // ------------------------------------------------------------ 连接循环

    private fun loop() {
        if (Config.mode(this) == Config.MODE_NTFY) loopNtfy() else loopWs()
        updateStatus("已停止")
    }

    private fun loopWs() {
        var attempt = 0
        while (running) {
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

            // onClosed/onFailure 会把 ws 置空，这里靠它判断连接已死。
            // 用轮询而不是阻塞等待，是为了同时能响应 running=false（用户点停止）。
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
     * 公共通道循环。
     *
     * 用 ntfy 的 /json 流式端点做长连接。它的每条消息都带一个 id，把最新 id 存下来
     * 下次带 since=<id> 重连，就能"断多久都不漏"——服务端缓存 12 小时。
     * 这跟 ws 那套 cursor 断点续跑是同一个思路，只是换了层壳。
     */
    private fun loopNtfy() {
        var attempt = 0
        var since = ""

        while (running) {
            val server = Config.ntfyServer(this).trimEnd('/')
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
                httpStream.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        updateStatus("通道返回 ${resp.code}")
                        throw IOException("http ${resp.code}")
                    }
                    attempt = 0
                    updateStatus("已连接")
                    val src = resp.body?.source() ?: throw IOException("没有响应体")

                    while (running) {
                        val line = src.readUtf8Line() ?: break
                        if (line.isBlank()) continue

                        val ev = try {
                            JSONObject(line)
                        } catch (t: Throwable) {
                            continue
                        }

                        val id = ev.optString("id")
                        if (id.isNotEmpty()) since = id

                        // open / keepalive / poll_limit 之类的事件不处理
                        if (ev.optString("event") != "message") continue

                        val raw = ev.optString("message")
                        if (raw.isEmpty()) continue

                        val opened = NtfyCodec.open(raw, key) ?: continue

                        when (opened.first) {
                            "task" -> work.execute { runTaskNtfy(opened.third) }
                            "cancel" -> cancelFlag = true
                            "ping" -> publish(
                                server, Config.replyTopic(this), key,
                                NtfyCodec.envelope("pong", "", 0, JSONObject(), key)
                            )
                        }
                    }
                }
            } catch (t: Throwable) {
                lastError = "${t.javaClass.simpleName}: ${t.message ?: ""}".take(120)
                if (running) updateStatus("通道断开: ${t.message ?: t.javaClass.simpleName}")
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
        lastGoal = goal
        lastSteps = steps
    }

    private fun endTask(ok: Boolean) {
        busy = false
        lastOk = ok
        lastFinishedAt = System.currentTimeMillis()
    }

    private fun runTask(msg: JSONObject, send: (JSONObject) -> Unit) {
        val taskId = msg.optString("task_id")
        val steps = msg.optJSONArray("steps") ?: JSONArray()
        val startIndex = msg.optInt("cursor", 0)
        cancelFlag = false

        updateStatus("执行中：${msg.optString("goal").take(24)}")
        beginTask(msg.optString("goal").ifEmpty { "未命名任务" }, steps.length())

        val outcome = runSteps(taskId, steps, startIndex, msg.optBoolean("allow_sensitive", false), send)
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

        // 通道数据（topic#key）一旦泄露，别人也能往这条 topic 发任务。
        // 任务带 device_id 时只认本机，等于给"被控"加一道门。
        val target = payload.optString("device_id", "")
        if (target.isNotEmpty() && target != deviceId()) {
            sendAck(taskId, accepted = false, reason = "设备不匹配：任务发给 $target，本机是 ${deviceId()}")
            markDone(taskId)
            return
        }

        // 无障碍被系统或厂商省电策略关掉时，任务一定失败，不如当场说清
        if (A11yService.instance == null) {
            sendAck(taskId, accepted = false, reason = "无障碍服务未开启，请在系统设置里重新授权豆包远控")
            markDone(taskId)
            return
        }
        // since=10m 的首次连接会把十分钟内的历史消息重放一遍。
        // 已经跑完的任务不能再跑一次，否则同一条指令会被执行两遍。
        if (taskId in loadDoneIds()) {
            updateStatus("跳过已执行任务 ${taskId.take(8)}")
            return
        }

        lastTaskAt = System.currentTimeMillis()

        // 过期任务直接丢弃：公共 topic 上任何拿到通道数据的人都能发任务，
        // 加上 ttl 后，翻旧消息重放也只会被拒，不会真的动一次界面。
        val ttl = payload.optLong("ttl", 600L)
        val created = payload.optLong("created_ms", 0L)
        if (created > 0 && System.currentTimeMillis() - created > ttl * 1000) {
            sendAck(taskId, accepted = false,
                reason = "任务已过期（发出 ${(System.currentTimeMillis() - created) / 1000} 秒，ttl=${ttl}s）")
            markDone(taskId)
            return
        }

        // 先回一条 ack。没有 ack 时，发送端看到"没回执"分不清是没送到、
        // 送到了没执行、还是执行了但结果丢了，只能干等。
        sendAck(taskId, accepted = true, steps = steps.length())

        cancelFlag = false
        updateStatus("执行中：${payload.optString("goal").take(24)}")
        beginTask(payload.optString("goal").ifEmpty { "未命名任务" }, steps.length())

        val batcher = ResultBatcher(this, taskId)
        val outcome = runSteps(taskId, steps, startIndex,
            payload.optBoolean("allow_sensitive", false)) { batcher.add(it) }

        batcher.flush()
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

    private class RunOutcome(val failedStep: String?, val cancelled: Boolean)

    /**
     * 执行主循环，传输层无关。
     *
     * emit 回调把每一步的结果交出去：ws 直接 socket.send，ntfy 攒批发布。
     */
    private fun runSteps(
        taskId: String,
        steps: JSONArray,
        startIndex: Int,
        allowSensitive: Boolean,
        emit: (JSONObject) -> Unit
    ): RunOutcome {
        var failedStep: String? = null

        for (i in startIndex until steps.length()) {
            if (cancelFlag) return RunOutcome(null, true)

            val step = steps.optJSONObject(i) ?: continue
            val stepId = step.optString("step_id", "s$i")
            val action = step.optString("action")
            val args = step.optJSONObject("args") ?: JSONObject()
            val timeout = step.optLong("timeout_ms", 20_000)

            // 让用户看得见进度：不是"执行中"，而是"第 3/5 步，正在点击"。
            updateStatus("执行中 ${i + 1}/${steps.length()} · $action")

            // 敏感 App 守门：只在真要动手的动作上检查，读屏和切 App 不拦。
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
            // 失败时顺手带一眼现场：目标控件可能已经不在、界面被弹窗盖住、
            // 或者前一步的等待不够——没有这眼现场，对方只能盲猜。
            if (!result.ok && action != "ui_dump") payload.put("snapshot", currentScreenBrief())
            emit(payload)

            if (!result.ok) {
                // 与 Python 端一致：fail fast，除非步骤上标了 continue_on_fail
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
     * 回执攒批。
     *
     * ntfy 免费额度是"每条消息算一条"，100 步任务逐步发能把当天额度用光。
     * 所以攒 2 条或 800ms 再发一条，体积控制在 4096 字节以内。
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
            // 装不下就先把手上的发掉，让这一条自己单独成包。
            // 否则 ui_dump 那种大结果会把同包前两步的 detail 一起拖下水。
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
         * 节点树太大就按字节预算裁，能装多少装多少。
         *
         * 固定"留 60 个"是不行的：设置界面一条节点就带 text/desc/bounds/center，
         * 60 个轻松破 10KB，最后还是超限降级、连 nodes 字段都消失。
         * 所以先精简每条（截短文本），再按预算累加，装不下就停，
         * 并把 count / shown 一并告诉对方，让 AI 知道"只看到前几个"。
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
                // 1800 字符 ≈ base64 后 2.5KB，给信封和其他步骤留够余量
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
            .put("id", n.optString("id").take(26))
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
                publish(Config.ntfyServer(ctx), Config.replyTopic(ctx), Config.ntfyKey(ctx), env)
            } else {
                // 太大就降级：只发每步的 ok/错误，detail 丢掉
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
                val slimEnv = NtfyCodec.envelope("batch", taskId, seq - 1, slimPayload, Config.ntfyKey(ctx))
                publish(Config.ntfyServer(ctx), Config.replyTopic(ctx), Config.ntfyKey(ctx), slimEnv)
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
            publish(Config.ntfyServer(ctx), Config.replyTopic(ctx), Config.ntfyKey(ctx), env)
        }
    }

    /** 任务收到/拒收都要立刻回一条 ack，让发送端能区分"没送到"和"执行失败"。 */
    private fun sendAck(taskId: String, accepted: Boolean, steps: Int = 0, reason: String = "") {
        val p = JSONObject()
            .put("type", "ack")
            .put("task_id", taskId)
            .put("accepted", accepted)
            .put("steps", steps)
            .put("ts", System.currentTimeMillis())
        if (reason.isNotEmpty()) p.put("reason", reason)
        val env = NtfyCodec.envelope("ack", taskId, 0, p, Config.ntfyKey(this))
        publish(Config.ntfyServer(this), Config.replyTopic(this), Config.ntfyKey(this), env)
    }

    /** 现场快照：某步失败时把当前屏幕前几个控件带回去，否则对方只知道"失败了"。 */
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

    /** 诊断快照：连接状态、重连次数、最后错误、无障碍状态，一次说清。 */
    private fun diagResult(): StepResult {
        val d = JSONObject()
            .put("connected", connected)
            .put("mode", Config.mode(this))
            .put("server", Config.ntfyServer(this))
            .put("topic_head", Config.ntfyTopic(this).take(10))
            .put("uptime_ms", if (connectedSince > 0) System.currentTimeMillis() - connectedSince else 0)
            .put("reconnects", reconnects)
            .put("last_error", lastError)
            .put("last_task_at", lastTaskAt)
            .put("done_cache", loadDoneIds().size)
            .put("a11y", A11yService.instance != null)
            .put("sdk", Build.VERSION.SDK_INT)
        return StepResult(true, d, null, 0)
    }

    private fun publish(server: String, topic: String, key: String, body: String): Boolean {
        if (topic.isEmpty()) return false
        val url = server.trimEnd('/') + "/" + URLEncoder.encode(topic, "UTF-8")
        return try {
            val req = Request.Builder()
                .url(url)
                .post(body.toRequestBody("text/plain; charset=utf-8".toMediaType()))
                .build()
            httpPub.newCall(req).execute().use { it.isSuccessful }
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
        // 只留最近 120 条，够覆盖 12 小时缓存窗口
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

    private fun updateStatus(text: String) {
        statusText = text
        lastStatus = text
        val was = connected
        connected = text == "已连接" || text.startsWith("执行中") || text.startsWith("空闲")
        // 从断到连的那一刻记时间，diag 里的 uptime 才有意义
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
