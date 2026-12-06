package com.windrest.doubaorc

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 设置：一层分组列表加二级页。
 *
 * 二级页为显示与反馈、连接与通道、执行方式、保活与自检、场景预设、任务记录、
 * 高级与诊断、关于。每页内容控制在一屏内，用户按分类找比逐屏滚动快。
 * 文案用短标签，不用句子。
 */
class SettingsView(private val host: UiHost) {

    private val ui = host.ui
    private val p = ui.p

    companion object {
        const val LIST = 0
        const val DISPLAY = 1
        const val CONNECT = 2
        const val MODE = 3
        const val KEEP = 4
        const val ADV = 5
        const val ABOUT = 6
        const val HISTORY = 7
        const val PRESETS = 8
        const val SECURITY = 9
    }

    private lateinit var backBtn: LinearLayout
    private lateinit var body: LinearLayout
    private var sub = LIST
    private var lastSub = LIST

    // ---- 概览
    private lateinit var statusText: TextView
    private lateinit var statusNote: TextView
    private lateinit var statusAction: android.widget.Button
    private lateinit var vDisplay: TextView
    private lateinit var vSecurity: TextView
    private lateinit var advancedBox: LinearLayout
    private var qualityValue: TextView? = null
    private var scaleValue: TextView? = null
    private lateinit var boundValue: TextView
    private lateinit var vConn: TextView
    private lateinit var vMode: TextView
    private lateinit var vKeep: TextView
    private lateinit var vAdv: TextView
    private lateinit var vAbout: TextView
    private lateinit var vHistory: TextView
    private lateinit var vPresets: TextView

    // ---- 连接
    private lateinit var channelLine: TextView
    private lateinit var channelEmpty: TextView
    private lateinit var channelTip: TextView
    private lateinit var channelConn: TextView
    private lateinit var connectBtn: android.widget.Button
    private lateinit var regenBtn: android.widget.Button
    private lateinit var channelInput: EditText
    private lateinit var pasteToggle: Ui.Disclosure
    private lateinit var pasteBox: LinearLayout

    // ---- 显示
    private lateinit var cursorSwitch: Toggle
    private lateinit var floatSwitch: Toggle
    private lateinit var hapticSwitch: Toggle

    // ---- 执行方式
    private lateinit var modeNote: TextView
    private lateinit var rootValue: TextView
    private lateinit var shizukuValue: TextView
    private lateinit var modeA11y: LinearLayout
    private lateinit var modeRoot: LinearLayout
    private lateinit var modeCard: LinearLayout

    // ---- 保活
    private lateinit var a11yValue: TextView
    private lateinit var batteryValue: TextView
    private lateinit var bootValue: TextView
    private lateinit var selfTestView: TextView

    // ---- 高级
    private lateinit var displaySwitch: Toggle
    private lateinit var displayNote: TextView
    private lateinit var displayTarget: TextView
    private lateinit var adbNote: TextView
    private lateinit var adbValue: TextView
    private lateinit var dataList: LinearLayout

    /**
     * 左上角按钮显示当前页标题。
     *
     * 用一张表而不是 when 的 else 兜底：以前漏了「安全」，就直接显成「设置」，
     * 加新页时也不会再悄悄错一次。
     */
    private val pageTitles = mapOf(
        LIST to "设置",
        DISPLAY to "显示与反馈",
        CONNECT to "连接与通道",
        MODE to "执行方式",
        KEEP to "保活与自检",
        ADV to "高级与诊断",
        ABOUT to "关于",
        HISTORY to "任务记录",
        PRESETS to "场景预设",
        SECURITY to "安全"
    )

    private fun titleOf(id: Int): String = pageTitles[id] ?: "设置"

    /**
     * 卡片上只留能认出"是哪条"的部分。
     *
     * 整行 `host/topic#key` 有六十多个字符，单行末尾省略会把 topic 尾巴和 key 一起吃掉，
     * 换过通道之后两张卡在屏幕上长得一样——用户只能靠点一下复制再对比，很容易以为没换成功。
     */
    private fun shortenChannel(ch: String): String {
        if (ch.isEmpty()) return ""
        val hash = ch.indexOf('#')
        if (hash < 0) return ch
        val head = ch.substring(0, hash)
        val key = ch.substring(hash + 1)
        return if (key.length <= 6) ch else "$head#${key.take(6)}…"
    }

    private val pages = HashMap<Int, LinearLayout>()

    val root: LinearLayout = ui.page().apply {
        addView(LinearLayout(ui.ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
            backBtn = ui.backButton("设置") { backOrHome() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(48)
                ).apply { leftMargin = -ui.dp(Space.M) }
            }
            addView(backBtn)
        })

