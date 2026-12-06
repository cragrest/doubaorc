package com.windrest.doubaorc

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.io.File

/**
 * 引导第 3 步的脚本：按人的顺序一步步点过去。
 *
 * 打开豆包 → 新建对话 → 切工作任务 → 点输入框 → 填入 → 发送。
 * 每一步都走手势并画落点，用户看得见手指落在哪；入口不在眼前就滑一下再看。
 * 找不到就停下来说清卡在哪，并把当前界面元素导出来——猜着点下去只会更糟。
 */
object OnboardRun {

    const val PKG = "com.larus.nova"

    /**
     * 下面这些措辞与 id 都是从真机上读出来的，不是猜的。
     *
     * 0.2.4 及以前的脚本按「工作任务」找模式，实测这台手机的豆包首页根本没有这四个字：
     * 新建对话页上是两张模式卡，一张写着「工作」，点进去欢迎语才变成「今天有什么工作要处理？」。
     */
    private val NEW_CHAT = arrayOf("创建新对话", "新建对话", "新对话", "新聊天", "新建会话")
    private val WORK_MODE = arrayOf("工作", "工作任务", "工作模式", "办公")
    private val SEND = arrayOf("发送", "Send")
    /** 默认模式的欢迎语，切到工作模式后就没了，用它判断切换到底有没有生效。 */
    private const val WELCOME_DEFAULT = "有什么我能帮你的吗"
    private const val WELCOME_WORK = "工作"

    /**
     * 在后台线程跑完整条脚本。
     *
     * @param step 每步开始时回调，用于把当前动作显示出来。
     * @param done 结束时回调一次，成功失败都从这里出。
     */
    fun run(ctx: Context, text: String, step: (String) -> Unit, done: (String) -> Unit) {
        val app = ctx.applicationContext
        Thread {
            val exec = A11yExecutor(app)
            try { script(app, exec, text, step, done) }
            catch (t: Throwable) { done(fail(app, "流程", "异常：${t.message ?: t.javaClass.simpleName}")) }
        }.start()
    }

    private fun script(
        ctx: Context,
        exec: A11yExecutor,
        text: String,
        step: (String) -> Unit,
        done: (String) -> Unit
    ) {
        val launch = ctx.packageManager.getLaunchIntentForPackage(PKG)
        if (launch == null) {
            done("没找到豆包，提示词已复制，手动粘贴即可")
            return
        }

        step("打开豆包")
        ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        if (!await(exec, 12_000)) {
            done(fail(ctx, "打开豆包", "十二秒没等到它到前台"))
            return
        }
        pause(600)

        step("新建对话")
        // 有些版本进来就是新会话，没有"新建"可点；输入框在就算过
        if (!tapOrReveal(exec, NEW_CHAT) && !exec.hasEditor()) {
            done(fail(ctx, "新建对话", "没找到新建入口，也没有输入框"))
            return
        }
        pause(700)

        step("切到工作模式")
        // 模式卡是精确文字「工作」：同一屏欢迎语里也有这两个字，包含匹配会点偏
        if (!tapOrRevealExact(exec, WORK_MODE)) {
            done(fail(ctx, "切到工作模式", "没找到「工作」模式卡"))
            return
        }
        // 切换有没有生效以欢迎语为准：默认样式点下去不改字，说明刚才那一下点空了
        if (!waitWelcome(exec, 2500)) {
            done(fail(ctx, "切到工作模式", "点了「工作」，欢迎语没有变化"))
            return
        }
        pause(500)

        step("点输入框")
        if (!exec.tapEditor()) {
            done(fail(ctx, "点输入框", "页面上没有可编辑的框"))
            return
        }
        pause(450)

        step("填入提示词")
        if (!exec.setFocusText(text)) {
            done(fail(ctx, "填入提示词", "输入框不接受写入"))
            return
        }
        pause(450)

        step("发送")
        if (!tapOrRevealExact(exec, SEND)) {
            done(fail(ctx, "发送", "没找到发送按钮"))
            return
        }
        // 输入框清空 + 消息列表里出现这段话的开头，才算真的发出去了
        val echo = text.trim().lineSequence().firstOrNull { it.isNotBlank() }?.take(10).orEmpty()
        pause(1200)
        if (!(echo.isEmpty() || exec.hasText(echo))) {
            done(fail(ctx, "发送", "点了发送，但消息里没看到这段话"))
            return
        }

        // 发完就回到自己，别把用户扔在豆包那边干等：绑定消息是从通道回来的，不是屏幕上等出来的
        step("切回豆包远控，等它回话")
        returnToApp(ctx)
        val bound = waitBound(ctx, 120_000)
        done(
            if (bound) "收到回话，已绑定，进入第 4 步"
            else "没等到回话。检查豆包是否把它当成需要工具才能做的事，或通道是否被限流"
        )
    }

