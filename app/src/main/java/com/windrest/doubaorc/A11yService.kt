package com.windrest.doubaorc

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 无障碍服务本身只持有实例和两个浮层，动作全部在 [A11yExecutor]。
 * 系统会随时断开重连，这里逻辑越少，越不容易留下半截状态。
 */
class A11yService : AccessibilityService() {

    /** 落点光标；设置里关闭时不创建。 */
    internal var cursor: CursorOverlay? = null
        private set

    /** 顶部状态浮窗，与光标独立开关。 */
    internal var progress: ProgressOverlay? = null
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (Config.cursorEnabled(this)) {
            cursor = CursorOverlay(this).also { it.setEnabled(true) }
        }
        if (Config.floatProgress(this)) {
            progress = ProgressOverlay(this).also { it.setEnabled(true) }
        }
    }

    fun applyProgressSetting(on: Boolean) {
        if (on) {
            progress = progress ?: ProgressOverlay(this)
            progress?.setEnabled(true)
        } else {
            progress?.destroy()
            progress = null
        }
        Config.setFloatProgress(this, on)
    }

    /** 设置改动即时生效，不必等服务重连。 */
    fun applyCursorSetting(on: Boolean) {
        if (on) {
            cursor = cursor ?: CursorOverlay(this)
            cursor?.setEnabled(true)
        } else {
            cursor?.destroy()
            cursor = null
        }
        Config.setCursorEnabled(this, on)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 不收事件流：按需 ui_dump 比持续回调更可控，也不会被事件洪水拖慢
    }

    override fun onInterrupt() {}

    /**
     * 往当前界面里第一个可编辑控件写一段字。
     *
     * 只给引导页用：把提示词直接填进豆包的输入框，省掉用户复制→切应用→长按→粘贴。
     * 找不到输入框就返回 false，由调用方退回"已复制，请自己粘贴"。
     */
    fun fillActiveEditor(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val editor = findEditable(root, 0) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return editor.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /** 按文字或描述点一下，用于点输入框、点发送。 */
    fun clickByLabel(vararg labels: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val node = findClickableByLabel(root, labels, 0) ?: return false
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun findEditable(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 24) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findEditable(child, depth + 1)?.let { return it }
        }
        return null
    }

    private fun findClickableByLabel(
        node: AccessibilityNodeInfo,
        labels: Array<out String>,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (depth > 24) return null
        val text = (node.text?.toString() ?: "") + (node.contentDescription?.toString() ?: "")
        if (text.isNotEmpty() && labels.any { text.contains(it) } &&
            (node.isClickable || node.isVisibleToUser)
        ) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findClickableByLabel(child, labels, depth + 1)?.let { return it }
        }
        return null
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        cursor?.destroy()
        cursor = null
        progress?.destroy()
        progress = null
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cursor?.destroy()
        cursor = null
        progress?.destroy()
        progress = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var instance: A11yService? = null
            private set
    }
}
