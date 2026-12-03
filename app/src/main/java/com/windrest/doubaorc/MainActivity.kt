package com.windrest.doubaorc

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.util.UUID

/**
 * 界面。
 *
 * 三条原则，都是被"打开太乱"这件事推着定下来的：
 *   1. 首屏只回答一个问题：现在能不能用。其余全进设置。
 *   2. 首启先选模式，选完直接可用，不再让他填任何东西。
 *   3. 主页不滚动，一屏放得下才算"打开就知道怎么用"。
 */
class MainActivity : Activity() {

    private val bg = 0xFFF7F8FA.toInt()
    private val cardColor = 0xFFFFFFFF.toInt()
    private val ink = 0xFF111827.toInt()
    private val subColor = 0xFF6B7280.toInt()
    private val prim = 0xFF4C6FFF.toInt()
    private val okColor = 0xFF12B76A.toInt()
    private val warnColor = 0xFFF79009.toInt()
    private val danger = 0xFFB3261E.toInt()

    private val ticker = Handler(Looper.getMainLooper())

    private lateinit var root: FrameLayout
    private lateinit var home: LinearLayout
    private lateinit var onboard: LinearLayout
    private lateinit var settingsView: LinearLayout

    // 主页
    private lateinit var dot: View
    private lateinit var statusTitle: TextView
    private lateinit var statusSub: TextView
    private lateinit var modeChip: TextView
    private lateinit var deviceLine: TextView
    private lateinit var switchOn: Switch
    private lateinit var hintCard: LinearLayout
    private lateinit var hintTitle: TextView
    private lateinit var hintSub: TextView
    private lateinit var lastCard: LinearLayout
    private lateinit var lastGoalView: TextView
    private lateinit var lastMetaView: TextView

    // 设置
    private lateinit var a11yRow: LinearLayout
    private lateinit var batteryRow: LinearLayout
    private lateinit var bootRow: LinearLayout
    private lateinit var channelView: TextView
    private lateinit var modeA11yMark: View
    private lateinit var modeRootMark: View
    private lateinit var rootWarn: TextView
    private lateinit var channelInput: EditText
    private lateinit var selfTestView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        if (Build.VERSION.SDK_INT >= 23) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        root = FrameLayout(this).apply { setBackgroundColor(bg) }
        setContentView(root)

        onboard = buildOnboard().also { root.addView(it) }
        home = buildHome().also { root.addView(it) }
        settingsView = buildSettings().also { root.addView(it) }

        val first = !prefs().getBoolean("onboarded", false)
        showPage(if (first) PAGE_ONBOARD else PAGE_HOME)
        requestNotifPermission()
        if (savedInstanceState == null) handleDeepLink(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    override fun onResume() {
        super.onResume()
        ticker.removeCallbacksAndMessages(null)
        tick()
    }

    override fun onPause() {
        super.onPause()
        ticker.removeCallbacksAndMessages(null)
    }

    private fun tick() {
        refresh()
        ticker.postDelayed({ tick() }, 900)
    }

    // ============================================================ 骨架

    private fun showPage(page: Int) {
        onboard.visibility = if (page == PAGE_ONBOARD) View.VISIBLE else View.GONE
        home.visibility = if (page == PAGE_HOME) View.VISIBLE else View.GONE
        settingsView.visibility = if (page == PAGE_SETTINGS) View.VISIBLE else View.GONE
        refresh()
    }

    private fun page(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(16), dp(20), dp(16))
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    private fun headerTitle(t: String, size: Float): TextView = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(ink)
        setTypeface(typeface, Typeface.BOLD)
    }

    // ============================================================ 引导

