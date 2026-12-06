package com.windrest.doubaorc

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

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
