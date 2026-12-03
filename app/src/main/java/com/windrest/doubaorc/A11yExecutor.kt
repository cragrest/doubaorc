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
 * 无障碍执行器：不依赖 ADB、不依赖电脑，全靠系统授予的无障碍权限完成动作。
 *
 * 能力覆盖（对照 Python 端的动作集）：
 *   tap / swipe / key / input_text / ui_dump / tap_text / tap_id / screenshot / open_app / open_url
 * 不支持：
 *   shell —— 无障碍没有执行 shell 的通道，这类步骤请走 ADB 路线或后续接 Shizuku。
 *
 * 所有操作必须在主线程发起，因此每个动作都 post 到主线程并等待结果，
 * 这样网络线程拿到的就是确定的成功/失败，而不是"发出去了但不知道有没有生效"。
 */
class A11yExecutor(
    private val ctx: Context,
    private val maxNodes: Int = 800
) {

    private val main = Handler(Looper.getMainLooper())

    fun supportedActions(): List<String> = listOf(
        "tap", "swipe", "key", "input_text", "ui_dump", "tap_text",
        "tap_id", "screenshot", "open_app", "open_url", "wait", "wait_until", "noop"
    )

    /**
     * 每个动作的合法参数清单。缺参数时把这份清单原样回给对方，
     * 免得调用方按字段名猜——之前 tap_id 传 "id" 而不是 "resource_id"，
     * 报错只说"没匹配到"，来回试了两轮才定位。
     */
    private fun schemaOf(action: String): String = when (action) {
        "tap" -> "{x:int, y:int}"
        "swipe" -> "{x1,y1,x2,y2:int, ms:int 可选}"
        "key" -> "{code:\"KEYCODE_BACK|HOME|APP_SWITCH|NOTIFICATION\"}"
        "input_text" -> "{text:string}"
        "ui_dump" -> "{}"
        "tap_text" -> "{text:string, index:int 可选}"
        "tap_id" -> "{resource_id:string}"
        "screenshot" -> "{}"
        "open_app" -> "{package:string, 如 com.android.settings}"
        "open_url" -> "{url:string}"
        "wait" -> "{ms:int}"
        "wait_until" -> "{text:string 或 id:string, timeout_ms:int 可选}"
        "diag" -> "{}"
        else -> "{}"
    }

    private fun validate(action: String, args: JSONObject): String? = when (action) {
        "tap" -> if (!args.has("x") || !args.has("y")) "缺少 x 或 y" else null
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

    /** 当前前台包名。敏感 App 保护要在每次触碰前查一眼，所以不能靠 dumpNodes（太慢）。 */
    fun currentPackage(): String = try {
        service()?.rootInActiveWindow?.packageName?.toString() ?: ""
    } catch (_: Throwable) {
        ""
    }

    /** 当前前台窗口标题（给用户看的"正在操作哪个界面"）。 */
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
            // 这四个不包 runOnMain：它们内部自己"主线程发起 + 工作线程等待"，
            // 再包一层会让主线程去等一个需要主线程完成的操作，直接死锁。
            "tap" -> tap(args.getInt("x"), args.getInt("y"))
            "swipe" -> swipe(
                args.getInt("x1"), args.getInt("y1"),
                args.getInt("x2"), args.getInt("y2"),
                args.optInt("ms", 320)
            )
            "key" -> runOnMain(timeoutMs) { key(args.optString("code", "KEYCODE_BACK")) }
            "input_text" -> runOnMain(timeoutMs) { inputText(args.optString("text", "")) }
            "ui_dump" -> {
                val d = dumpNodes()
                if (d.has("error")) StepResult(false, d, d.optString("error"), 0)
                else StepResult(true, d, null, 0)
            }
            // 等界面到位，而不是盲等固定毫秒。固定 wait 在慢机型上必然不够，
            // 在快机型上又白等；wait_until 兼作"最终状态断言"用。
            "wait_until" -> waitUntil(
                args.optString("text", ""),
                args.optString("id", ""),
                args.optLong("timeout_ms", 8000)
            )
            "tap_text" -> tapByMatcher(args.optString("text", ""), args.optInt("index", 0)) { n ->
                n.text.contains(args.optString("text", "")) ||
                        n.desc.contains(args.optString("text", ""))
            }
            "tap_id" -> tapByMatcher(args.optString("resource_id", ""), 0) { n ->
                n.id == args.optString("resource_id", "")
            }
            "screenshot" -> screenshot()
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
     * 主线程执行并返回值。给"必须主线程读界面"的操作（rootInActiveWindow / collectNodes）用。
     * 与 runOnMain 的区别：这里不构造 StepResult，因此可以在后续继续做需要等待的动作。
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

    private fun service(): AccessibilityService? = A11yService.instance

    private fun noService(): StepResult =
        StepResult(false, JSONObject(), "无障碍服务未启用，请在系统设置里开启豆包远控", 0)

    // ------------------------------------------------------------ 触控

    private fun tap(x: Int, y: Int): StepResult {
        val svc = service() ?: return noService()
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = dispatchAsync(svc, gesture, 1600)
        return StepResult(ok, JSONObject().put("x", x).put("y", y), if (ok) null else "gesture 未完成", 0)
    }

    private fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int): StepResult {
        val svc = service() ?: return noService()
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
     * 手势必须在主线程发起，但绝不能让主线程等它完成 ——
     * dispatchGesture 的完成回调也是投递到主线程的，主线程一 await 就把自己锁死（回调永远不来）。
     * 因此：主线程只负责"发出去"，等待发生在调用它的工作线程上。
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
        val svc = service() ?: return noService()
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
        val svc = service() ?: return noService()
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

        // 第二层：剪贴板 + 粘贴（应对不响应 SET_TEXT 的输入框）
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

            // 与 Python 端 trim_ui_xml 保持同一套过滤规则，避免两端语义漂移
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

    private fun dumpNodes(): JSONObject {
        val svc = service() ?: return JSONObject()
            .put("nodes", JSONArray()).put("count", 0).put("truncated", false)
            .put("error", "无障碍服务未启用")

        val snapshot = onMainValue<Pair<List<Node>, Boolean>>(8000) { collectNodes(svc) }
            ?: return JSONObject()
                .put("nodes", JSONArray()).put("count", 0).put("truncated", false)
                .put("error", "界面读取超时")
        val (nodes, truncated) = snapshot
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
        return tap(target.rect.centerX(), target.rect.centerY()).let {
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

    private fun screenshot(): StepResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return StepResult(false, JSONObject(), "截图需要 Android 11+（API 30）", 0)
        }
        val svc = service() ?: return noService()

        val latch = CountDownLatch(1)
        var b64: String? = null
        var failure: String? = null

        val callback = object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                try {
                    val bmp = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                    val baos = ByteArrayOutputStream()
                    bmp?.compress(Bitmap.CompressFormat.JPEG, 85, baos)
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

        // 发起在主线程，等待在调用线程（execute 已不再把 screenshot 包进 runOnMain）
        main.post {
            svc.takeScreenshot(Display.DEFAULT_DISPLAY, { r -> r.run() }, callback)
        }
        latch.await(3000, TimeUnit.MILLISECONDS)

        val data = b64
        return if (data != null) {
            StepResult(
                true,
                JSONObject().put("screenshot_b64", data).put("format", "jpeg"),
                null, 0
            )
        } else {
            StepResult(false, JSONObject(), failure ?: "截图超时", 0)
        }
    }
}