    private fun buildOnboard(): LinearLayout {
        val p = page()
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(headerTitle("豆包远控", 24f),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(this).apply {
            text = "跳过"
            textSize = 15f
            setTextColor(prim)
            setPadding(dp(12), dp(8), dp(2), dp(8))
            setOnClickListener { finishOnboard(MODE_A11Y) }
        })
        p.addView(head)
        p.addView(TextView(this).apply {
            text = "让豆包办公的任务模式，直接操作这台手机"
            textSize = 13f
            setTextColor(subColor)
            setPadding(0, dp(4), 0, dp(20))
        })

        val cards = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        cards.addView(modeCard("免 Root", "现在就能用",
            listOf("装好即用，不用电脑", "屏幕归 AI，完成后归还", "你随时能暂停"),
            prim, 0xFFEDF1FF.toInt()) { finishOnboard(MODE_A11Y) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
        cards.addView(modeCard("Root", "手机照常用",
            listOf("AI 在副屏里操作", "主屏你照常刷", "需 root 或 Shizuku"),
            okColor, 0xFFE7F7EF.toInt()) { finishOnboard(MODE_ROOT) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        p.addView(cards)

        p.addView(cardBlock().apply {
            addView(TextView(this@MainActivity).apply {
                text = "它自己不会动"
                textSize = 14.5f
                setTextColor(ink)
                setTypeface(typeface, Typeface.BOLD)
            })
            addView(TextView(this@MainActivity).apply {
                text = "要它做事，你先在豆包办公里说一句，它才照着做。\n不接豆包，它就是一个安静的开关。"
                textSize = 13f
                setTextColor(0xFF464C5C.toInt())
                setPadding(0, dp(8), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        })

        p.addView(Space(this), LinearLayout.LayoutParams(1, 0, 1f))
        p.addView(TextView(this).apply {
            text = "选完随时能在设置里改，不用现在纠结。"
            textSize = 11.5f
            setTextColor(0xFF9AA0AC.toInt())
        })
        return p
    }

    private fun modeCard(
        title: String, tagline: String, lines: List<String>,
        accent: Int, tint: Int, onClick: () -> Unit
    ): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rr(cardColor, 20)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            isClickable = true
            setOnClickListener { onClick() }
        }
        box.addView(TextView(this).apply {
            text = title
            textSize = 17.5f
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
        })
        box.addView(TextView(this).apply {
            text = tagline
            textSize = 12.5f
            setTextColor(accent)
            setPadding(0, dp(2), 0, dp(12))
        })
        lines.forEach {
            box.addView(TextView(this).apply {
                text = "·  $it"
                textSize = 12.8f
                setTextColor(0xFF5A6072.toInt())
                setPadding(0, dp(5), 0, 0)
            })
        }
        box.addView(TextView(this).apply {
            text = "选这个"
            textSize = 13.5f
            setTextColor(accent)
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            background = rr(tint, 12)
            setPadding(0, dp(10), 0, dp(10))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        return box
    }

    private fun finishOnboard(mode: String) {
        prefs().edit()
            .putBoolean("onboarded", true)
            .putString("exec_mode", mode)
            .apply()
        if (mode == MODE_ROOT) toast("Root 模式还在打磨，先用无障碍跑起来")
        // 选完直接可用：已有通道就顺手把服务拉起来，没有就只等用户去设置里配对
        if (Config.ntfyTopic(this).isNotEmpty() && A11yService.instance != null) startBridge()
        showPage(PAGE_HOME)
    }

    // ============================================================ 主页

    private fun buildHome(): LinearLayout {
        val p = page()

        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(headerTitle("豆包远控", 22f),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(this).apply {
            text = "设置"
            textSize = 14f
            setTextColor(prim)
            setPadding(dp(12), dp(8), dp(2), dp(8))
            setOnClickListener { showPage(PAGE_SETTINGS) }
        })
        p.addView(head)

        val status = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rr(0xFFEFF4FF.toInt(), 22)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dot = View(this).apply { background = rr(0xFFBFC7D5.toInt(), 99) }
        row1.addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(10) })
        statusTitle = TextView(this).apply {
            text = "未就绪"
            textSize = 21f
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
        }
        row1.addView(statusTitle)
        status.addView(row1)
        statusSub = TextView(this).apply {
            text = ""
            textSize = 13.5f
            setTextColor(0xFF58627A.toInt())
            setPadding(0, dp(6), 0, 0)
        }
        status.addView(statusSub)
        modeChip = TextView(this).apply {
            textSize = 12f
            setTextColor(prim)
            background = rr(0xFFDCE5FF.toInt(), 10)
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        status.addView(modeChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        deviceLine = TextView(this).apply {
            textSize = 11.5f
            setTextColor(0xFF7C8698.toInt())
            setPadding(0, dp(12), 0, 0)
            setOnClickListener { copyToClipboard(deviceId()); toast("设备 ID 已复制") }
        }
        status.addView(deviceLine)
        p.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })

        val sw = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rr(cardColor, 20)
            setPadding(dp(18), dp(16), dp(14), dp(16))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = "允许 AI 操作"
            textSize = 17f
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
        })
        col.addView(TextView(this).apply {
            text = "关掉后手机完全不受控制"
            textSize = 12.5f
            setTextColor(subColor)
            setPadding(0, dp(3), 0, 0)
        })
        sw.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        switchOn = Switch(this).apply {
            setOnClickListener { toggle() }
        }
        sw.addView(switchOn)
        p.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

        hintCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rr(0xFFFFF8EB.toInt(), 20)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            isClickable = true
            setOnClickListener { openA11ySettings() }
        }
        hintTitle = TextView(this).apply {
            text = "还差一步：开启无障碍"
            textSize = 14.5f
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
        }
        hintCard.addView(hintTitle)
        hintSub = TextView(this).apply {
            text = "开启后 AI 才能看到界面、点按钮"
            textSize = 12.5f
            setTextColor(0xFF8A6A2A.toInt())
            setPadding(0, dp(3), 0, 0)
        }
        hintCard.addView(hintSub)
        p.addView(hintCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

        lastCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rr(cardColor, 20)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            visibility = View.GONE
        }
        lastCard.addView(TextView(this).apply {
            text = "最近一次"
            textSize = 11.5f
            setTextColor(0xFF9AA0AC.toInt())
        })
        lastGoalView = TextView(this).apply {
            textSize = 15f
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(4), 0, 0)
        }
        lastCard.addView(lastGoalView)
        lastMetaView = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFF5FA97E.toInt())
            setPadding(0, dp(4), 0, 0)
        }
        lastCard.addView(lastMetaView)
        p.addView(lastCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

        p.addView(Space(this), LinearLayout.LayoutParams(1, 0, 1f))

        p.addView(TextView(this).apply {
            text = "豆包远控只做执行，不做决策；每个动作都来自你在豆包里的指令。\n界面内容只经过你自己配置的通道，不发给第三方。"
            textSize = 11.5f
            setTextColor(0xFF9AA0AC.toInt())
            setLineSpacing(dp(3).toFloat(), 1f)
        })
        return p
    }

