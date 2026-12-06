package com.windrest.doubaorc

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 主页：回答"现在能不能用"和"刚才做了什么"。
 *
 * 顺序：状态、总开关、缺的权限、最近一次、运行事实。运行事实收在底部一行，不做成大数字。
 */
class HomeView(private val host: UiHost) {

    private val ui = host.ui
    private val p = ui.p

    private lateinit var title: TextView
    private lateinit var sub: TextView
    private lateinit var progressBar: LinearLayout
    private lateinit var chip: TextView
    private lateinit var device: TextView
    private lateinit var switchOn: Toggle
    private lateinit var stopButton: TextView
    private lateinit var pauseButton: Ui.ActionButton
    private lateinit var hintCard: LinearLayout
    private lateinit var hintTitle: TextView
    private lateinit var hintSub: TextView
    private lateinit var lastCard: LinearLayout
    private lateinit var lastGoal: TextView
    private lateinit var lastMeta: TextView
    private lateinit var logBox: ScrollView
    private lateinit var logText: TextView
    private lateinit var expandHint: Ui.Disclosure
    private lateinit var facts: TextView
    private lateinit var switchSub: TextView
    private lateinit var setupCard: LinearLayout
    private lateinit var emptyHint: TextView
    private lateinit var channelCard: LinearLayout
    private lateinit var channelValue: TextView
    private lateinit var errorCard: LinearLayout
    private lateinit var errorText: TextView
    private var logExpanded = false

    val root: LinearLayout = ui.page().apply {
        val scroll = ScrollView(ui.ctx).apply { isFillViewport = true }
        val body = LinearLayout(ui.ctx).apply {
            orientation = LinearLayout.VERTICAL
            // 内容铺到底，留出手势条的滚动余量
            setPadding(0, 0, 0, ui.dp(96))
        }
        scroll.addView(body)
        addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        buildInto(body)
    }

