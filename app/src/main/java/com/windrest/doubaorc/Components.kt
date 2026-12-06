package com.windrest.doubaorc

import android.content.Context
import android.graphics.drawable.Drawable
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt

/**
 * 组件工厂：文字、卡片、行、开关、按钮都从这里取，页面不写色值和散装尺寸。
 * 行高、圆角、次要色这类规则只在这里定一次。
 */
class Ui(val ctx: android.content.Context) {

    val p: Palette = Theme.palette(ctx)
    val dark: Boolean = Theme.isDark(ctx)

    fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).roundToInt()

    fun dp(v: Float): Int = (v * ctx.resources.displayMetrics.density).roundToInt()

    fun rr(color: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = if (radius >= 100) dp(30).toFloat() else dp(radius).toFloat()
    }

    fun rr(color: Int, radius: Float): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius.toInt()).toFloat()
    }

    fun gradient(top: Int, bottom: Int, radius: Int): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom)
    ).apply { cornerRadius = dp(radius).toFloat() }

    /** 按压水波纹：整行可点又没有反馈时，用户分不清是没点中还是没响应。 */
    fun ripple(color: Int, radius: Int, content: android.graphics.drawable.Drawable?, mask: Boolean = false) =
        RippleDrawable(
            ColorStateList.valueOf(color),
            content,
            if (mask) rr(0xFFFFFFFF.toInt(), radius) else null
        )


    // ---------------------------------------------------------------- 文字

    private fun t(text: String, size: Float, color: Int, weight: Typeface): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            typeface = weight
            includeFontPadding = false
        }

    fun display(text: String, color: Int = p.ink): TextView =
        t(text, Type.DISPLAY, color, Type.bold).apply {
            letterSpacing = -0.01f   // 大字收紧一点，中文也吃这条：字间距过松会显得散
            setLineSpacing(dp(2).toFloat(), 1.05f)
        }
    fun headline(text: String, color: Int = p.ink) = t(text, Type.HEADLINE, color, Type.bold)
    fun title(text: String, color: Int = p.ink) = t(text, Type.TITLE, color, Type.bold)
    fun body(text: String, color: Int = p.body) = t(text, Type.BODY, color, Type.regular)
    fun bodySm(text: String, color: Int = p.body) = t(text, Type.BODY_SM, color, Type.regular)
    fun label(text: String, color: Int = p.muted): TextView =
        t(text, Type.LABEL, color, Type.bold).apply { letterSpacing = 0.02f }

    /** 单行省略，用于长标题、通道串、设备号。 */
    fun oneLine(v: TextView): TextView = v.apply {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    fun caption(text: String, color: Int = p.muted) = t(text, Type.CAPTION, color, Type.regular)

    /** 段落使用 1.35 倍行高。 */
    fun paragraph(text: String, color: Int = p.body, size: Float = Type.BODY_SM): TextView =
        t(text, size, color, Type.regular).apply {
            setLineSpacing(dp(3).toFloat(), 1.15f)
        }

    // ---------------------------------------------------------------- 图标

    /**
     * 图标清单。图标名只能取自 [Ico]：直接写资源名字符串拼错时编译器不报错，
     * 只会在运行期显示为空白图。尺寸固定三档：行内 16、行首 20、强调 22。
     */
    enum class Ico(val file: String) {
        SETTINGS("ic_settings"), CHECK("ic_check"), CLOSE("ic_close"), CLOCK("ic_clock"),
        COPY("ic_copy"), EYE("ic_eye"), LINK("ic_link"), LINK2("ic_link2"), LOCK("ic_lock"),
        MENU("ic_menu"), REFRESH("ic_refresh"), INFO("ic_info"), PLUS("ic_plus"),
        SEARCH("ic_search"), SHARE("ic_share"), EDIT("ic_edit"), FILTER("ic_filter"),
        MORE("ic_more"), GLOBE("ic_globe"), HOME("ic_home"), CODE("ic_code"),
        TERMINAL("ic_terminal"), TRASH("ic_trash"), UPLOAD("ic_upload"),
        DOWNLOAD("ic_download"), PLUGIN("ic_plugin"),
        SHIZUKU("ic_brand_shizuku"), MAGISK("ic_brand_magisk"), GITHUB("ic_brand_github"),
        // 无障碍、二维码、落点光标、震动、电池、副屏、自启动
        ACCESSIBILITY("ic_accessibility"), QR("ic_qr"), POINTER("ic_pointer"),
        VIBRATE("ic_vibrate"), BATTERY("ic_battery"), DISPLAY("ic_display"),
        AUTOSTART("ic_autostart"),
        // 暂停/继续、任务历史、场景预设、镜像、投屏、最近任务、通知
        PAUSE("ic_pause"), PLAY("ic_play"), HISTORY("ic_history"),
        PRESET("ic_preset"), MIRROR("ic_mirror"), CAST("ic_cast"),
        RECENT("ic_recent"), NOTIFICATION("ic_notification"),
        SCAN("ic_scan")
    }

    fun ico(icon: Ico, sizeDp: Int = 20, tint: Int = p.muted): ImageView = ImageView(ctx).apply {
        val res = ctx.resources.getIdentifier(icon.file, "drawable", ctx.packageName)
        if (res != 0) setImageResource(res) else visibility = View.INVISIBLE
        setColorFilter(tint)
        // 图标是装饰，对读屏隐藏
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    /** 取图标 Drawable，供按钮左侧使用。 */
    fun iconDrawable(icon: Ico, sizeDp: Int = 18, tint: Int = p.muted): Drawable? {
        val res = ctx.resources.getIdentifier(icon.file, "drawable", ctx.packageName)
        if (res == 0) return null
        val d = ctx.getDrawable(res)?.mutate() ?: return null
        d.setTint(tint)
        d.setBounds(0, 0, dp(sizeDp), dp(sizeDp))
        return d
    }

    /** 折叠三角：同一个图形旋转 90°，展开指向下，收起指向右。 */
    inner class Caret(ctx: Context, private val sizeDp: Int, tint: Int) : View(ctx) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = android.graphics.Paint.Style.FILL
        }
        private var angle = 0f
        private var anim: android.animation.ValueAnimator? = null

        fun setExpanded(open: Boolean, animate: Boolean = true) {
            val to = if (open) 90f else 0f
            if (angle == to) return
            anim?.cancel()
            // 未上屏或系统关闭动效时直接落终点
            if (!animate || !isAttachedToWindow) {
                angle = to
                invalidate()
                return
            }
            anim = android.animation.ValueAnimator.ofFloat(angle, to).apply {
                duration = 180
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener {
                    angle = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(dp(sizeDp), dp(sizeDp))
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val r = w * 0.30f
            canvas.save()
            canvas.rotate(angle, w / 2f, h / 2f)
            val path = android.graphics.Path().apply {
                moveTo(w / 2f - r * 0.75f, h / 2f - r)
                lineTo(w / 2f + r, h / 2f)
                lineTo(w / 2f - r * 0.75f, h / 2f + r)
                close()
            }
            canvas.drawPath(path, paint)
            canvas.restore()
        }
    }

    /** 可展开的一行：文字加旋转三角，整块 48dp 可点。 */
    inner class Disclosure(ctx: Context, tint: Int, private val onToggle: (Boolean) -> Unit) :
        LinearLayout(ctx) {
        private val label = bodySm("", tint)
        private val caret = Caret(ctx, 16, tint)
        var expanded = false
            private set

        init {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            minimumHeight = dp(40)
            background = ripple(if (dark) 0x1AFFFFFF else 0x0F000000, 10, null, mask = true)
            setPadding(dp(6), 0, dp(6), 0)
            addView(label)
            addView(caret, LinearLayout.LayoutParams(dp(16), dp(16)).apply {
            leftMargin = dp(6)
            // 字体上下有留白，三角按行盒居中会偏高，补 2dp
            topMargin = dp(2)
        })
            setOnClickListener {
                setExpanded(!expanded)
                onToggle(expanded)
            }
        }

        fun setLabel(text: String) {
            label.text = text
        }

        fun setExpanded(open: Boolean, animate: Boolean = true) {
            expanded = open
            caret.setExpanded(open, animate)
        }
    }

    fun disclosure(text: String, tint: Int = p.primary, onClick: (Boolean) -> Unit): Disclosure =
        Disclosure(ctx, tint, onClick).apply { setLabel(text) }

    /** 行尾箭头：向右表示进入下一层，向下表示就地展开。 */
    fun chevron(down: Boolean = false, left: Boolean = false, tint: Int = p.muted): View =
        object : View(ctx) {
            private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = tint
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = dp(2f).toFloat()
                strokeCap = android.graphics.Paint.Cap.ROUND
                strokeJoin = android.graphics.Paint.Join.ROUND
            }

            override fun onDraw(canvas: android.graphics.Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                val inset = w * 0.28f
                canvas.save()
                canvas.rotate(when { left -> 180f; down -> 90f; else -> 0f }, w / 2f, h / 2f)
                val path = android.graphics.Path().apply {
                    moveTo(w / 2f - inset * 0.4f, h / 2f - inset)
                    lineTo(w / 2f + inset * 0.5f, h / 2f)
                    lineTo(w / 2f - inset * 0.4f, h / 2f + inset)
                }
                canvas.drawPath(path, paint)
                canvas.restore()
            }
        }.apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { leftMargin = dp(Space.S) }
        }

    /** 返回按钮：左箭头加当前页标题。 */
    fun backButton(label: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(44)
            isClickable = true
            isFocusable = true
            background = ripple(if (dark) 0x1AFFFFFF else 0x0F000000, 999, null, mask = true)
            setPadding(dp(Space.S), 0, dp(Space.M), 0)
            setOnClickListener { onClick() }
            addView(chevron(left = true, tint = p.ink).apply {
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
            })
            addView(t(label, Type.BODY, p.ink, Type.bold).apply { setPadding(dp(2), 0, 0, 0) })
            contentDescription = "返回" + label
        }

    /** 页面主标题。 */
    fun pageTitle(text: String): TextView = t(text, Type.DISPLAY, p.ink, Type.bold).apply {
        setPadding(0, dp(Space.M), 0, dp(Space.M))
    }

    /** 圆角底图标的强调块。 */
    fun iconTile(icon: Ico, boxDp: Int, tint: Int, bg: Int, radius: Int = boxDp / 2): FrameLayout =
        FrameLayout(ctx).apply {
            background = rr(bg, radius)
            val inner = (boxDp * 0.5f).toInt()
            addView(ico(icon, inner, tint), FrameLayout.LayoutParams(dp(inner), dp(inner), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(dp(boxDp), dp(boxDp))
        }

    /** 行内开关：开为浅蓝轨道加主色滑块，关为灰轨道加灰滑块。 */
    fun toggle(checked: Boolean = false): Toggle = Toggle(ctx).apply {
        setCheckedSilently(checked)
    }

    fun dot(color: Int, sizeDp: Int = 10): View = View(ctx).apply {
        background = rr(color, 50)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    fun pill(text: String, fg: Int, bg: Int): TextView = t(text, Type.CAPTION, fg, Type.bold).apply {
        background = rr(bg, Shape.PILL)
        setPadding(dp(8), dp(4), dp(8), dp(4))
        // 胶囊按内容宽度，否则在竖排容器里会被拉满整行
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    /** 展开或收起一块内容：透明度加 6dp 上移，进入 200ms，退出 140ms，无回弹。 */
    fun reveal(v: View, show: Boolean) {
        val scale = runCatching {
            android.provider.Settings.Global.getFloat(
                ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
            )
        }.getOrDefault(1f)
        if (scale == 0f || !v.isAttachedToWindow) {
            v.animate().cancel()
            v.visibility = if (show) View.VISIBLE else View.GONE
            v.alpha = 1f
            v.translationY = 0f
            return
        }
        v.animate().cancel()
        if (show) {
            v.visibility = View.VISIBLE
            v.alpha = 0f
            v.translationY = -dp(6).toFloat()
            v.animate().alpha(1f).translationY(0f)
                .setDuration(Motion.STATE.toLong())
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        } else {
            v.animate().alpha(0f).translationY(-dp(4).toFloat())
                .setDuration(Motion.PRESS.toLong() + 20L)
                .withEndAction { v.visibility = View.GONE }
                .start()
        }
    }

    // ---------------------------------------------------------------- 容器

    /**
     * 页面外壳：竖向布局，处理状态栏与键盘的避让。
     *
     * 底部不避让导航栏，内容铺到屏幕底，手势条浮在其上；键盘弹出时仍然让位，
     * 否则粘贴通道时看不到输入内容。
     */
    fun page(): LinearLayout {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.surface)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        // 横向 16dp：再大整页会像缩在框里
        val pad = dp(Space.L)
        root.setPadding(pad, 0, pad, 0)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars()
                    or WindowInsetsCompat.Type.displayCutout()
                    or WindowInsetsCompat.Type.ime()
            )
            // 顶部避让状态栏，底部不避让导航栏；键盘弹出时仍让位
            v.setPadding(pad, bars.top, pad, 0)
            insets
        }
        return root
    }

    fun card(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = rr(p.card, Shape.CARD)
        setPadding(dp(Space.L), dp(Space.M), dp(Space.L), dp(Space.M))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(Space.M) }
    }

    fun divider(): View = View(ctx).apply {
        setBackgroundColor(p.hairline)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
        ).apply { topMargin = dp(Space.XS); bottomMargin = dp(Space.XS) }
    }

    /** 分组标题，一行小字；分组靠留白与字号区分，不加图标。 */
    fun section(text: String): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(2), dp(Space.XL), dp(2), dp(Space.S))
        addView(label(text))
    }

    fun spacer(): View = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, 0, 1f) }

    // ---------------------------------------------------------------- 行

    /**
     * 通用设置行，结构固定为：可选图标、标题与说明、可选右侧值、可选箭头。
     * 最小高度 48dp，上下各 8dp。
     */
    fun row(
        title: String,
        desc: String? = null,
        value: String? = null,
        icon: Ico? = null,
        chevron: Boolean = false,
        chevronDown: Boolean = false,
        onValue: ((TextView) -> Unit)? = null,
        onClick: (() -> Unit)? = null
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPadding(0, dp(6), 0, dp(6))
        // 行必须撑满卡片，否则带 weight 的中间列只量到自身宽度，说明文字被压成一列
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        if (onClick != null) {
            isClickable = true
            isFocusable = true
            background = ripple(if (dark) 0x26FFFFFF else 0x14000000, 10, null, mask = true)
            setOnClickListener { onClick() }
        }
        if (icon != null) addView(ico(icon, 22, p.muted).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(Space.M) }
        })
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(bodySm(title, if (onClick != null) p.ink else p.body))
        if (!desc.isNullOrEmpty()) col.addView(paragraph(desc, p.muted, Type.CAPTION).apply {
            setPadding(0, dp(2), 0, 0)
        })
        addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (!value.isNullOrEmpty()) {
            // 值控件由调用方持有；靠"取最后一个子 View 强转"拿它，加箭头后会拿到 ImageView 而崩溃
            val tv = bodySm(value, p.muted).apply { setPadding(dp(Space.S), 0, 0, 0) }
            onValue?.invoke(tv)
            addView(tv)
        }
        if (chevron) addView(this@Ui.chevron(down = chevronDown))
    }

    /** 单选行：左侧单选圈而非开关，选中项加粗表示当前选择。 */
    fun selectRow(
        title: String,
        desc: String?,
        selected: Boolean,
        icon: Ico? = null,
        onClick: () -> Unit
    ): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(0, dp(8), 0, dp(8))
            isClickable = true
            isFocusable = true
            background = ripple(if (dark) 0x1AFFFFFF else 0x0F000000, 10, null, mask = true)
            setOnClickListener { onClick() }
            if (icon != null) addView(ico(icon, 20, if (selected) p.primary else p.muted).apply {
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(Space.M) }
            })
            addView(FrameLayout(ctx).apply {
                addView(View(ctx).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (selected) p.primary else 0x00000000)
                        setStroke(dp(2), if (selected) p.primary else p.muted)
                    }
                }, FrameLayout.LayoutParams(dp(18), dp(18)))
                if (selected) addView(View(ctx).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(p.card)
                    }
                }, FrameLayout.LayoutParams(dp(6), dp(6), Gravity.CENTER))
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(Space.M) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(bodySm(title, p.ink).apply { if (selected) typeface = Type.bold })
            if (!desc.isNullOrEmpty()) col.addView(paragraph(desc, p.muted, Type.CAPTION).apply {
                setPadding(0, dp(2), 0, 0)
            })
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            contentDescription = title + if (selected) "，已选中" else ""
        }

    fun switchRow(title: String, desc: String? = null, sw: Toggle, icon: Ico? = null): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(0, dp(6), 0, dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            if (icon != null) addView(ico(icon).apply {
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(Space.M) }
            })
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(bodySm(title, p.ink))
            if (!desc.isNullOrEmpty()) col.addView(paragraph(desc, p.muted, Type.CAPTION).apply {
                setPadding(0, dp(2), 0, 0)
            })
            // 读屏只念"开/关"说明不了管什么，把标题和状态一起播报
            sw.stateDescription = title + "，" + if (sw.isChecked) "已开启" else "已关闭"
            // 整行可点，比小开关好按
            isClickable = true
            background = ripple(if (dark) 0x1AFFFFFF else 0x0F000000, 10, null, mask = true)
            setOnClickListener { sw.isChecked = !sw.isChecked }
            addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            sw.isClickable = false
            addView(sw)
        }

    // ---------------------------------------------------------------- 按钮

    private fun flatButton(text: String, fg: Int, bg: Int): Button = Button(ctx).apply {
        if (bg != 0x00000000) background = ripple(fg, Shape.BUTTON, rr(bg, Shape.BUTTON))
        this.text = text
        textSize = Type.BODY_SM
        setTextColor(fg)
        typeface = Type.bold
        if (bg == 0x00000000) background = null
        stateListAnimator = null
        minHeight = dp(48)
        isAllCaps = false
        setPadding(dp(Space.M), 0, dp(Space.M), 0)
    }

    /** 主行动按钮，一屏一个。 */
    fun primaryButton(text: String, onClick: () -> Unit): Button =
        flatButton(text, p.onPrimary, p.primary).apply {
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50)
            )
        }

    /** 次级行动按钮，用 tonal 填充。 */
    fun tonalButton(text: String, onClick: () -> Unit): Button =
        flatButton(text, p.onPrimaryContainer, p.primaryContainer).apply {
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
            ).apply { topMargin = dp(Space.S) }
        }

    /**
     * 带图标的次级按钮。
     *
     * 不用 Button 的 compoundDrawable：按钮内居中的文字旁，图标会被固定在内容左边，
     * 与文字分离。这里把图标和文字放进一条居中的 LinearLayout，整块一起居中。
     */
    inner class ActionButton(label: String, icon: Ico, onClick: () -> Unit) : FrameLayout(ctx) {
        private val iv = ico(icon, 18, p.onPrimaryContainer)
        private val tv = TextView(ctx).apply {
            text = label
            textSize = Type.BODY_SM
            typeface = Type.bold
            setTextColor(p.onPrimaryContainer)
        }

        init {
            background = ripple(p.onPrimaryContainer, Shape.BUTTON, rr(p.primaryContainer, Shape.BUTTON))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
            ).apply { topMargin = dp(Space.S) }
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                addView(iv)
                addView(tv, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = dp(Space.S) })
            }, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }

        fun set(label: String, icon: Ico) {
            tv.text = label
            val res = ctx.resources.getIdentifier(icon.file, "drawable", ctx.packageName)
            if (res != 0) iv.setImageResource(res) else iv.visibility = View.INVISIBLE
            iv.setColorFilter(p.onPrimaryContainer)
        }
    }

    fun actionButton(label: String, icon: Ico, onClick: () -> Unit): ActionButton =
        ActionButton(label, icon, onClick)

    fun textButton(text: String, onClick: () -> Unit): Button =
        flatButton(text, p.primary, 0x00000000).apply {
            // 文字按钮靠左，并排时不会漂到中间
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            background = null
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)
            )
        }

    /** 顶栏图标按钮：视觉 40dp，触控 48dp。 */
    fun iconButton(icon: Ico, tint: Int = p.ink, onClick: (View) -> Unit): FrameLayout =
        FrameLayout(ctx).apply {
            // 外层 48×48 承接触摸，内层 40×40 为视觉尺寸
            val tile = FrameLayout(ctx).apply {
                background = rr(p.primaryContainer, Shape.PILL)
                addView(ico(icon, 20, tint), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
            }
            addView(tile, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick(it) }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        }

    /** 提示条：一句话加一个动作，只在需要用户立刻处理时出现。 */
    fun notice(text: String, fg: Int, bg: Int, icon: Ico = Ico.INFO, onClick: (() -> Unit)? = null): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rr(bg, Shape.CARD)
            setPadding(dp(Space.L), dp(Space.M), dp(Space.L), dp(Space.M))
            addView(ico(icon, 18, fg).apply {
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(Space.M) }
            })
            addView(paragraph(text, fg, Type.CAPTION).apply { maxLines = 3 }, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ))
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                background = ripple(fg, Shape.CARD, rr(bg, Shape.CARD))
                setOnClickListener { onClick() }
            }
        }

    /** 设置页的“名称 → 当前值”行，值用次要色。 */
    fun kv(title: String, value: String): LinearLayout = row(title, value = value)

    fun headlineBlock(title: String, subtitle: String? = null): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(headline(title))
        if (!subtitle.isNullOrEmpty()) addView(paragraph(subtitle, p.muted).apply {
            setPadding(0, dp(6), 0, 0)
        })
    }
}