    // ============================================================ 设置

    private fun buildSettings(): LinearLayout {
        val p = page()
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(this).apply {
            text = "返回"
            textSize = 14f
            setTextColor(prim)
            setPadding(0, dp(8), dp(14), dp(8))
            setOnClickListener { showPage(PAGE_HOME) }
        })
        head.addView(headerTitle("设置", 18f))
        p.addView(head)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(24))
        }
        scroll.addView(body)
        p.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        body.addView(section("执行模式"))
        val modeCardView = cardBlock()
        modeA11yMark = mark()
        modeRootMark = mark()
        modeCardView.addView(modeRow("免 Root · 无障碍", "装好即用，独占屏幕", modeA11yMark) { setExecMode(MODE_A11Y) })
        modeCardView.addView(modeRow("Root · 平行空间", "副屏干活，主屏照常用", modeRootMark) { setExecMode(MODE_ROOT) })
        rootWarn = TextView(this).apply {
            text = "Root 模式需要设备已 root 或装 Shizuku；当前版本尚未启用，选中后仍用无障碍执行。"
            textSize = 11.5f
            setTextColor(0xFFB07A20.toInt())
            setPadding(dp(2), dp(10), dp(2), 0)
            visibility = View.GONE
        }
        modeCardView.addView(rootWarn)
        body.addView(modeCardView)

        body.addView(section("操作可见性"))
        val visCard = cardBlock()
        visCard.addView(toggleRow("显示悬浮进度条", "执行时在角落显示当前步骤",
            Switch(this).apply {
                isChecked = prefs().getBoolean("float_progress", true)
                setOnCheckedChangeListener { _, v -> prefs().edit().putBoolean("float_progress", v).apply() }
            }))
        visCard.addView(toggleRow("每步轻微震动", "点按落地时震一下，便于察觉",
            Switch(this).apply {
                isChecked = prefs().getBoolean("vibrate_each", false)
                setOnCheckedChangeListener { _, v -> prefs().edit().putBoolean("vibrate_each", v).apply() }
            }))
        body.addView(visCard)

        body.addView(section("服务保活"))
        val keepCard = cardBlock()
        a11yRow = linkRow("无障碍服务", "检查")
        batteryRow = linkRow("电池优化", "去设置")
        bootRow = linkRow("开机自启", "去设置")
        a11yRow.setOnClickListener { openA11ySettings() }
        batteryRow.setOnClickListener { openBatterySettings() }
        bootRow.setOnClickListener { openAppDetail() }
        keepCard.addView(a11yRow)
        keepCard.addView(batteryRow)
        keepCard.addView(bootRow)
        body.addView(keepCard)

        body.addView(section("连接通道"))
        val chCard = cardBlock()
        channelView = TextView(this).apply {
            textSize = 12.5f
            setTextColor(0xFF2B3244.toInt())
            setTextIsSelectable(true)
            background = rr(0xFFF3F5F9.toInt(), 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener {
                val t = channelText()
                if (t.isNotEmpty()) {
                    copyToClipboard(t)
                    toast("通道数据已复制")
                }
            }
        }
        chCard.addView(channelView)
        val chRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chRow.addView(smallBtn("生成新通道") { genChannel() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
        chRow.addView(smallBtn("用这个连接") { useChannel() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        chCard.addView(chRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        channelInput = EditText(this).apply {
            hint = "粘贴通道数据：ntfy.sh/topic#key 或 JSON"
            textSize = 13f
            minLines = 2
            setSingleLine(false)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = rr(0xFFF3F5F9.toInt(), 10)
        }
        chCard.addView(channelInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        chCard.addView(smallBtn("解析并填入") { applyChannelPaste() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        body.addView(chCard)

        body.addView(section("自检"))
        val testCard = cardBlock()
        testCard.addView(TextView(this).apply {
            text = "读一次当前屏幕，确认无障碍真的在工作。"
            textSize = 12.5f
            setTextColor(subColor)
        })
        testCard.addView(smallBtn("跑一次自检") { selfTest() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        selfTestView = TextView(this).apply {
            text = "尚未自检"
            textSize = 12f
            setTextColor(0xFF5A6072.toInt())
            setPadding(0, dp(10), 0, 0)
        }
        testCard.addView(selfTestView)
        body.addView(testCard)

        body.addView(section("关于"))
        val about = cardBlock()
        about.addView(plainRow("设备 ID", deviceId()))
        about.addView(plainRow("版本", "0.1.0 · MIT"))
        about.addView(linkRow("复制通道数据给 AI", "复制").apply {
            setOnClickListener {
                val t = channelText()
                if (t.isEmpty()) toast("还没有通道") else {
                    copyToClipboard(t)
                    toast("已复制，粘给 AI 就能配对")
                }
            }
        })
        body.addView(about)
        return p
    }

    // ============================================================ 状态刷新

    private fun refresh() {
        val a11yOn = A11yService.instance != null
        val running = prefs().getBoolean("service_running", false)
        val connected = BridgeService.connected
        val busy = BridgeService.busy
        val mode = execMode()

        val (title, color) = when {
            !a11yOn -> "缺无障碍权限" to danger
            busy -> "AI 正在操作" to warnColor
            connected -> "已就绪" to okColor
            running -> "正在连接…" to warnColor
            else -> "未启动" to 0xFF8A93A5.toInt()
        }
        statusTitle.text = title
        dot.background = rr(color, 99)

        statusSub.text = when {
            !a11yOn -> "去开启无障碍，AI 才能看到并点击界面"
            busy -> BridgeService.lastStatus
            connected -> "AI 现在可以操作这台手机"
            running -> "正在连通道，稍等"
            else -> "打开开关就能接任务"
        }
        modeChip.text = if (mode == MODE_ROOT) "Root · 平行空间（未启用）" else "免 Root · 无障碍"
        deviceLine.text = "设备 ${deviceId()} · 点按复制"

        switchOn.isChecked = running
        switchOn.isEnabled = a11yOn || !running
        hintCard.visibility = if (a11yOn) View.GONE else View.VISIBLE

        val ok = BridgeService.lastOk
        val goal = BridgeService.lastGoal
        if (goal.isNotEmpty() && ok != null && !busy) {
            lastCard.visibility = View.VISIBLE
            lastGoalView.text = goal.take(30)
            val steps = BridgeService.lastSteps
            val ago = (System.currentTimeMillis() - BridgeService.lastFinishedAt) / 1000
            lastMetaView.text = if (ok) {
                val whenText = when {
                    ago < 60 -> "${ago} 秒前"
                    ago < 3600 -> "${ago / 60} 分钟前"
                    else -> "${ago / 3600} 小时前"
                }
                "成功 · $steps 步 · $whenText"
            } else "失败 · 已停下，等你处理"
            lastMetaView.setTextColor(if (ok) 0xFF5FA97E.toInt() else danger)
        } else {
            lastCard.visibility = View.GONE
        }

        // 设置页：这几行是动态文案，刷新时重建
        modeA11yMark.visibility = if (mode == MODE_ROOT) View.INVISIBLE else View.VISIBLE
        modeRootMark.visibility = if (mode == MODE_ROOT) View.VISIBLE else View.INVISIBLE
        rootWarn.visibility = if (mode == MODE_ROOT) View.VISIBLE else View.GONE
        fillRow(a11yRow, "无障碍服务", if (a11yOn) "已开启" else "未开启")
        fillRow(batteryRow, "电池优化", batteryLabel())
        fillRow(bootRow, "开机自启", if (Config.autostart(this)) "已允许" else "未允许")
        channelView.text = channelText().ifEmpty { "还没有通道，点「生成新通道」" }
    }

    // ============================================================ 交互

    private fun toggle() {
        if (A11yService.instance == null) {
            toast("还没开无障碍")
            openA11ySettings()
            return
        }
        if (prefs().getBoolean("service_running", false)) {
            startService(Intent(this, BridgeService::class.java).setAction(BridgeService.ACTION_STOP))
            toast("已停止")
            ticker.postDelayed({ refresh() }, 500)
            return
        }
        if (Config.ntfyTopic(this).isEmpty()) {
            toast("先去设置里生成通道")
            showPage(PAGE_SETTINGS)
            return
        }
        startBridge()
        toast("已启动，正在连通道")
        ticker.postDelayed({ refresh() }, 800)
    }

    private fun startBridge() {
        val svc = Intent(this, BridgeService::class.java).setAction(BridgeService.ACTION_START)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc) else startService(svc)
    }

    private fun genChannel() {
        val topic = "rc" + UUID.randomUUID().toString().replace("-", "").take(14)
        val key = UUID.randomUUID().toString().replace("-", "")
        Config.saveNtfy(this, Config.DEFAULT_SERVER, topic, key)
        refresh()
        toast("通道已生成，右上方复制给 AI")
    }

    private fun useChannel() {
        if (Config.ntfyTopic(this).isEmpty()) {
            toast("还没有通道")
            return
        }
        startBridge()
        toast("正在用这个通道连")
        ticker.postDelayed({ refresh() }, 800)
    }

    private fun applyChannelPaste() {
        val parsed = parseChannel(channelInput.text.toString())
        if (parsed == null) {
            toast("没认出通道数据，需要 ntfy.sh/topic#key 或 JSON")
            return
        }
        Config.saveNtfy(this, parsed[0], parsed[1], parsed[2])
        channelInput.setText("")
        refresh()
        toast("已填入，点「用这个连接」")
    }

    /** 支持 ntfy.sh/topic#key、https://ntfy.sh/topic#key、{"server","topic","key"}。 */
    private fun parseChannel(raw: String): Array<String>? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        if (s.startsWith("{")) {
            return try {
                val o = JSONObject(s)
                val topic = o.optString("topic")
                if (topic.isEmpty()) null
                else arrayOf(o.optString("server", Config.DEFAULT_SERVER), topic, o.optString("key"))
            } catch (_: Throwable) {
                null
            }
        }
        val hash = s.indexOf('#')
        if (hash <= 0) return null
        val left = s.substring(0, hash)
        val key = s.substring(hash + 1).trim()
        if (key.isEmpty()) return null
        val slash = left.indexOf('/')
        val hasHost = left.contains("/")
        val server = if (slash > 0) {
            val host = left.substring(0, slash)
            if (host.startsWith("http")) host else "https://$host"
        } else Config.DEFAULT_SERVER
        val topic = if (hasHost) left.substring(left.lastIndexOf('/') + 1) else left
        if (topic.isEmpty()) return null
        return arrayOf(server, topic, key)
    }

    private fun channelText(): String {
        val topic = Config.ntfyTopic(this)
        if (topic.isEmpty()) return ""
        val host = Config.ntfyServer(this).removePrefix("https://").removePrefix("http://")
        return "$host/$topic#${Config.ntfyKey(this)}"
    }

    private fun setExecMode(mode: String) {
        prefs().edit().putString("exec_mode", mode).apply()
        refresh()
        if (mode == MODE_ROOT) toast("Root 模式尚未启用，先用无障碍")
    }

    private fun execMode(): String = prefs().getString("exec_mode", MODE_A11Y) ?: MODE_A11Y

    private fun deviceId(): String {
        var id = prefs().getString("device_id", "") ?: ""
        if (id.isEmpty()) {
            id = "android-" + UUID.randomUUID().toString().replace("-", "").take(8)
            prefs().edit().putString("device_id", id).apply()
        }
        return id
    }

    private fun handleDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "doubaorc") return
        val topic = data.getQueryParameter("topic") ?: return
        val key = data.getQueryParameter("key") ?: ""
        val server = data.getQueryParameter("server") ?: Config.DEFAULT_SERVER
        Config.saveNtfy(this, server, topic, key)
        if (data.getQueryParameter("auto") in listOf("1", "true")) startBridge()
        showPage(PAGE_HOME)
    }

    private fun selfTest() {
        val svc = A11yService.instance
        if (svc == null) {
            selfTestView.text = "无障碍没开，读不到屏幕"
            selfTestView.setTextColor(danger)
            return
        }
        try {
            val win = svc.rootInActiveWindow
            if (win == null) {
                selfTestView.text = "读不到当前窗口，回桌面再试一次"
                selfTestView.setTextColor(danger)
                return
            }
            var count = 0
            fun walk(n: AccessibilityNodeInfo?) {
                if (n == null || count > 400) return
                count++
                for (i in 0 until n.childCount) walk(n.getChild(i))
            }
            walk(win)
            val pkg = win.packageName?.toString() ?: "未知"
            selfTestView.text = "成功：读到 $count 个控件 · 当前 $pkg"
            selfTestView.setTextColor(0xFF2E8B57.toInt())
        } catch (t: Throwable) {
            selfTestView.text = "失败：" + (t.message ?: t.javaClass.simpleName)
            selfTestView.setTextColor(danger)
        }
    }

    // ============================================================ 跳转

    private fun openA11ySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Throwable) {
            toast("请到系统设置里手动开启无障碍")
        }
    }

    private fun openBatterySettings() {
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Throwable) {
            openAppDetail()
        }
    }

    private fun openAppDetail() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (_: Throwable) {
            toast("打不开应用详情页")
        }
    }

    private fun batteryLabel(): String = try {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) "未限制" else "未设置"
    } catch (_: Throwable) {
        "未知"
    }

    private fun requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
                }
            } catch (_: Throwable) {
            }
        }
    }

    // ============================================================ 小部件

    private fun cardBlock(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rr(cardColor, 20)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) }
    }

    private fun section(t: String): TextView = TextView(this).apply {
        text = t
        textSize = 12f
        setTextColor(0xFF9AA0AC.toInt())
        setPadding(dp(4), dp(16), dp(4), dp(2))
    }

    private fun mark(): View = View(this).apply {
        background = rr(prim, 99)
        layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { leftMargin = dp(2) }
    }

    private fun modeRow(title: String, desc: String, markView: View, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
            isClickable = true
            setOnClickListener { onClick() }
            val col = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 14f
                setTextColor(ink)
                setTypeface(typeface, Typeface.BOLD)
            })
            col.addView(TextView(this@MainActivity).apply {
                text = desc
                textSize = 11.5f
                setTextColor(subColor)
                setPadding(0, dp(2), 0, 0)
            })
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(markView)
        }
    }

    private fun plainRow(t: String, v: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, dp(9))
            addView(TextView(this@MainActivity).apply {
                text = t
                textSize = 13f
                setTextColor(0xFF3C4354.toInt())
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply {
                text = v
                textSize = 12.5f
                setTextColor(0xFF7A8294.toInt())
            })
        }
    }

    /** 可点击的整行：左侧标题，右侧动作提示。返回 LinearLayout，内容可整体重建。 */
    private fun linkRow(t: String, action: String): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, dp(9))
            isClickable = true
        }
        row.addView(rowLabel(t, action),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT))
        return row
    }

    private fun rowLabel(t: String, action: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = t
                textSize = 13f
                setTextColor(0xFF3C4354.toInt())
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply {
                text = action
                textSize = 12.5f
                setTextColor(prim)
            })
        }
    }

    private fun fillRow(row: LinearLayout, t: String, action: String) {
        row.removeAllViews()
        row.addView(rowLabel(t, action),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun toggleRow(t: String, desc: String, sw: Switch): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            val col = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this@MainActivity).apply {
                text = t
                textSize = 13f
                setTextColor(0xFF3C4354.toInt())
            })
            col.addView(TextView(this@MainActivity).apply {
                text = desc
                textSize = 11f
                setTextColor(0xFF9AA0AC.toInt())
            })
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(sw)
        }
    }

    private fun smallBtn(t: String, onClick: () -> Unit): Button = Button(this).apply {
        text = t
        textSize = 13f
        setTextColor(prim)
        background = rr(0xFFEDF1FF.toInt(), 12)
        stateListAnimator = null
        setPadding(0, dp(8), 0, dp(8))
        setOnClickListener { onClick() }
    }

    private fun rr(color: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun prefs() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("doubaorc", text))
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    companion object {
        const val PREFS = "bridge"
        const val MODE_A11Y = "a11y"
        const val MODE_ROOT = "root"
        const val PAGE_ONBOARD = 0
        const val PAGE_HOME = 1
        const val PAGE_SETTINGS = 2
    }
}