    /** 脚本做完事不该把人留在别人的界面里 */
    private fun returnToApp(ctx: Context) {
        runCatching {
            val i = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: return
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            ctx.startActivity(i)
        }
    }

    /**
     * 等首条消息把自己绑上。
     *
     * 判据是 bound_once——由 BridgeService 在收到第一条能解开的消息时写入，
     * 而不是"连接成功"。用户在这一步要的是"豆包真的能对我下指令了"。
     */
    private fun waitBound(ctx: Context, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE)
                    .getBoolean("bound_once", false)
            ) return true
            pause(500)
        }
        return false
    }

    /** 等目标包到前台；无障碍读到的是当前活动窗口的包名。 */
    private fun await(exec: A11yExecutor, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (exec.currentPackage() == PKG) return true
            pause(300)
        }
        return false
    }

    /**
     * 先直接点；点不到就往下滑一屏再找一次。
     * 只滑一次：多次滑动会把界面带离原位，失败原因就更难读了。
     */
    private fun tapOrReveal(exec: A11yExecutor, labels: Array<String>): Boolean {
        if (exec.tapLabel(*labels) != null) return true
        pause(300)
        exec.swipeRatio(720, 430)
        pause(700)
        return exec.tapLabel(*labels) != null
    }

    /** 只认整串相等：模式卡是「工作」，同一屏欢迎语里也有这两个字 */
    private fun tapOrRevealExact(exec: A11yExecutor, labels: Array<String>): Boolean {
        if (exec.tapLabelExact(*labels) != null) return true
        pause(300)
        exec.swipeRatio(720, 430)
        pause(700)
        return exec.tapLabelExact(*labels) != null
    }

    /**
     * 等欢迎语从默认样式换成工作样式。
     *
     * 豆包切模式是整页重绘，没有回调可听；只能轮询文字。默认欢迎语消失即可认为切过去了，
     * 不写死工作模式下的那句，免得它哪天改文案又误判。
     */
    private fun waitWelcome(exec: A11yExecutor, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (!exec.hasText(WELCOME_DEFAULT) && exec.hasText(WELCOME_WORK)) return true
            pause(250)
        }
        return !exec.hasText(WELCOME_DEFAULT)
    }

    /**
     * 失败时把界面元素导出来：写进缓存目录一份，再复制到剪贴板。
     * 用户把这段贴给豆包，就能照着改脚本里的措辞，不必截图猜。
     */
    private fun fail(ctx: Context, at: String, why: String): String {
        val dump = runCatching { A11yExecutor(ctx).probe() }.getOrDefault("")
        if (dump.isNotEmpty()) {
            runCatching { File(ctx.cacheDir, "onboard-probe.txt").writeText(dump) }
            Handler(Looper.getMainLooper()).post {
                runCatching {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("界面元素", dump))
                }
            }
        }
        return "卡在「$at」：$why。界面元素已复制，贴给豆包就能改"
    }

    private fun pause(ms: Long) = runCatching { Thread.sleep(ms) }
}
