package com.windrest.doubaorc

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * 无障碍服务只做两件事：持有实例、被别人取用。
 * 所有真正的动作在 [A11yExecutor] 里，保持这个类尽量薄 ——
 * 系统随时可能杀掉/重连服务，逻辑越少越不容易出中间状态。
 */
class A11yService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 不使用事件流：轮询式 ui_dump 比事件回调更可控，也不会被事件洪水拖慢
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var instance: A11yService? = null
            private set
    }
}
