package com.windrest.doubaorc

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 首启引导：开无障碍、复制安装提示词、到豆包完成绑定、开始干活。
 *
 * 步骤由真实状态推进，不由"下一步"按钮推进；每步都可以跳过，右上角可一次跳过全部。
 * 页面不介绍功能，只处理挡在"能跑起来"前面的那几件事。
 */
class OnboardView(private val host: UiHost) {

    private val ui = host.ui
    private val p = ui.p

    private lateinit var kicker: TextView
    private lateinit var title: TextView
    private lateinit var body: TextView
    private lateinit var path: TextView
    private lateinit var channelBox: LinearLayout
    private lateinit var channelLine: TextView
    private lateinit var primary: android.widget.Button
    private lateinit var skip: android.widget.Button
    private lateinit var skipStep: android.widget.Button
    /** 跳过当前后临时前进到的步骤，只影响显示，不改写真实状态。 */
    private var forced = 0
    private lateinit var tip: TextView
    private lateinit var stepper: LinearLayout
    private lateinit var whyToggle: Ui.Disclosure
    private lateinit var whyBody: TextView
    private var whyOpen = false
    private val stepDots = ArrayList<TextView>()
    private val stepLabels = ArrayList<TextView>()
    private lateinit var foot: TextView

    private var step = 1

    val root: LinearLayout = ui.page().apply {
        val scroll = ScrollView(ui.ctx).apply { isFillViewport = true }
        val page = LinearLayout(ui.ctx).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(page)
        addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        buildInto(page)
        bind()
    }

