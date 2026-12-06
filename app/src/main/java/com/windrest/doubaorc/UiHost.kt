package com.windrest.doubaorc

import android.content.SharedPreferences
import android.widget.TextView

/**
 * 页面与 Activity 之间的唯一接口。
 *
 * 存在的目的是让页面能被单独渲染：把打开系统设置、写剪贴板这类必须由 Activity 完成的事
 * 抽到接口后面，就能在没有设备的环境里换一个假宿主，把真实布局交给 layoutlib 渲出来。
 * 副作用是页面无法再直接调用任意 Activity 能力，依赖关系全部落在这里。
 */
interface UiHost {
    val ui: Ui

    fun prefs(): SharedPreferences

    // ---- 导航
    fun goHome()
    fun openSettings()

    // ---- 跳系统设置页
    fun openA11ySettings()
    fun openBatterySettings()
    fun openAppDetail()
    fun openRepo()

    // ---- 服务
    fun toggleBridge()
    fun stopAll()
    fun requestShizuku()
    fun requestRoot()
    fun toggleDisplay(on: Boolean)
    fun selfTest(out: TextView)

    /** 全局动作：home / recents / notifications / back。 */
    fun quickKey(code: String)

    /** 切换暂停，返回切换后的状态。 */
    fun togglePause(): Boolean

    fun copyPlain(text: String)

    /** 新建场景：输入框由 Activity 弹，页面不持有 Dialog。 */
    fun newPreset()

    // ---- 通道
    /** 打开扫一扫，扫到的通道由 Activity 写回配置。 */
    fun openScan()

    /** 引导用：按脚本把提示词送进豆包（开应用、新建对话、切工作模式、填词、发送）。 */
    fun autoSendPrompt()

    /** 把当前界面元素导出来，界面改版时用来改脚本措辞。 */
    fun probeUi()

    /** 无线调试：发一条带输入框的通知，并把用户带到开发者选项。 */
    fun openAdbGuide()
    fun genChannel()
    fun useChannel()
    fun applyChannelPaste(raw: String)
    fun channelText(): String

    // ---- 复制
    fun copyChannel()
    fun copyDeviceId()
    fun copyInstallPrompt()
    fun copyConnectPrompt()
    fun setupAndCopyPrompt()

    // ---- 模式与之一切
    fun setExecMode(mode: String)
    fun execMode(): String

    // ---- 只读事实
    fun deviceId(): String
    fun versionName(): String
    fun batteryLabel(): String

    // ---- 执行时可看见的东西
    fun setCursor(on: Boolean)
    fun setFloatProgress(on: Boolean)

    fun finishOnboard(mode: String)

    /** 轻提示。渲染时是空实现。 */
    fun note(text: String)
}
