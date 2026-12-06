package com.windrest.doubaorc

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class StepResult(
    val ok: Boolean,
    val detail: JSONObject,
    val error: String?,
    val durationMs: Long
)

/**
 * 动作执行器。动作全部通过无障碍 API 完成，不需要 ADB 或电脑。
 *
 * 动作集：tap / swipe / key / input_text / ui_dump / tap_text / tap_id / screenshot /
 * open_app / open_url。没有 shell 动作：无障碍不提供执行命令的通道；有 root 或 Shizuku 时，
 * 输入事件可改走 shell 注入。
 *
 * 所有界面操作都要在主线程发起，所以每个动作都投递到主线程并等结果返回，
 * 调用方拿到的是确定的成败，而不是"已发出"。
 */
class A11yExecutor(
    private val ctx: Context,
    private val maxNodes: Int = 800
) {

    private val main = Handler(Looper.getMainLooper())

    /** 上一次 ui_dump 的节点，tap_node 按这里的下标取位置。 */
    @Volatile
    private var lastNodes: List<Node> = emptyList()

    fun supportedActions(): List<String> = listOf(
        "tap", "tap_node", "swipe", "key", "input_text", "ui_dump", "tap_text",
        "tap_id", "screenshot", "open_app", "open_url", "wait", "wait_until", "noop"
    )

    /**
     * 每个动作的合法参数名。缺参数时原样回给对方，避免调用方靠猜字段名试错。
     */
    private fun schemaOf(action: String): String = when (action) {
        "tap" -> "{x:int, y:int, space:\"px|norm\" 可选}"
        "tap_node" -> "{index:int，取上一次 ui_dump 的 i}"
        "swipe" -> "{x1,y1,x2,y2:int, ms:int 可选}"
        "key" -> "{code:\"KEYCODE_BACK|HOME|APP_SWITCH|NOTIFICATION\"}"
        "input_text" -> "{text:string}"
        "ui_dump" -> "{}"
        "tap_text" -> "{text:string, index:int 可选, exact:bool 可选}"
        "tap_id" -> "{resource_id:string}"
        "screenshot" -> "{quality:int 30-95 可选, scale:0.2-1 可选}"
        "open_app" -> "{package:string, 如 com.android.settings}"
        "open_url" -> "{url:string}"
        "wait" -> "{ms:int}"
        "wait_until" -> "{text:string 或 id:string, timeout_ms:int 可选}"
        "diag" -> "{}"
        else -> "{}"
    }

    private fun validate(action: String, args: JSONObject): String? = when (action) {
        "tap" -> if (!args.has("x") || !args.has("y")) "缺少 x 或 y" else null
        "tap_node" -> if (!args.has("index")) "缺少 index" else null
        "swipe" -> if (!args.has("x1") || !args.has("y1") ||
            !args.has("x2") || !args.has("y2")) "缺少 x1/y1/x2/y2" else null
        "input_text" -> if (args.optString("text").isEmpty()) "text 不能为空" else null
        "tap_text" -> if (args.optString("text").isEmpty()) "text 不能为空" else null
        "tap_id" -> if (args.optString("resource_id").isEmpty())
            "缺少 resource_id（字段名是 resource_id，不是 id）" else null
        "open_app" -> if (args.optString("package").isEmpty()) "缺少 package" else null
        "open_url" -> if (args.optString("url").isEmpty()) "缺少 url" else null
        else -> null
    }

    /** 当前前台包名。每次点击前都要查，走 dumpNodes 太慢。 */
    fun currentPackage(): String = try {
        service()?.rootInActiveWindow?.packageName?.toString() ?: ""
    } catch (_: Throwable) {
        ""
    }

    /** 当前窗口标题，用于显示"正在操作哪个界面"。 */
    fun currentWindowTitle(): String = try {
        val r = service()?.rootInActiveWindow
        val cls = r?.className?.toString() ?: ""
        cls.substringAfterLast('.')
    } catch (_: Throwable) {
        ""
    }

    fun execute(action: String, args: JSONObject, timeoutMs: Long): StepResult {
        val started = System.currentTimeMillis()
        if (action !in supportedActions()) {
            return StepResult(
                false,
                JSONObject().put("supported", JSONArray(supportedActions())),
                "unknown action: $action", 0
            )
        }
        validate(action, args)?.let { why ->
            return StepResult(
                false,
                JSONObject().put("schema", schemaOf(action)),
                "$why（$action 的参数：${schemaOf(action)}）", 0
            )
        }
        val result = when (action) {
            "noop" -> StepResult(true, JSONObject(), null, 0)
            "wait" -> {
                val ms = args.optInt("ms", 800).toLong()
                Thread.sleep(ms)
                StepResult(true, JSONObject().put("waited_ms", ms), null, 0)
            }
            // 这四个动作自带"主线程发起、调用线程等待"，再包 runOnMain 会死锁
            "tap" -> tapResolved(args.getInt("x"), args.getInt("y"), args.optString("space", "px"))
            "tap_node" -> tapNode(args.optInt("index", -1))
            "swipe" -> swipe(
                args.getInt("x1"), args.getInt("y1"),
                args.getInt("x2"), args.getInt("y2"),
                args.optInt("ms", 320)
            )
            "key" -> runOnMain(timeoutMs) { key(args.optString("code", "KEYCODE_BACK")) }
            "input_text" -> runOnMain(timeoutMs) { inputText(args.optString("text", "")) }
            "ui_dump" -> {
                val d = dumpNodes(args.optString("filter", ""), args.optInt("limit", 0))
                if (d.has("error")) StepResult(false, d, d.optString("error"), 0)
                else StepResult(true, d, null, 0)
            }
            // 按条件等界面到位，不固定毫秒数；wait_until 同时充当最终状态断言
            "wait_until" -> waitUntil(
                args.optString("text", ""),
                args.optString("id", ""),
                args.optLong("timeout_ms", 8000)
            )
            "tap_text" -> tapByMatcher(args.optString("text", ""), args.optInt("index", 0)) { n ->
                if (args.optBoolean("exact", false)) {
                    n.text == args.optString("text", "") || n.desc == args.optString("text", "")
                } else {
                    n.text.contains(args.optString("text", "")) ||
                            n.desc.contains(args.optString("text", ""))
                }
            }
            "tap_id" -> tapByMatcher(args.optString("resource_id", ""), 0) { n ->
                n.id == args.optString("resource_id", "")
            }
            // 没写参数就用用户在设置里选的画质，写了两者都以参数为准
            "screenshot" -> screenshot(
                args.optInt("quality", Config.shotQuality(ctx)),
                args.optDouble("scale", Config.shotScale(ctx).toDouble()).toFloat().coerceIn(0.2f, 1f)
            )
            "open_app" -> runOnMain(timeoutMs) { openApp(args.optString("package", "")) }
            "open_url" -> runOnMain(timeoutMs) { openUrl(args.optString("url", "")) }
            "shell" -> StepResult(
                false, JSONObject(),
                "shell 需要 ADB 或 Shizuku 通道，无障碍执行器不支持", 0
            )
            else -> StepResult(false, JSONObject(), "unknown action: $action", 0)
        }
        return result.copy(durationMs = System.currentTimeMillis() - started)
    }

    // ------------------------------------------------------------ 调度

    private fun runOnMain(timeoutMs: Long, block: () -> StepResult): StepResult {
        val latch = CountDownLatch(1)
        var out: StepResult? = null
        main.post {
            out = try {
                block()
            } catch (t: Throwable) {
                StepResult(false, JSONObject(), "${t.javaClass.simpleName}: ${t.message}", 0)
            }
            latch.countDown()
        }
        val finished = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        val r = out
        return if (finished && r != null) r
        else StepResult(false, JSONObject(), "操作超时 ${timeoutMs}ms", 0)
    }

    /**
     * 在主线程执行并直接返回值，供 rootInActiveWindow、collectNodes 这类必须主线程读取的操作使用。
     * 与 runOnMain 的区别是不包装成 StepResult，调用后还能继续等待其他动作。
     */
    private fun <T> onMainValue(timeoutMs: Long, block: () -> T): T? {
        val latch = CountDownLatch(1)
        var out: T? = null
        main.post {
            try {
                out = block()
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return out
    }

    // ------------------------------------------------------------ 给引导脚本的口

    /** 界面快照的一行。引导脚本按文字找落点，不占用 tap_node 的下标。 */
    data class Look(
        val text: String,
        val desc: String,
        val cls: String,
        val rect: Rect,
        val clickable: Boolean
    ) {
        fun label(): String = text.ifEmpty { desc }
    }

    fun look(): List<Look> {
        val svc = service() ?: return emptyList()
        val snap = onMainValue<Pair<List<Node>, Boolean>>(6000) { collectNodes(svc) } ?: return emptyList()
        return snap.first.map { Look(it.text, it.desc, it.cls, it.rect, it.clickable) }
    }

    /** 按文字或描述点一下，落点会画出来。命中返回那句文字，没命中返回 null。 */
    fun tapLabel(vararg labels: String): String? {
        val hit = look().firstOrNull { n ->
            labels.any { l -> n.text.contains(l) || n.desc.contains(l) }
        } ?: return null
        val shown = hit.label()
        return if (tap(hit.rect.centerX(), hit.rect.centerY(), "点「${shown.take(8)}」").ok) shown else null
    }

    /**
     * 按文字或描述**完全相同**再点。
     *
     * 豆包首页那张模式卡只写着「工作」，而同一屏的欢迎语是「今天有什么工作要处理？」——
     * 用包含匹配会先撞上后者，点下去什么都不发生，脚本还以为切成功了。
     */
    fun tapLabelExact(vararg labels: String): String? {
        val hit = look().firstOrNull { n ->
            n.clickable && labels.any { l -> n.text == l || n.desc == l }
        } ?: return null
        val shown = hit.label()
        return if (tap(hit.rect.centerX(), hit.rect.centerY(), "点「${shown.take(8)}」").ok) shown else null
    }

    /** 页面上有没有这段字（或描述）。用于确认某一步真的生效，而不是发出去就算完。 */
    fun hasText(needle: String): Boolean =
        needle.isNotEmpty() && look().any { it.text.contains(needle) || it.desc.contains(needle) }

    fun hasEditor(): Boolean = look().any { it.cls.contains("EditText") }

    /** 点输入框本身，而不是偷偷 SET_TEXT：用户看得见这一步点在哪。 */
    fun tapEditor(): Boolean {
        val list = look()
        val edit = list.firstOrNull { it.cls.contains("EditText") }
            ?: list.firstOrNull { it.clickable && (it.desc.contains("发消息") || it.text.contains("发消息")) }
            ?: return false
        return tap(edit.rect.centerX(), edit.rect.centerY(), "点输入框").ok
    }

    fun setFocusText(text: String): Boolean = inputText(text).ok

    /** 按 0–1000 的纵向比例滑一下，用于把藏在下面的入口露出来。 */
    fun swipeRatio(y1: Int, y2: Int, ms: Int = 320): Boolean {
        val (w, h) = screenSize()
        val x = w / 2
        return swipe(x, y1 * h / 1000, x, y2 * h / 1000, ms, "滑动").ok
    }

    /**
     * 把当前界面压成可读文本。
     *
     * 界面结构一变，脚本就点不到东西；与其猜，不如把当下的元素原样导出来，
     * 交给能改脚本的一方（人或模型）去对。
     */
    fun probe(limit: Int = 150): String {
        val pkg = currentPackage()
        val rows = look().take(limit)
        val head = "包名：${pkg.ifEmpty { "未知" }}　节点：${rows.size}\n"
        val body = rows.joinToString("\n") { n ->
            val bits = buildList {
                add(n.cls.ifEmpty { "?" })
                if (n.text.isNotEmpty()) add("text=\"${n.text.replace("\n", " ").take(40)}\"")
                if (n.desc.isNotEmpty()) add("desc=\"${n.desc.replace("\n", " ").take(40)}\"")
                if (n.clickable) add("clickable")
                add("[${n.rect.left},${n.rect.top},${n.rect.right},${n.rect.bottom}]")
            }
            bits.joinToString(" | ")
        }
        return head + body
    }

    private fun service(): A11yService? = A11yService.instance

    /** 取当前光标；服务不在时返回空实现。 */
    private val svcCursor: CursorOverlay? get() = service()?.cursor

    /** 点击时震动一次，默认开。 */
    private fun buzz() {
        if (!ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE).getBoolean("vibrate_each", true)) return
        runCatching {
            val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(android.os.VibrationEffect.createOneShot(30,
                    android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(30)
            }
        }
    }

    private fun noService(): StepResult =
        StepResult(
            false, JSONObject(),
            if (ShellBridge.hasRoot() || ShellBridge.shizukuGranted())
                "无障碍未开，这一步需要读屏；点击/输入可以走 shell，读屏请开无障碍"
            else "无障碍服务未启用，请在系统设置里开启豆包远控",
            0
        )

    /** 有 root 或 Shizuku 时改用 shell 注入输入事件。 */
    private fun shellInput(cmd: String): Boolean = (ShellBridge.hasRoot() || ShellBridge.shizukuGranted())
        .let { can -> can && ShellBridge.exec(cmd, 8000).ok }

    // ------------------------------------------------------------ 触控

    /**
     * 坐标可能来自两处：节点树（屏幕像素）或看截图估的（0–1000 相对值）。
     * 两者差一个数量级，混用会点飞，所以要求显式声明 space，并按屏幕尺寸换算。
     */
    private fun tapResolved(x: Int, y: Int, space: String): StepResult {
        if (space != "norm") {
            val (w, h) = screenSize()
            if (x !in 0..w || y !in 0..h) {
                return StepResult(
                    false,
                    JSONObject().put("x", x).put("y", y).put("screen", JSONArray().put(w).put(h)),
                    "坐标超出屏幕 ${w}x$h；若来自截图比例，请用 space=\"norm\"（0–1000）",
                    0
                )
            }
            return tap(x, y)
        }
        val (w, h) = screenSize()
        val px = (x / 1000f * w).toInt()
        val py = (y / 1000f * h).toInt()
        val r = tap(px, py)
        return r.copy(detail = r.detail.put("norm", JSONArray().put(x).put(y)))
    }

    private fun screenSize(): Pair<Int, Int> {
        val dm = ctx.resources.displayMetrics
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
        val b = android.graphics.Rect()
        wm?.defaultDisplay?.getRectSize(b)
        val w = if (b.width() > 0) b.width() else dm.widthPixels
        val h = if (b.height() > 0) b.height() else dm.heightPixels
        return w to h
    }

    /** 按上一次 ui_dump 的下标点击，位置取节点自身中心，不经过坐标换算。 */
    private fun tapNode(index: Int): StepResult {
        val nodes = lastNodes
        if (nodes.isEmpty()) {
            return StepResult(false, JSONObject(), "还没有界面快照，先 ui_dump", 0)
        }
        val n = nodes.getOrNull(index)
            ?: return StepResult(
                false,
                JSONObject().put("count", nodes.size),
                "index 越界：上次快照只有 ${nodes.size} 个节点",
                0
            )
        val shown = n.text.ifEmpty { n.desc }.take(12)
        if (!n.rect.isEmpty) return tap(n.rect.centerX(), n.rect.centerY(), "点「$shown」")
        return StepResult(false, JSONObject(), "该节点没有边界，改用 tap_text 或 tap_id", 0)
    }

    private fun tap(x: Int, y: Int, label: String = "点击"): StepResult {
        val svc = service()
        if (svc == null) {
            // 没有无障碍时走 shell 注入：没有落点光标，但动作真实执行
            return if (shellInput("input tap $x $y"))
                StepResult(true, JSONObject().put("x", x).put("y", y).put("via", "shell"), null, 0)
            else noService()
        }
        // 先画落点再点击，让用户看到动作落在哪
        svcCursor?.tap(x.toFloat(), y.toFloat(), label)
        // 路径必须有两个点：零长度路径在部分 ROM 上被判为无效手势，点击会静默丢失
        val path = Path().apply {
            moveTo(x.toFloat(), y.toFloat())
            lineTo(x + 0.6f, y + 0.6f)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 80)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchAsync(svc, gesture, 1600)
        if (ok) buzz()
        return StepResult(ok, JSONObject().put("x", x).put("y", y), if (ok) null else "gesture 未完成", 0)
    }

    private fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int, label: String = "滑动"): StepResult {
        val svc = service() ?: run {
            val ok = shellInput("input swipe $x1 $y1 $x2 $y2 $durationMs")
            return if (ok) StepResult(
                true,
                JSONObject().put("from", JSONArray().put(x1).put(y1))
                    .put("to", JSONArray().put(x2).put(y2)).put("via", "shell"),
                null, 0
            ) else noService()
        }
        svcCursor?.swipe(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), durationMs, label)
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.toLong().coerceAtLeast(60))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchAsync(svc, gesture, durationMs + 1500L)
        return StepResult(
            ok,
            JSONObject().put("from", JSONArray().put(x1).put(y1))
                .put("to", JSONArray().put(x2).put(y2)),
            if (ok) null else "gesture 未完成", 0
        )
    }

    /**
     * 手势由主线程发起，但等待放在调用线程。
     *
     * dispatchGesture 的完成回调也投递到主线程，主线程阻塞等待会让回调永远到不了。
     */
    private fun dispatchAsync(
        svc: AccessibilityService,
        gesture: GestureDescription,
        waitMs: Long
    ): Boolean {
        val latch = CountDownLatch(1)
        var success = false
        main.post {
            try {
                val dispatched = svc.dispatchGesture(
                    gesture,
                    object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(g: GestureDescription?) {
                            success = true
                            latch.countDown()
                        }

                        override fun onCancelled(g: GestureDescription?) {
                            success = false
                            latch.countDown()
                        }
                    },
                    null // null = 回调派发到服务的主线程
                )
                if (!dispatched) latch.countDown()
            } catch (t: Throwable) {
                latch.countDown()
            }
        }
        latch.await(waitMs, TimeUnit.MILLISECONDS)
        return success
    }

    // ------------------------------------------------------------ 按键

    private fun key(code: String): StepResult {
        val svc = service()
        if (svc == null) {
            // input keyevent 接受 KEYCODE_* 名称，与这里同一套常量
            return if (shellInput("input keyevent $code"))
                StepResult(true, JSONObject().put("key", code).put("via", "shell"), null, 0)
            else noService()
        }
        val global = when (code) {
            "KEYCODE_BACK" -> AccessibilityService.GLOBAL_ACTION_BACK
            "KEYCODE_HOME" -> AccessibilityService.GLOBAL_ACTION_HOME
            "KEYCODE_RECENTS", "KEYCODE_APP_SWITCH" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "KEYCODE_NOTIFICATION" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            else -> null
        } ?: return StepResult(
            false, JSONObject().put("key", code),
            "无障碍只能发送 BACK/HOME/RECENTS 等全局动作，$code 请走 ADB", 0
        )
        val ok = svc.performGlobalAction(global)
        return StepResult(ok, JSONObject().put("key", code), if (ok) null else "performGlobalAction 失败", 0)
    }

    // ------------------------------------------------------------ 输入

    private fun waitUntil(text: String, id: String, timeoutMs: Long): StepResult {
        val started = System.currentTimeMillis()
        var tries = 0
        var lastCount = 0
        while (System.currentTimeMillis() - started < timeoutMs) {
            val d = dumpNodes()
            val nodes = d.optJSONArray("nodes")
            lastCount = nodes?.length() ?: 0
            if (nodes != null) {
                var k = 0
                while (k < nodes.length()) {
                    val n = nodes.optJSONObject(k)
                    k += 1
                    if (n == null) continue
                    val blob = n.optString("text") + " " + n.optString("desc")
                    val idHit = id.isNotEmpty() && n.optString("id") == id
                    val textHit = text.isNotEmpty() && blob.contains(text)
                    if (idHit || textHit) {
                        val cost = System.currentTimeMillis() - started
                        return StepResult(true,
                            JSONObject().put("matched", true).put("tries", tries)
                                .put("elapsed_ms", cost).put("nodes", lastCount),
                            null, cost)
                    }
                }
            }
            tries += 1
            Thread.sleep(250)
        }
        val cost = System.currentTimeMillis() - started
        return StepResult(false,
            JSONObject().put("matched", false).put("tries", tries).put("nodes", lastCount),
            "等了 ${timeoutMs}ms 没等到「${text.ifEmpty { id }}」（最后读到 $lastCount 个节点）",
            cost)
    }

    private fun inputText(text: String): StepResult {
        val svc = service() ?: run {
            // input text 把空格写成 %s，否则会被 shell 拆成多个参数
            val escaped = text.replace(" ", "%s")
            val ok = shellInput("input text '$escaped'")
            return if (ok) StepResult(true, JSONObject().put("method", "shell_input").put("len", text.length), null, 0)
            else noService()
        }
        val focus = svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: return StepResult(false, JSONObject(), "找不到焦点输入框（先点一下输入框）", 0)

        val bundle = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text
            )
        }
        if (focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)) {
            return StepResult(true, JSONObject().put("method", "set_text").put("len", text.length), null, 0)
        }

        // 兜底：剪贴板加粘贴，应对不响应 SET_TEXT 的输入框
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("bridge", text))
        val pasted = focus.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        return StepResult(
            pasted,
            JSONObject().put("method", "clipboard_paste"),
            if (pasted) null else "SET_TEXT 与粘贴都失败，该输入框可能受保护",
            0
        )
    }

    // ------------------------------------------------------------ 界面树

    private class Node(
        val text: String,
        val desc: String,
        val id: String,
        val cls: String,
        val rect: Rect,
        val clickable: Boolean
    )

    private fun collectNodes(svc: AccessibilityService): Pair<List<Node>, Boolean> {
        val root = svc.rootInActiveWindow ?: return Pair(emptyList(), false)
        val out = ArrayList<Node>(maxNodes)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var truncated = false

        while (queue.isNotEmpty()) {
            if (out.size >= maxNodes) {
                truncated = true
                break
            }
            val n = queue.removeFirst()
            val rect = Rect()
            n.getBoundsInScreen(rect)

            val text = n.text?.toString()?.trim().orEmpty()
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            val rid = n.viewIdResourceName.orEmpty()
            val cls = n.className?.toString()?.substringAfterLast('.').orEmpty()

            // 与 Python 端 trim_ui_xml 用同一套过滤规则
            val usable = n.isVisibleToUser && rect.width() > 0 && rect.height() > 0 &&
                    (text.isNotEmpty() || desc.isNotEmpty() || rid.isNotEmpty() || n.isClickable)
            if (usable) {
                out.add(Node(text, desc, rid.substringAfterLast('/'), cls, rect, n.isClickable))
            }

            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.add(it) }
            }
        }
        return Pair(out, truncated)
    }

    private fun dumpNodes(filter: String = "", limit: Int = 0): JSONObject {
        val svc = service() ?: return JSONObject()
            .put("nodes", JSONArray()).put("count", 0).put("truncated", false)
            .put("error", "无障碍服务未启用")

        val snapshot = onMainValue<Pair<List<Node>, Boolean>>(8000) { collectNodes(svc) }
            ?: return JSONObject()
                .put("nodes", JSONArray()).put("count", 0).put("truncated", false)
                .put("error", "界面读取超时")
        var (nodes, truncated) = snapshot
        if (filter == "clickable") nodes = nodes.filter { it.clickable }
        if (limit > 0 && nodes.size > limit) {
            nodes = nodes.take(limit)
            truncated = true
        }
        lastNodes = nodes
        val arr = JSONArray()
        nodes.forEachIndexed { i, n ->
            arr.put(
                JSONObject()
                    .put("i", i)
                    .put("class", n.cls)
                    .put("text", n.text)
                    .put("desc", n.desc)
                    .put("id", n.id)
                    .put("clickable", n.clickable)
                    .put("bounds", JSONArray().put(n.rect.left).put(n.rect.top)
                        .put(n.rect.right).put(n.rect.bottom))
                    .put("center", JSONArray().put(n.rect.centerX()).put(n.rect.centerY()))
            )
        }
        return JSONObject().put("nodes", arr).put("count", arr.length()).put("truncated", truncated)
    }

    /**
     * 直接让控件接收点击。
     *
     * 坐标点击依赖"读到的矩形"和"屏幕上真实位置"完全一致；一旦浮层偏移、
     * 截图缩放或分辨率换算有半点出入，就会点在旁边。控件点击交给系统派发，没有这层换算。
     * 只有控件不接受 ACTION_CLICK 时，调用方才退回合成手势。
     */
    private fun clickNodeBy(predicate: (Node) -> Boolean): Node? {
        val svc = service() ?: return null
        return onMainValue<Node?>(4000) {
            val root = svc.rootInActiveWindow ?: return@onMainValue null
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var guard = 0
            while (queue.isNotEmpty() && guard < maxNodes) {
                guard += 1
                val n = queue.removeFirst()
                val rect = Rect()
                n.getBoundsInScreen(rect)
                val text = n.text?.toString()?.trim().orEmpty()
                val desc = n.contentDescription?.toString()?.trim().orEmpty()
                val rid = n.viewIdResourceName.orEmpty().substringAfterLast('/')
                val cls = n.className?.toString()?.substringAfterLast('.').orEmpty()
                val node = Node(text, desc, rid, cls, rect, n.isClickable)
                if (n.isVisibleToUser && rect.width() > 0 && rect.height() > 0 && predicate(node)) {
                    // 不可点的节点往父级找一次：很多列表项自己不可点，点击动作在父容器上
                    var target: AccessibilityNodeInfo? = n
                    var hops = 0
                    while (target != null && !target.isClickable && hops < 3) {
                        target = target.parent
                        hops += 1
                    }
                    if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return@onMainValue node
                    }
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            }
            null
        }
    }

    private fun tapByMatcher(
        needle: String,
        index: Int,
        predicate: (Node) -> Boolean
    ): StepResult {
        if (needle.isEmpty()) return StepResult(false, JSONObject(), "匹配条件为空", 0)
        val svc = service() ?: return noService()
        val snapshot = onMainValue<Pair<List<Node>, Boolean>>(8000) { collectNodes(svc) }
            ?: return StepResult(false, JSONObject(), "界面读取超时", 0)
        val (nodes, _) = snapshot
        val matches = nodes.filter(predicate)
        // 先让控件自己接这一下：performAction(CLICK) 由系统按控件真实位置派发，
        // 不受截图缩放、浮层偏移、分辨率换算影响。合成坐标点在这些偏差下会点空。
        clickNodeBy(predicate)?.let { hit ->
            val shown = hit.text.ifEmpty { hit.desc }.take(10)
            return StepResult(
                true,
                JSONObject().put("matched", hit.text.ifEmpty { hit.desc })
                    .put("bounds", JSONArray().put(hit.rect.left).put(hit.rect.top)
                        .put(hit.rect.right).put(hit.rect.bottom))
                    .put("via", "node"),
                null, 0
            ).also { svcCursor?.tap(hit.rect.centerX().toFloat(), hit.rect.centerY().toFloat(), "点「$shown」") }
        }
        if (matches.isEmpty()) {
            return StepResult(
                false, JSONObject().put("count", nodes.size),
                "没有匹配到「$needle」（共 ${nodes.size} 个节点）", 0
            )
        }
        if (index >= matches.size) {
            return StepResult(
                false, JSONObject().put("matches", matches.size),
                "index $index 越界（匹配 ${matches.size} 个）", 0
            )
        }
        val target = matches[index]
        val shown = target.text.ifEmpty { target.desc }.take(10)
        return tap(target.rect.centerX(), target.rect.centerY(), "点「$shown」").let {
            StepResult(
                it.ok,
                it.detail.put("matched", target.text.ifEmpty { target.desc })
                    .put("bounds", JSONArray().put(target.rect.left).put(target.rect.top)
                        .put(target.rect.right).put(target.rect.bottom)),
                it.error,
                0
            )
        }
    }

    // ------------------------------------------------------------ 应用跳转

    private fun openApp(pkg: String): StepResult {
        if (pkg.isEmpty()) return StepResult(false, JSONObject(), "package 为空", 0)
        val intent = ctx.packageManager.getLaunchIntentForPackage(pkg)
            ?: return StepResult(false, JSONObject().put("package", pkg), "找不到可启动的 Activity", 0)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
        return StepResult(true, JSONObject().put("package", pkg), null, 0)
    }

    private fun openUrl(url: String): StepResult {
        if (url.isEmpty()) return StepResult(false, JSONObject(), "url 为空", 0)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
        return StepResult(true, JSONObject().put("url", url), null, 0)
    }

    // ------------------------------------------------------------ 截图

    /**
     * 截图。quality 与 scale 用来换速度：视觉模型吃掉一张 1080p PNG 的开销，
     * 往往比"看不清一个像素"代价大得多，所以默认允许降低清晰度。
     */
    private fun screenshot(
        quality: Int = Config.shotQuality(ctx),
        scale: Float = Config.shotScale(ctx)
    ): StepResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return StepResult(false, JSONObject(), "截图需要 Android 11+（API 30）", 0)
        }
        val svc = service() ?: return noService()

        val latch = CountDownLatch(1)
        var b64: String? = null
        var failure: String? = null
        var format = "jpeg"

        val callback = object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                try {
                    val raw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                    val bmp = if (scale < 0.99f && raw != null) {
                        Bitmap.createScaledBitmap(
                            raw,
                            (raw.width * scale).toInt().coerceAtLeast(1),
                            (raw.height * scale).toInt().coerceAtLeast(1),
                            true
                        )
                    } else {
                        raw
                    }
                    val baos = ByteArrayOutputStream()
                    // WebP 同画质比 JPEG 小三成左右，通道额度是按字节算的
                    val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        Bitmap.CompressFormat.JPEG
                    }
                    bmp?.compress(fmt, quality.coerceIn(30, 95), baos)
                    format = if (fmt == Bitmap.CompressFormat.WEBP_LOSSY) "webp" else "jpeg"
                    b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                } catch (t: Throwable) {
                    failure = t.message
                } finally {
                    result.hardwareBuffer.close()
                    latch.countDown()
                }
            }

            override fun onFailure(errorCode: Int) {
                failure = when (errorCode) {
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR ->
                        "内部错误（可能被 FLAG_SECURE 屏蔽）"
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
                        "无障碍无权限"
                    else -> "错误码 $errorCode"
                }
                latch.countDown()
            }
        }

        // 发起在主线程，等待在调用线程
        main.post {
            svc.takeScreenshot(Display.DEFAULT_DISPLAY, { r -> r.run() }, callback)
        }
        latch.await(3000, TimeUnit.MILLISECONDS)

        val data = b64
        return if (data != null) {
            StepResult(
                true,
                JSONObject().put("screenshot_b64", data).put("format", format),
                null, 0
            )
        } else {
            StepResult(false, JSONObject(), failure ?: "截图超时", 0)
        }
    }
}