    private fun buildInto(page: LinearLayout) {
        // 顶栏只放跳过按钮，标题由正文承担
        page.addView(LinearLayout(ui.ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
            addView(ui.spacer(), LinearLayout.LayoutParams(0, 1, 1f))
            skip = ui.textButton("跳过全部") { host.finishOnboard(MainActivity.MODE_A11Y) }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40)
                ).apply { rightMargin = -ui.dp(Space.XS) }
                setPadding(ui.dp(Space.M), 0, ui.dp(Space.M), 0)
            }
            addView(skip)
        })

        kicker = ui.label("第 1 步，共 2 步").apply {
            setPadding(ui.dp(2), ui.dp(Space.L), 0, ui.dp(Space.S))
        }
        page.addView(kicker)

        title = ui.display("让它能替你点屏幕")
        page.addView(title)

        body = ui.paragraph("")
        page.addView(body.apply { setPadding(0, ui.dp(Space.M), 0, 0) })

        // 系统设置里的路径写成一行文字，不套卡片
        path = ui.caption("设置 → 无障碍 → 已安装的服务 → 豆包远控").apply {
            setPadding(ui.dp(2), ui.dp(Space.M), ui.dp(2), 0)
        }
        page.addView(path)

        channelBox = LinearLayout(ui.ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(ui.card().apply {
                channelLine = ui.bodySm("").apply { ui.oneLine(this); typeface = Type.bold }
                addView(channelLine)
                addView(ui.caption("点上可以再复制一次").apply { setPadding(0, ui.dp(4), 0, 0) })
                isClickable = true
                setOnClickListener { host.copyChannel() }
            })
        }
        page.addView(channelBox)

        // 步骤条：显示当前在第几步、还剩几步
        stepper = LinearLayout(ui.ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        page.addView(stepper, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ui.dp(Space.L) })
        val labels = arrayOf("开无障碍权限", "复制安装提示词", "到豆包完成绑定", "开始干活")
        for (i in labels.indices) {
            val row = LinearLayout(ui.ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ui.dp(2), ui.dp(7), 0, ui.dp(7))
            }
            val dot = TextView(ui.ctx).apply {
                gravity = Gravity.CENTER
                text = (i + 1).toString()
                textSize = Type.LABEL
                typeface = Type.bold
                layoutParams = LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)).apply { rightMargin = ui.dp(Space.M) }
            }
            val lab = ui.bodySm(labels[i], p.muted)
            row.addView(dot)
            row.addView(lab)
            stepper.addView(row)
            stepDots.add(dot)
            stepLabels.add(lab)
        }

        tip = ui.paragraph("", p.muted, Type.CAPTION).apply {
            setPadding(ui.dp(4), ui.dp(Space.M), 0, 0)
        }
        page.addView(tip)

        // 每步配一条默认收起的说明，回答"为什么要做这一步"
        whyToggle = ui.disclosure("为什么一定要无障碍？", p.body) { open -> applyWhy(open) }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40)
            )
            gravity = Gravity.START
        }
        page.addView(whyToggle)
        whyBody = ui.paragraph("", p.body, Type.BODY_SM).apply {
            visibility = View.GONE
            background = ui.rr(p.card, Shape.CARD)
            setPadding(ui.dp(Space.L), ui.dp(Space.M), ui.dp(Space.L), ui.dp(Space.M))
        }
        page.addView(whyBody, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = ui.dp(Space.S) })

        // 内容在上、动作贴底，中间留白
        page.addView(ui.spacer(), LinearLayout.LayoutParams(1, 0, 1f))

        primary = ui.primaryButton("去开启无障碍") { act() }
        page.addView(primary.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(52)
            ).apply { topMargin = ui.dp(Space.L) }
        })

        skipStep = ui.textButton("跳过当前") {
            forced = step + 1
            bind()
        }
        page.addView(skipStep.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40)
            ).apply { topMargin = ui.dp(Space.XS); gravity = Gravity.CENTER_HORIZONTAL }
        })

        foot = ui.caption("").apply { setPadding(ui.dp(2), ui.dp(Space.M), 0, ui.dp(96)) }
        page.addView(foot)
    }



    /** 由 MainActivity.refresh() 调用，只用真实状态决定当前步骤。 */
    fun bind() {
        val a11yOn = A11yService.instance != null
        val hasChannel = host.channelText().isNotEmpty()
        // 只认"豆包真的回来过"，不认"网络连上了"：后者会让第 3 步在消息还没发出去时就跳过去
        val bound = host.prefs().getBoolean("bound_once", false)
        val real = when {
            !a11yOn -> 1
            !hasChannel -> 2
            !bound -> 3
            else -> 4
        }
        step = maxOf(real, forced.coerceAtMost(4))

        when (step) {
            1 -> {
                kicker.text = "第 1 步，共 4 步"
                title.text = "让它能替你点屏幕"
                body.text = "先把无障碍打开。这一步只需一次，之后它读界面、点按钮都靠它。"
                path.visibility = View.VISIBLE
                channelBox.visibility = View.GONE
                primary.text = "去开启无障碍"
                tip.text = "开完回来，这一页会自己前进。"
                foot.text = "关掉无障碍，它就看不见界面，也点不动。"
            }
            2 -> {
                kicker.text = "第 2 步，共 4 步"
                title.text = "复制安装提示词"
                body.text = "生成一条只属于你的通道，连同安装提示词一起复制。"
                path.visibility = View.GONE
                channelBox.visibility = if (hasChannel) View.VISIBLE else View.GONE
                channelLine.text = host.channelText()
                primary.text = if (hasChannel) "复制安装提示词" else "生成通道并复制提示词"
                tip.text = "下一句会告诉你这段话要发到哪里。"
                foot.text = "通道只用在这台手机和豆包之间。"
            }
            3 -> {
                kicker.text = "第 3 步，共 4 步"
                title.text = "到豆包完成绑定"
                body.text = "打开豆包，切到工作任务模式，把提示词发给它。它装好后会回你第一条消息——收到那条，就算绑上了。"
                path.visibility = View.GONE
                channelBox.visibility = View.VISIBLE
                channelLine.text = host.channelText()
                primary.text = "替我走一遍"
                tip.text = "点下去它会自己开豆包、新建对话、切工作任务、填词、发送，你会看到落点。中途卡住会把界面元素复制出来。"
                foot.text = "绑定成功后这一页会自己前进；也可以直接跳过。"
            }
            else -> {
                kicker.text = "第 4 步，共 4 步"
                title.text = "它可以开始干活了"
                body.text = "回到豆包，说要做什么。手机这边能看见每一步，也随时能停。"
                path.visibility = View.GONE
                channelBox.visibility = View.VISIBLE
                channelLine.text = host.channelText()
                primary.text = "开始"
                tip.text = "随时能在设置里换通道、看它做过什么。"
                foot.text = "关掉总开关，所有指令一律被拒。"
            }
        }
        val qa = when (step) {
            1 -> "为什么一定要无障碍？" to
                "Android 只允许无障碍服务读取屏幕上有哪些字、哪个按钮，并代替你点。没有它，App 能听见指令却看不见界面，什么也做不了。它只在你按过开关之后生效，关掉即失效。"
            2, 3 -> "这条通道安全吗？" to
                "通道是公共频道服务上的一个随机名字，只有拿到这个名字的人才能发指令 —— 名字在你要复制给豆包的那段话里。指令不经过我们的服务器，也不上传到别处。"
            else -> "之后想改怎么办？" to
                "设置里能换通道、关掉总开关、看它每一步做了什么。关掉总开关后，所有指令都会被拒绝，手机只由你操控。"
        }
        whyToggle.setLabel(qa.first)
        whyToggle.setExpanded(whyOpen, animate = false)
        whyBody.text = qa.second
        renderStepper(step)
        // 跳过按钮始终可用
        skip.visibility = View.VISIBLE
        skipStep.visibility = if (step >= 4) View.GONE else View.VISIBLE
    }

    private fun applyWhy(open: Boolean) {
        whyOpen = open
        ui.reveal(whyBody, open)
    }

    /** 步骤点：已完成实心，当前加粗描边，未到为灰。 */
    private fun renderStepper(step: Int) {
        for (i in stepDots.indices) {
            val idx = i + 1
            val dot = stepDots[i]
            when {
                idx < step -> {
                    dot.background = ui.rr(p.primary, 999)
                    dot.setTextColor(p.onPrimary)
                    stepLabels[i].setTextColor(p.muted)
                    stepLabels[i].typeface = Type.regular
                }
                idx == step -> {
                    dot.background = ui.rr(p.primaryContainer, 999).apply { setStroke(ui.dp(2), p.primary) }
                    dot.setTextColor(p.primary)
                    stepLabels[i].setTextColor(p.ink)
                    stepLabels[i].typeface = Type.bold
                }
                else -> {
                    dot.background = ui.rr(p.cardMuted, 999).apply { setStroke(ui.dp(1), p.hairline) }
                    dot.setTextColor(p.muted)
                    stepLabels[i].setTextColor(p.muted)
                    stepLabels[i].typeface = Type.regular
                }
            }
        }
    }

    /** 主按钮只有一个，对应此刻缺的那一步；生成通道与复制提示词合并为一次点击。 */
    private fun act() {
        when (step) {
            1 -> host.openA11ySettings()
            2 -> host.setupAndCopyPrompt()
            3 -> {
                // 没通道先补一条，否则复制出来的是空的
                if (host.channelText().isEmpty()) host.setupAndCopyPrompt()
                host.autoSendPrompt()
            }
            else -> host.finishOnboard(MainActivity.MODE_A11Y)
        }
    }
}