    private fun buildInto(body: LinearLayout) {
        // 顶栏：标题与设置入口
        body.addView(LinearLayout(ui.ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ui.headline("豆包远控"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(ui.iconButton(Ui.Ico.SCAN) { host.openScan() })
            addView(ui.iconButton(Ui.Ico.SETTINGS) { host.openSettings() })
        })

        // 状态面板只放当前状态
        body.addView(LinearLayout(ui.ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.gradient(p.heroTop, p.heroBottom, 22)
            setPadding(ui.dp(Space.XL), ui.dp(Space.XL), ui.dp(Space.XL), ui.dp(Space.L))
        }.apply {
            addView(LinearLayout(ui.ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                // 标题前不放图标：没有语义的图形只是噪音
                addView(LinearLayout(ui.ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    title = ui.headline("未就绪").apply {
                        // 状态自动变化，需主动播报给读屏
                        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                    }
                    addView(title)
                    chip = ui.pill("免 Root · 无障碍", p.onPrimaryContainer, p.card)
                    addView(chip, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = ui.dp(Space.S) })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
            sub = ui.paragraph("").apply { setPadding(0, ui.dp(Space.M), 0, 0) }
            addView(sub)

            // 进度条替代 "3/5" 文字，视觉上退居次要
            progressBar = LinearLayout(ui.ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                visibility = View.GONE
                background = ui.rr(0x332E4BD8, 999)
                addView(View(ui.ctx).apply { setBackgroundColor(p.primary) },
                    LinearLayout.LayoutParams(0, ui.dp(4), 1f))
                addView(View(ui.ctx), LinearLayout.LayoutParams(0, ui.dp(4), 0f))
            }
            addView(progressBar, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(4)
            ).apply { topMargin = ui.dp(Space.M) })

            // 执行中：暂停/继续在上，停止在下
            pauseButton = ui.actionButton("暂停", Ui.Ico.PAUSE) { host.togglePause() }
            pauseButton.visibility = View.GONE
            addView(pauseButton)
            stopButton = ui.tonalButton("停止这次操作") { host.stopAll() }
            stopButton.visibility = View.GONE
            addView(stopButton)

            device = ui.caption("").apply {
                setPadding(0, ui.dp(Space.M), 0, 0)
                setOnClickListener { host.copyDeviceId() }
            }
            addView(device)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ui.dp(Space.L) })

        // 全屏唯一的开关
        body.addView(ui.card().apply {
            addView(LinearLayout(ui.ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val col = LinearLayout(ui.ctx).apply { orientation = LinearLayout.VERTICAL }
                col.addView(ui.title("允许豆包操作这台手机"))
                switchSub = ui.paragraph("关掉后手机只由你操控", p.muted, Type.CAPTION).apply {
                    setPadding(0, ui.dp(3), 0, 0)
                }
                col.addView(switchSub)
                addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                // 开关自带 52×48dp 触摸区
                switchOn = ui.toggle().apply {
                    onUserToggle = { host.toggleBridge() }
                }
                addView(switchOn, LinearLayout.LayoutParams(ui.dp(52), ui.dp(48)))
            })
        })

        // 缺权限时的提示：可点，直达对应设置页
        hintCard = LinearLayout(ui.ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ui.rr(p.warnContainer, Shape.CARD)
            setPadding(ui.dp(Space.L), ui.dp(Space.M), ui.dp(Space.L), ui.dp(Space.M))
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener { host.openA11ySettings() }
            addView(ui.ico(Ui.Ico.CHECK, 18, p.warn).apply {
                layoutParams = LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)).apply { rightMargin = ui.dp(Space.M) }
            })
            addView(LinearLayout(ui.ctx).apply {
                orientation = LinearLayout.VERTICAL
                hintTitle = ui.bodySm("还差一步：开启无障碍", p.warn).apply { typeface = Type.bold }
                addView(hintTitle)
                hintSub = ui.paragraph("开启后 AI 才能看到界面、点按钮", p.warn, Type.CAPTION)
                addView(hintSub)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            // 整条可点，文案写明点击去向
            addView(ui.bodySm("去开启 ›", p.warn).apply { typeface = Type.bold })
        }
        body.addView(hintCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ui.dp(Space.M) })

        // 出错时显示原因，不只显示"正在连接"
        errorCard = LinearLayout(ui.ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ui.rr(p.errorContainer, Shape.CARD)
            setPadding(ui.dp(Space.L), ui.dp(Space.M), ui.dp(Space.L), ui.dp(Space.M))
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            addView(ui.ico(Ui.Ico.INFO, 18, p.error).apply {
                layoutParams = LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)).apply { rightMargin = ui.dp(Space.M) }
            })
            errorText = ui.paragraph("", p.error, Type.CAPTION).apply {
                maxLines = 3
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            addView(errorText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        body.addView(errorCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ui.dp(Space.M) })

        // 未绑定时的入口：一次点击生成通道并复制提示词
        setupCard = LinearLayout(ui.ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.rr(p.primaryContainer, Shape.CARD)
            setPadding(ui.dp(Space.L), ui.dp(Space.L), ui.dp(Space.L), ui.dp(Space.M))
            visibility = View.GONE
            addView(ui.title("还没接上豆包", p.onPrimaryContainer))
            addView(ui.paragraph(
                "生成通道并复制提示词，粘给豆包即可。",
                p.onPrimaryContainer, Type.CAPTION
            ).apply { setPadding(0, ui.dp(6), 0, 0) })
            addView(ui.tonalButton("生成通道并复制提示词") { host.setupAndCopyPrompt() }
                .apply { background = ui.ripple(p.onPrimaryContainer, Shape.BUTTON, ui.rr(p.card, Shape.BUTTON)) })
        }
        body.addView(setupCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ui.dp(Space.M) })

        // 最近一次任务
        lastCard = ui.card().apply {
            visibility = View.GONE
            addView(ui.label("最近一次"))
            lastGoal = ui.bodySm("", p.ink).apply {
                typeface = Type.bold
                setPadding(0, ui.dp(Space.XS), 0, 0)
            }
            addView(lastGoal)
            lastMeta = ui.caption("").apply { setPadding(0, ui.dp(Space.XS), 0, 0) }
            addView(lastMeta)
            // 动作日志展开开关置于卡片右下
            expandHint = ui.disclosure("动作日志", p.primary) { open -> toggleLog(open) }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40)
                ).apply { topMargin = ui.dp(Space.XS); gravity = Gravity.END }
                setPadding(ui.dp(6), 0, 0, 0)
            }
            addView(expandHint)
            logBox = ScrollView(ui.ctx).apply {
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(150)
                ).apply { topMargin = ui.dp(Space.S) }
            }
            logText = TextView(ui.ctx).apply {
                textSize = Type.CAPTION
                setTextColor(p.muted)
                typeface = Type.mono
                setLineSpacing(ui.dp(3).toFloat(), 1f)
            }
            logBox.addView(logText)
            addView(logBox)
        }
        body.addView(lastCard)

        // 通道常驻一行，便于交给别的豆包会话
        channelCard = ui.card().apply {
            visibility = View.GONE
            addView(ui.row("通道", desc = "点一下复制全名", value = "…", chevron = false,
                onValue = { channelValue = it }, onClick = { host.copyChannel() }))
        }
        body.addView(channelCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ui.dp(Space.M) })

        emptyHint = ui.caption("还没有任务。接上豆包后，这里会写它做了什么。").apply {
            setPadding(ui.dp(2), ui.dp(Space.M), 0, 0)
            visibility = View.GONE
        }
        body.addView(emptyHint)

        facts = ui.caption("").apply { setPadding(ui.dp(2), ui.dp(Space.L), 0, ui.dp(Space.XXL)) }
        body.addView(facts)
    }

    private fun toggleLog(open: Boolean) {
        logExpanded = open
        if (open) bindLog()
        ui.reveal(logBox, open)
    }

    fun bindLog() {
        val lines = BridgeService.logSnapshot().ifEmpty {
            runCatching {
                val arr = org.json.JSONArray(host.prefs()
                    .getString("bridge_log", "[]") ?: "[]")
                (0 until arr.length()).map { arr.optString(it) }
            }.getOrDefault(emptyList())
        }
        logText.text = if (lines.isEmpty()) {
            "还没有动作记录。"
        } else lines.takeLast(40).joinToString("\n")
    }

    fun bind(state: HomeState) {
        title.text = state.title
        sub.text = state.subtitle
        val m = Regex("""(\d+)\s*/\s*(\d+)""").find(state.subtitle)
        if (state.busy && m != null) {
            val done = m.groupValues[1].toFloatOrNull() ?: 0f
            val all = m.groupValues[2].toFloatOrNull() ?: 0f
            val f = if (all > 0) (done / all).coerceIn(0f, 1f) else 0f
            progressBar.visibility = View.VISIBLE
            (progressBar.getChildAt(0).layoutParams as LinearLayout.LayoutParams).weight = f.coerceAtLeast(0.02f)
            (progressBar.getChildAt(1).layoutParams as LinearLayout.LayoutParams).weight = (1f - f).coerceAtLeast(0.02f)
            progressBar.getChildAt(0).requestLayout()
            progressBar.getChildAt(1).requestLayout()
        } else {
            progressBar.visibility = View.GONE
        }
        chip.text = state.mode
        device.text = "设备 ${state.device}"
        switchOn.setCheckedSilently(state.running)
        switchOn.isEnabled = state.canToggle
        // 文案随真实能力变化，无权限时不说"可以操作"
        switchSub.text = if (!state.a11yOn) "先开无障碍，这个开关才会生效"
        else "关掉后手机只由你操控"
        stopButton.visibility = if (state.busy) View.VISIBLE else View.GONE
        pauseButton.visibility = if (state.busy) View.VISIBLE else View.GONE
        pauseButton.set(
            if (state.paused) "继续执行" else "暂停",
            if (state.paused) Ui.Ico.PLAY else Ui.Ico.PAUSE
        )
        hintCard.visibility = if (state.a11yOn) View.GONE else View.VISIBLE
        errorCard.visibility = if (state.error.isEmpty()) View.GONE else View.VISIBLE
        errorText.text = state.error
        setupCard.visibility = if (!state.hasChannel && state.a11yOn) View.VISIBLE else View.GONE
        emptyHint.visibility =
            if (state.lastGoal.isEmpty() && !state.busy && state.hasChannel) View.VISIBLE else View.GONE

        if (state.lastGoal.isNotEmpty() && state.lastOk != null && !state.busy) {
            lastCard.visibility = View.VISIBLE
            lastGoal.text = state.lastGoal
            lastMeta.text = state.lastLine
            lastMeta.setTextColor(if (state.lastOk) p.ok else p.error)
        } else {
            lastCard.visibility = View.GONE
        }
        val ch = host.channelText()
        channelCard.visibility = if (ch.isEmpty()) View.GONE else View.VISIBLE
        if (ch.isNotEmpty()) {
            // 只显示尾部，点按复制完整通道
            // 通道可能挂在任意实例上，只取 topic 尾巴，不假设是哪台服务器。
            // 主机名也留一截：自动换线路时 topic 不变、只有主机变，只给 topic 尾巴会让
            // 换线前后两张卡一模一样，看不出到底有没有换过去
            val head = ch.substringBefore('#')
            val host = head.substringBefore('/')
            val topic = head.substringAfterLast('/')
            channelValue.text = "$host/…" + topic.takeLast(6)
        }
        facts.text = state.facts
        facts.visibility = if (state.facts.isEmpty()) View.GONE else View.VISIBLE
    }

    /** 仅展开时刷新日志。 */
    fun tickLog() {
        if (logExpanded) bindLog()
    }
}

data class HomeState(
    val title: String,
    val subtitle: String,
    val dotColor: Int,
    val mode: String,
    val device: String,
    val running: Boolean,
    val canToggle: Boolean,
    val busy: Boolean,
    val paused: Boolean,
    val a11yOn: Boolean,
    val lastGoal: String,
    val lastOk: Boolean?,
    val lastLine: String,
    val facts: String,
    val hasChannel: Boolean,
    val error: String
)