        val scroll = ScrollView(ui.ctx).apply { isFillViewport = true }
        body = LinearLayout(ui.ctx).apply {
            orientation = LinearLayout.VERTICAL
            // 底部留白，让最后一行能滚出手势条
            setPadding(0, ui.dp(Space.S), 0, ui.dp(96))
        }
        scroll.addView(body)
        addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        pages[LIST] = buildList()
        pages[DISPLAY] = buildDisplay()
        pages[CONNECT] = buildConnect()
        pages[MODE] = buildMode()
        pages[KEEP] = buildKeep()
        pages[ADV] = buildAdvanced()
        pages[ABOUT] = buildAbout()
        pages[HISTORY] = buildHistory()
        pages[PRESETS] = buildPresets()
        pages[SECURITY] = buildSecurity()
        render()
    }

    // ================================================================ 概览

    private fun buildList(): LinearLayout = page().apply {
        // 概览只放一行状态和一个动作，细节在二级页
        addView(ui.card().apply {
            statusText = ui.headline("")
            addView(statusText)
            statusNote = ui.caption("").apply { setPadding(0, ui.dp(Space.XS), 0, 0) }
            addView(statusNote)
            statusAction = ui.tonalButton("") { statusAct() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)
                ).apply { topMargin = ui.dp(Space.M) }
            }
            addView(statusAction)
        })

        addView(ui.section("常用"))
        addView(ui.card().apply {
            addView(navRow("显示与反馈", "光标、进度条、震动", DISPLAY, Ui.Ico.POINTER) { vDisplay = it })
            addView(ui.divider())
            addView(navRow("连接与通道", "复制通道与提示词", CONNECT, Ui.Ico.LINK2) { vConn = it })
            addView(ui.divider())
            addView(navRow("安全", "只接受绑定过的通道", SECURITY, Ui.Ico.LOCK) { vSecurity = it })
            addView(ui.divider())
            addView(navRow("执行方式", "无障碍 / 副屏", MODE, Ui.Ico.TERMINAL) { vMode = it })
            addView(ui.divider())
            addView(navRow("保活与自检", "电池优化、自启动", KEEP, Ui.Ico.AUTOSTART) { vKeep = it })
        })

        addView(ui.section("其他"))
        addView(ui.card().apply {
            addView(navRow("场景预设", "一句话，点一下复制", PRESETS, Ui.Ico.PRESET) { vPresets = it })
            addView(ui.divider())
            addView(navRow("任务记录", "它做过什么", HISTORY, Ui.Ico.HISTORY) { vHistory = it })
            addView(ui.divider())
            addView(navRow("高级与诊断", "副屏、计数、设备 ID", ADV, Ui.Ico.CODE) { vAdv = it })
            addView(ui.divider())
            addView(navRow("关于", "", ABOUT, Ui.Ico.INFO) { vAbout = it })
        })
    }

    private fun navRow(
        title: String, desc: String, page: Int, icon: Ui.Ico?, onValue: (TextView) -> Unit
    ): LinearLayout =
        ui.row(title, desc.ifEmpty { null }, value = "…", icon = icon, chevron = true, onValue = onValue) {
            openPage(page)
        }

    // ================================================================ 任务记录

    private fun buildHistory(): LinearLayout = page().apply {
        val list = LinearLayout(ui.ctx).apply { orientation = LinearLayout.VERTICAL }
        val items = TaskHistory.list(ui.ctx)
        if (items.isEmpty()) {
            addView(ui.card().apply {
                addView(ui.title("还没有记录"))
                addView(ui.caption("每完成一件留一条，只存本机。")
                    .apply { setPadding(0, ui.dp(Space.XS), 0, 0) })
            })
        } else {
            addView(ui.card().also { card -> card.addView(list) })
            items.forEachIndexed { i, it ->
                if (i > 0) list.addView(ui.divider())
                list.addView(ui.row(
                    it.goal,
                    desc = Durations.human(System.currentTimeMillis() - it.at) + "前 · ${it.steps} 步",
                    value = if (it.ok) "完成" else "失败",
                    chevron = it.detail.isNotEmpty()
                ) {
                    if (it.detail.isEmpty()) return@row
                    val lines = it.detail.joinToString("\n")
                    val tv = ui.paragraph(lines, p.body, Type.BODY_SM).apply {
                        setPadding(ui.dp(Space.L), ui.dp(Space.S), ui.dp(Space.L), ui.dp(Space.S))
                        setTextIsSelectable(true)
                    }
                    android.app.AlertDialog.Builder(ui.ctx)
                        .setTitle(it.goal)
                        .setView(android.widget.ScrollView(ui.ctx).apply { addView(tv) })
                        .setPositiveButton("好", null)
                        .setNeutralButton("复制") { _, _ -> host.copyPlain(lines) }
                        .show()
                })
            }
            addView(ui.textButton("清空记录") {
                TaskHistory.clear(ui.ctx)
                render()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(44)
                ).apply { topMargin = ui.dp(Space.S) }
            })
        }
    }

    // ================================================================ 场景预设

    private fun buildPresets(): LinearLayout = page().apply {
        addView(ui.caption("点一条复制，粘到豆包即可。")
            .apply { setPadding(ui.dp(2), 0, 0, ui.dp(Space.M)) })
        val items = Presets.list(ui.ctx)
        addView(ui.card().apply {
            items.forEachIndexed { i, it ->
                if (i > 0) addView(ui.divider())
                addView(ui.row(it.title, desc = it.prompt.take(28),
                    icon = Ui.Ico.PRESET, chevron = false) {
                    host.copyPlain(it.prompt)
                })
            }
        })
        addView(ui.textButton("新建一条") { host.newPreset() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(44)
            ).apply { topMargin = ui.dp(Space.S) }
        })
    }

    // ================================================================ 显示

    private fun buildDisplay(): LinearLayout = page().apply {
        addView(ui.card().apply {
            cursorSwitch = ui.toggle().apply {
                setCheckedSilently(Config.cursorEnabled(ui.ctx))
                onUserToggle = { on -> host.setCursor(on) }
            }
            addView(ui.switchRow("落点光标", "点之前先标出位置", cursorSwitch, Ui.Ico.POINTER))
            addView(ui.divider())
            floatSwitch = ui.toggle().apply {
                setCheckedSilently(Config.floatProgress(ui.ctx))
                onUserToggle = { on -> host.setFloatProgress(on) }
            }
            addView(ui.switchRow("顶部进度条", "执行时压成一行", floatSwitch))
            addView(ui.divider())
            hapticSwitch = ui.toggle().apply {
                setCheckedSilently(host.prefs().getBoolean("vibrate_each", true))
                onUserToggle = { on ->
                    host.prefs().edit().putBoolean("vibrate_each", on).apply()
                }
            }
            addView(ui.switchRow("每步震动", "不看屏也知道在动", hapticSwitch, Ui.Ico.VIBRATE))
        })
        addView(ui.caption("只影响观感，不影响执行。").apply {
            setPadding(ui.dp(2), ui.dp(Space.M), 0, 0)
        })
    }

    // ================================================================ 连接

    private fun buildConnect(): LinearLayout = page().apply {
        addView(ui.card().apply {
            addView(ui.label("通道").apply { setPadding(0, 0, 0, ui.dp(Space.S)) })
            channelLine = ui.bodySm("").apply {
                ui.oneLine(this)
                typeface = Type.mono
                background = ui.rr(p.cardMuted, 10)
                minimumHeight = ui.dp(48)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ui.dp(Space.M), ui.dp(Space.S), ui.dp(Space.M), ui.dp(Space.S))
                isClickable = true
                setOnClickListener { host.copyChannel() }
            }
            addView(channelLine)
            channelEmpty = ui.paragraph("还没有通道", p.muted, Type.BODY_SM).apply {
                visibility = View.GONE
            }
            addView(channelEmpty)
            channelTip = ui.caption("点一下复制").apply { setPadding(0, ui.dp(6), 0, 0) }
            addView(channelTip)
            channelConn = ui.caption("").apply {
                setPadding(0, ui.dp(4), 0, 0)
                visibility = View.GONE
            }
            addView(channelConn)

            connectBtn = ui.primaryButton("生成通道并复制提示词") { connectAct() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(48)
                ).apply { topMargin = ui.dp(Space.M) }
            }
            addView(connectBtn)
            regenBtn = ui.textButton("换一条") { host.genChannel() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(44)
                ).apply { topMargin = ui.dp(Space.XS) }
                // 贴齐卡片内容边：清掉按钮自带内边距与最小宽度
                setPadding(0, 0, 0, 0)
                minimumWidth = 0
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            }
            // 多路默认开：一台实例挂掉或额度用完时自己换下一台，用户不必知道换了
            addView(ui.switchRow(
                "多路同开",
                "同时订阅所有公共实例，哪台先送到都收；限流按 IP 算，两边不同源",
                ui.toggle().apply {
                    setCheckedSilently(Config.autoRoute(ui.ctx))
                    onUserToggle = { on -> Config.setAutoRoute(ui.ctx, on) }
                }
            ))
            pasteToggle = ui.disclosure("手动粘贴", p.body) { open ->
                ui.reveal(pasteBox, open)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(40)
                ).apply { topMargin = ui.dp(Space.XS) }
            }
            // 行需撑满卡片，否则宽度为 WRAP，右侧按钮停在内容中间
            addView(LinearLayout(ui.ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(pasteToggle)
                addView(ui.spacer(), LinearLayout.LayoutParams(0, 1, 1f))
                addView(regenBtn)
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            pasteBox = LinearLayout(ui.ctx).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                channelInput = EditText(ui.ctx).apply {
                    hint = "host/topic#key，任意 ntfy 实例或自己的域名都行"
                    textSize = Type.BODY_SM
                    setTextColor(p.ink)
                    setHintTextColor(p.muted)
                    minLines = 2
                    setSingleLine(false)
                    setPadding(ui.dp(Space.M), ui.dp(Space.M), ui.dp(Space.M), ui.dp(Space.M))
                    background = ui.rr(p.cardMuted, 10)
                }
                addView(channelInput)
                addView(ui.textButton("填入") {
                    host.applyChannelPaste(channelInput.text.toString())
                })
            }
            addView(pasteBox)
        })

        // 高级项放在同一页里折叠：常态不占视线，找的人一眼能看到
        addView(ui.card().apply {
            addView(ui.disclosure("高级：画质与流量", p.muted) { open -> ui.reveal(advancedBox, open) }
                .apply { setPadding(0, 0, 0, 0) })
            advancedBox = LinearLayout(ui.ctx).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                addView(ui.row("截图清晰度", "越低越省通道额度", value = "标准", chevron = true,
                    onValue = { qualityValue = it }, onClick = { cycleQuality() }))
                addView(ui.divider())
                addView(ui.row("截图尺寸", "按比例缩小，AI 看清就够", value = "100%", chevron = true,
                    onValue = { scaleValue = it }, onClick = { cycleScale() }))
                addView(ui.caption(
                    "一张 1080p 截图压成 base64 会顶满好几条消息。" +
                        "省流档能省一半以上流量，代价是细小图标看不清。"
                ).apply { setPadding(0, ui.dp(Space.S), 0, 0) })
            }
            addView(advancedBox)
        })

        addView(ui.section("提示词"))
        addView(ui.card().apply {
            addView(ui.row("安装提示词", "让豆包装好工具并自检", value = "复制", icon = Ui.Ico.COPY, chevron = false) {
                host.copyInstallPrompt()
            })
            addView(ui.divider())
            addView(ui.row("连接提示词", "带着这台手机的通道", value = "复制", icon = Ui.Ico.COPY, chevron = false) {
                host.copyConnectPrompt()
            })
        })
    }

    // ================================================================ 安全

    private fun buildSecurity(): LinearLayout = page().apply {
        addView(ui.card().apply {
            addView(ui.switchRow(
                "只接受绑定过的通道",
                "别的会话拿到通道也发不进指令",
                ui.toggle().apply {
                    setCheckedSilently(Config.trustBound(ui.ctx))
                    onUserToggle = { on -> Config.setTrustBound(ui.ctx, on) }
                }
            ))
            addView(ui.divider())
            addView(ui.row(
                "当前绑定",
                "绑在引导那一步生成的那条通道上",
                value = "…",
                chevron = true,
                onValue = { boundValue = it }
            ) {
                Config.bindCurrent(ui.ctx)
                host.note("已把当前通道设为受信任")
                render()
            })
        })
        addView(ui.caption(
            "绑定的是通道，不是某一次对话。换通道后旧通道立刻失效；" +
                "想接新的，把开关关掉，或者在这里重新绑一次。"
        ).apply { setPadding(ui.dp(Space.M), ui.dp(Space.S), ui.dp(Space.M), 0) })

        addView(ui.section("加密"))
        addView(ui.card().apply {
            addView(ui.row("通道上的内容", "加密后再发出去", value = "AES-256", chevron = false))
            addView(ui.divider())
            addView(ui.row("消息完整性", "签名防篡改", value = "HMAC-SHA256", chevron = false))
        })
        addView(ui.caption(
            "密钥就是通道 key，两端各算一遍，不经第三方。" +
                "通道服务方只能看到一串 base64。"
        ).apply { setPadding(ui.dp(Space.M), ui.dp(Space.S), ui.dp(Space.M), 0) })
    }

    private fun cycleQuality() {
        val steps = listOf(55 to "省流", 75 to "标准", 85 to "清晰", 92 to "高清")
        val cur = Config.shotQuality(ui.ctx)
        val next = steps.firstOrNull { it.first > cur } ?: steps.first()
        Config.setShotQuality(ui.ctx, next.first)
        qualityValue?.text = next.second
    }

    private fun cycleScale() {
        val steps = listOf(0.5f to "50%", 0.75f to "75%", 1f to "100%")
        val cur = Config.shotScale(ui.ctx)
        val next = steps.firstOrNull { it.first > cur + 0.01f } ?: steps.first()
        Config.setShotScale(ui.ctx, next.first)
        scaleValue?.text = next.second
    }

    // ================================================================ 执行方式

    private fun buildMode(): LinearLayout = page().apply {
        addView(ui.card().also { modeCard = it }.apply {
            // 单选行不加功能图标
            addView(ui.selectRow("无障碍", "装好即用，占屏",
                host.execMode() != MainActivity.MODE_ROOT) {
                host.setExecMode(MainActivity.MODE_A11Y)
                refreshMode()
            })
            addView(ui.divider())
            addView(ui.selectRow("副屏", "AI 在另一块屏上点",
                host.execMode() == MainActivity.MODE_ROOT) {
                host.setExecMode(MainActivity.MODE_ROOT)
                refreshMode()
            })
            modeNote = ui.caption("").apply { setPadding(0, ui.dp(Space.S), 0, 0) }
            addView(modeNote)
        })
        addView(ui.section("副屏需要的权限"))
        // root 与 Shizuku 是两条不同的路，合并成一行会让人以为授权一次两者都有
        addView(ui.card().apply {
            addView(ui.row("Root 授权", "直接调用 su", value = "未授权", icon = Ui.Ico.MAGISK, chevron = true,
                onValue = { rootValue = it }) { host.requestRoot() })
            addView(ui.divider())
            addView(ui.row("Shizuku 授权", "借 shell 身份，不 root", value = "未授权",
                icon = Ui.Ico.SHIZUKU, chevron = true, onValue = { shizukuValue = it }) {
                host.requestShizuku()
            })
        })
    }

    private fun refreshMode() {
        // 单选圈随状态更新。引用在构建时保存，不能按位置取子 View
        modeCard.apply {
            removeAllViews()
            // 单选行里不再放功能图标：圆圈已经说明"二选一"，再加一个图标只是抢位置
            addView(ui.selectRow("无障碍", "装好即用，占屏",
                host.execMode() != MainActivity.MODE_ROOT) {
                host.setExecMode(MainActivity.MODE_A11Y)
                refreshMode()
            })
            addView(ui.divider())
            addView(ui.selectRow("副屏", "AI 在另一块屏上点",
                host.execMode() == MainActivity.MODE_ROOT) {
                host.setExecMode(MainActivity.MODE_ROOT)
                refreshMode()
            })
            addView(modeNote)
        }
        // 说明只在出错时出现
        modeNote.text = when {
            host.execMode() != MainActivity.MODE_ROOT -> ""
            ShellBridge.hasRoot() -> "Root 就绪"
            else -> "还没拿到 Root，会退回无障碍"
        }
    }

    // ================================================================ 保活

    private fun buildKeep(): LinearLayout = page().apply {
        addView(ui.card().apply {
            addView(ui.row("无障碍服务", value = "检查", icon = Ui.Ico.ACCESSIBILITY, chevron = true,
                onValue = { a11yValue = it }) { host.openA11ySettings() })
            addView(ui.divider())
            addView(ui.row("电池优化", value = "去设置", icon = Ui.Ico.BATTERY, chevron = true,
                onValue = { batteryValue = it }) { host.openBatterySettings() })
            addView(ui.divider())
            addView(ui.row("后台与自启动", value = "去设置", icon = Ui.Ico.AUTOSTART, chevron = true,
                onValue = { bootValue = it }) { host.openAppDetail() })
        })
        addView(ui.section("自检"))
        addView(ui.card().apply {
            addView(ui.row("读一次当前屏幕", "确认无障碍真的在工作", value = "开始", chevron = false) {
                host.selfTest(selfTestView)
            })
            selfTestView = ui.caption("").apply { setPadding(0, ui.dp(Space.S), 0, 0) }
            addView(selfTestView)
        })
    }

    // ================================================================ 高级

    /** 把当前前台应用开到副屏，走 shell 的 am start --display。 */
    private fun putForegroundOnSecondary() {
        if (!ShellBridge.virtualDisplayOn()) {
            host.note("先把上面的开关打开")
            return
        }
        val pkg = ShellBridge.foregroundPackage()
        if (pkg.isEmpty()) {
            host.note("读不到前台应用")
            return
        }
        val r = ShellBridge.launchOnSecondaryDisplay(pkg)
        host.note(r.message())
        refreshAdv()
    }

    private fun refreshAdv() {
        if (!::displayNote.isInitialized) return
        val on = ShellBridge.virtualDisplayOn()
        val id = if (on) ShellBridge.secondaryDisplayId() else -1
        displayNote.text = when {
            !on -> "需要 Root 或 Shizuku 授权。"
            id > 0 -> "副屏就绪（display $id）。"
            else -> "已写入，但系统还没挂出显示设备。"
        }
        val adb = ShellBridge.adbState()
        adbValue?.text = adb.detail
        // 不重复上方状态，只说明该怎么做
        val base = if (adb.enabled) {
            "调试已开：连一次电脑授权 Shizuku 即可。"
        } else {
            "未开调试。免 root 走 Shizuku（一次性 adb 授权）。"
        }
        val last = AdbGuide.lastResult(ui.ctx)
        adbNote.text = if (last.isEmpty()) base else "$base\n上次配对：$last"
    }

    private fun buildAdvanced(): LinearLayout = page().apply {
        addView(ui.card().apply {
            displaySwitch = ui.toggle().apply {
                setCheckedSilently(ShellBridge.virtualDisplayOn())
                onUserToggle = { on -> host.toggleDisplay(on) }
            }
            addView(ui.switchRow("虚拟副屏", "需要 root 或 Shizuku", displaySwitch, Ui.Ico.DISPLAY))
            displayNote = ui.caption("").apply { setPadding(0, ui.dp(Space.S), 0, 0) }
            addView(displayNote)
            addView(ui.divider())
            addView(ui.row(
                "把应用放到副屏",
                desc = "当前前台应用开到虚拟屏上",
                value = "执行",
                icon = Ui.Ico.CAST,
                chevron = false
            ) { putForegroundOnSecondary() })
            addView(ui.divider())
            addView(ui.row("屏幕清单", desc = "看看系统挂出了几个显示", value = "查看",
                icon = Ui.Ico.DISPLAY, chevron = false) {
                host.copyPlain(ShellBridge.displayList().out.ifEmpty { "没有读到显示信息" })
            })
        })
        addView(ui.card().apply {
            addView(ui.label("ADB").apply { setPadding(0, 0, 0, ui.dp(Space.XS)) })
            addView(ui.row("调试状态", desc = "开关与端口", value = "…", onValue = { adbValue = it }))
            addView(ui.divider())
            addView(ui.row(
                "无线调试配对",
                "通知里填配对码，或扫配对二维码",
                value = "去配对",
                icon = Ui.Ico.LINK,
                chevron = true
            ) { host.openAdbGuide() })
            addView(ui.divider())
            addView(ui.row(
                "导出界面元素",
                "脚本点空时，把它贴给豆包改措辞",
                value = "复制",
                icon = Ui.Ico.CODE,
                chevron = false
            ) { host.probeUi() })
            adbNote = ui.caption("").apply { setPadding(0, ui.dp(Space.S), 0, 0) }
            addView(adbNote)
        })
        addView(ui.card().apply {
            addView(ui.label("快捷动作").apply { setPadding(0, 0, 0, ui.dp(Space.XS)) })
            addView(ui.row("返回桌面", desc = "让它先退到桌面", icon = Ui.Ico.HOME, onClick = { host.quickKey("home") }))
            addView(ui.divider())
            addView(ui.row("最近任务", desc = "打开多任务", icon = Ui.Ico.RECENT,
                onClick = { host.quickKey("recents") }))
            addView(ui.divider())
            addView(ui.row("通知栏", desc = "拉下通知与开关", icon = Ui.Ico.NOTIFICATION,
                onClick = { host.quickKey("notifications") }))
        })
        addView(ui.card().apply {
            addView(ui.row("设备 ID", value = "复制", icon = Ui.Ico.CODE, chevron = false) { host.copyDeviceId() })
            addView(ui.divider())
            dataList = LinearLayout(ui.ctx).apply { orientation = LinearLayout.VERTICAL }
            addView(dataList)
        })
    }

    // ================================================================ 关于

    private fun buildAbout(): LinearLayout = page().apply {
        // 关于页：图标与名称居中放大
        addView(LinearLayout(ui.ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, ui.dp(Space.M), 0, ui.dp(Space.XL))
            addView(android.widget.ImageView(ui.ctx).apply {
                runCatching {
                    setImageDrawable(ui.ctx.packageManager.getApplicationIcon(ui.ctx.packageName))
                }.onFailure {
                    setImageResource(ui.ctx.resources.getIdentifier("ic_launcher", "mipmap", ui.ctx.packageName))
                }
                background = ui.rr(p.cardMuted, 24)
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(ui.dp(76), ui.dp(76))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            addView(ui.headline("豆包远控").apply {
                setPadding(0, ui.dp(Space.M), 0, 0)
                textAlignment = View.TEXT_ALIGNMENT_CENTER
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(ui.caption("v${host.versionName()}").apply {
                setPadding(0, ui.dp(2), 0, 0)
                textAlignment = View.TEXT_ALIGNMENT_CENTER
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        })
        addView(ui.card().apply {
            addView(ui.kv("许可", "MIT"))
            addView(ui.divider())
            addView(ui.row("源码", value = "GitHub", chevron = true) { host.openRepo() })
        })
        addView(ui.caption("非官方产品，能力只在本机执行。").apply {
            setPadding(ui.dp(2), ui.dp(Space.M), 0, 0)
        })
    }

    // ================================================================ 切换

    /** 进出二级页的横向位移方向与系统返回手势一致。 */
    private fun animateIn(v: View, forward: Boolean) {
        val scale = runCatching {
            android.provider.Settings.Global.getFloat(
                ui.ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
            )
        }.getOrDefault(1f)
        // 未上屏时直接给终点状态，否则截图会抓到 alpha=0 的帧
        if (scale == 0f || !v.isAttachedToWindow) return
        v.alpha = 0f
        v.translationX = ui.dp(if (forward) 16 else -16).toFloat()
        v.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(200)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
    }

    private fun page(): LinearLayout = LinearLayout(ui.ctx).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }


    /** 打开二级页；渲染测试也走这条路径。 */
    fun openPage(target: Int) {
        sub = target
        render()
    }

    /** 返回：二级页退回列表并返回 true，已在列表时由外壳处理。 */
    fun back(): Boolean {
        if (sub == LIST) return false
        sub = LIST
        render()
        return true
    }

    private fun backOrHome() {
        if (!back()) host.goHome()
    }

    private fun render() {
        val prev = lastSub
        lastSub = sub
        body.removeAllViews()
        val page = pages[sub] ?: pages[LIST]!!
        // 二级页从顶部开始，不继承上一页滚动位置
        (body.parent as? ScrollView)?.scrollTo(0, 0)
        body.addView(page)
        animateIn(page, forward = sub > prev)
        (backBtn.getChildAt(1) as? TextView)?.text = titleOf(sub)
        if (sub == MODE && ::modeNote.isInitialized) refreshMode()
    }

    /** 外壳定时调用，只更新文字与状态。 */
    fun bind() {
        val a11yOn = A11yService.instance != null
        val hasChannel = host.channelText().isNotEmpty()
        val running = BridgeService.connectedSince > 0

        // 通道信息排在最前：它是这一页唯一会变、也是用户唯一会核对的字段。
        // 放在高处是为了不让下面任何一次系统查询（Shizuku、su、电池）在抛错时把它一起截断。
        val ch = host.channelText()
        val shown = shortenChannel(ch)
        if (channelLine.text.toString() != shown) channelLine.text = shown
        channelLine.visibility = if (ch.isEmpty()) View.GONE else View.VISIBLE
        channelEmpty.visibility = if (ch.isEmpty()) View.VISIBLE else View.GONE
        channelTip.visibility = if (ch.isEmpty()) View.GONE else View.VISIBLE
        connectBtn.text = if (ch.isEmpty()) "生成通道并复制提示词" else "用这条连接"
        connectBtn.visibility = if (ch.isNotEmpty() && running) View.GONE else View.VISIBLE
        if (ch.isNotEmpty() && running) channelTip.text = "正在用这条连接；点一下复制"
        regenBtn.visibility = if (ch.isEmpty()) View.GONE else View.VISIBLE
        // 实际在连哪台，和上面配置的那条是两件事：加上自动换线路，两者本来就可能不同，
        // 以前只显示配置值，用户看不出"配置换了但流还挂在旧机器上"
        channelConn.text = when {
            ch.isEmpty() -> ""
            BridgeService.activeHost.isEmpty() -> "服务没开，还没连"
            else -> "正在连 ${BridgeService.activeHost}"
        }
        channelConn.visibility = if (channelConn.text.isEmpty()) View.GONE else View.VISIBLE

        statusText.text = when {
            !a11yOn -> "还差一步：开无障碍"
            !hasChannel -> "无障碍已开，还没有通道"
            running -> "在线，正在等活"
            else -> "通道就绪，服务没开"
        }
        statusText.setTextColor(p.ink)
        statusNote.text = when {
            !a11yOn -> "没权限时指令一律被拒。"
            !hasChannel -> "生成一条通道，把提示词交给豆包。"
            running -> listOfNotNull(
                "已连 " + Durations.human(System.currentTimeMillis() - BridgeService.connectedSince),
                if (BridgeService.tasksToday > 0) "今日 ${BridgeService.tasksToday} 次" else null,
                if (BridgeService.stepsToday > 0) "${BridgeService.stepsToday} 步" else null
            ).joinToString(" · ")
            else -> "回主页按下开关就会连上。"
        }
        statusAction.text = when {
            !a11yOn -> "去开启"
            !hasChannel -> "生成通道"
            else -> "复制通道"
        }

        vDisplay.text = listOf(
            if (Config.cursorEnabled(ui.ctx)) "光标" else null,
            if (Config.floatProgress(ui.ctx)) "进度条" else null
        ).filterNotNull().joinToString(" · ").ifEmpty { "全关" }
        vConn.text = when {
            !hasChannel -> "未设置"
            running -> "在线"
            else -> "未连接"
        }
        vMode.text = if (host.execMode() == MainActivity.MODE_ROOT) "副屏" else "无障碍"
        vKeep.text = when {
            !a11yOn -> "缺权限"
            !Config.autostart(ui.ctx) -> "未允许自启"
            else -> "正常"
        }
        vAdv.text = if (ShellBridge.virtualDisplayOn()) "副屏已开" else ""
        vSecurity.text = when {
            !Config.trustBound(ui.ctx) -> "限制已关"
            Config.boundTopic(ui.ctx).isEmpty() -> "未绑定"
            Config.isBoundChannel(ui.ctx) -> "已绑定"
            else -> "通道不符"
        }
        if (::boundValue.isInitialized) {
            val t = Config.boundTopic(ui.ctx)
            boundValue.text = if (t.isEmpty()) "未绑定" else "…" + t.takeLast(8)
        }
        qualityValue?.text = when {
            Config.shotQuality(ui.ctx) <= 55 -> "省流"
            Config.shotQuality(ui.ctx) <= 75 -> "标准"
            Config.shotQuality(ui.ctx) <= 85 -> "清晰"
            else -> "高清"
        }
        scaleValue?.text = "${(Config.shotScale(ui.ctx) * 100).toInt()}%"
        refreshAdv()
        if (::vHistory.isInitialized) {
            val n = TaskHistory.list(ui.ctx).size
            vHistory.text = if (n == 0) "空" else "$n 条"
        }
        if (::vPresets.isInitialized) {
            vPresets.text = "${Presets.list(ui.ctx).size} 条"
        }
        vAbout.text = host.versionName()

        // 这两项要跑 su、查包名，个别 ROM 上会抛；读不到就显示"读不到"，不连累别的行
        val shizukuNow = runCatching { ShellBridge.shizukuState() }.getOrNull()
        val rootNow = runCatching { ShellBridge.rootState() }.getOrNull()

        a11yValue.text = if (a11yOn) "已开启" else "未开启"
        a11yValue.setTextColor(if (a11yOn) p.ok else p.error)
        batteryValue.text = host.batteryLabel()
        batteryValue.setTextColor(if (host.batteryLabel() == "未优化") p.ok else p.warn)
        bootValue.text = if (Config.autostart(ui.ctx)) "已允许" else "未允许"
        bootValue.setTextColor(if (Config.autostart(ui.ctx)) p.ok else p.warn)
        shizukuValue.text = when (shizukuNow) {
            ShellBridge.ShizukuState.GRANTED -> "已授权"
            ShellBridge.ShizukuState.DENIED -> "未授权（服务在跑）"
            ShellBridge.ShizukuState.STOPPED -> "已安装，未启动"
            ShellBridge.ShizukuState.ABSENT -> "未安装"
            null -> "读不到"
        }
        shizukuValue.setTextColor(if (shizukuNow == ShellBridge.ShizukuState.GRANTED) p.ok else p.muted)
        rootValue.text = when (rootNow) {
            ShellBridge.RootState.GRANTED -> "已授权"
            ShellBridge.RootState.DENIED -> "有管理程序，未授权"
            ShellBridge.RootState.ABSENT -> "没有 root"
            null -> "读不到"
        }
        rootValue.setTextColor(if (rootNow == ShellBridge.RootState.GRANTED) p.ok else p.muted)


        if (::modeNote.isInitialized) {
            modeNote.text = when {
                host.execMode() != MainActivity.MODE_ROOT -> ""
                ShellBridge.hasRoot() -> "Root 就绪"
                else -> "还没拿到 Root，会退回无障碍"
            }
            modeNote.visibility = if (modeNote.text.isEmpty()) View.GONE else View.VISIBLE
        }

        if (cursorSwitch.isChecked != Config.cursorEnabled(ui.ctx)) {
            cursorSwitch.setCheckedSilently(Config.cursorEnabled(ui.ctx))
        }
        if (floatSwitch.isChecked != Config.floatProgress(ui.ctx)) {
            floatSwitch.setCheckedSilently(Config.floatProgress(ui.ctx))
        }

        val canDisplay = ShellBridge.hasRoot() || ShellBridge.shizukuGranted()
        val on = ShellBridge.virtualDisplayOn()
        if (displaySwitch.isChecked != on) displaySwitch.setCheckedSilently(on)
        displaySwitch.isEnabled = canDisplay || on
        // 备注只写下一步，不重复行内已有信息
        displayNote.text = when {
            on -> "已开启：${ShellBridge.virtualDisplayRaw()}"
            ShellBridge.hasRoot() -> "开启后用 root 建一块屏"
            ShellBridge.shizukuGranted() -> "开启后用 Shizuku 建一块屏"
            else -> "先在执行方式页授权"
        }

        dataList.removeAllViews()
        val online = if (BridgeService.connectedSince > 0)
            System.currentTimeMillis() - BridgeService.connectedSince else 0L
        dataList.addView(ui.kv("本次在线", if (online > 0) Durations.human(online) else "未连接"))
        dataList.addView(ui.kv("今日任务 / 步数", "${BridgeService.tasksToday} / ${BridgeService.stepsToday}"))
        dataList.addView(ui.kv("断线重连", "${BridgeService.reconnects} 次"))
        val err = BridgeService.lastError
        dataList.addView(ui.kv("最后一次错误", if (err.isEmpty()) "无" else err.take(40)))
    }

    private fun connectAct() {
        if (host.channelText().isEmpty()) host.setupAndCopyPrompt() else host.useChannel()
    }

    private fun statusAct() {
        when {
            A11yService.instance == null -> host.openA11ySettings()
            host.channelText().isEmpty() -> host.setupAndCopyPrompt()
            else -> host.copyChannel()
        }
    }
}

/** 时长格式化：38 秒、4 分钟、2 小时 6 分。 */
object Durations {
    fun human(ms: Long): String {
        val sec = ms / 1000
        return when {
            sec < 60 -> "${sec} 秒"
            sec < 3600 -> "${sec / 60} 分钟"
            sec < 86400 -> "${sec / 3600} 小时 ${(sec % 3600) / 60} 分"
            else -> "${sec / 86400} 天 ${(sec % 86400) / 3600} 小时"
        }
    }
}
