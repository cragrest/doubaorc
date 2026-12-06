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

    /** 新建对话可能的措辞，不同版本换过好几轮。 */
    private val NEW_CHAT = arrayOf("新对话", "新建对话", "新聊天", "新建会话", "发起新对话")
    private val WORK_MODE = arrayOf("工作任务", "工作模式", "办公")
    private val SEND = arrayOf("发送", "Send")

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

        step("切到工作任务")
        if (!tapOrReveal(exec, WORK_MODE)) {
            done(fail(ctx, "切到工作任务", "没找到工作任务或工作模式"))
            return
        }
        pause(700)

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
        if (!tapOrReveal(exec, SEND)) {
            done(fail(ctx, "发送", "没找到发送按钮"))
            return
        }
        done("已发送，等它回第一条；收到就是绑定完成")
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
