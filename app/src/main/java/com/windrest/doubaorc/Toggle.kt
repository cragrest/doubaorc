package com.windrest.doubaorc

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.animation.DecelerateInterpolator
import android.widget.Switch
import androidx.core.graphics.ColorUtils

/**
 * 统一开关：自绘轨道与滑块，其余语义沿用 Switch。
 *
 * 不用系统 Switch 是因为它的轨道颜色取自主题的 colorControlActivated，在这套配色下
 * 开与关的轨道几乎同色。开态为主色实心轨道加白色滑块，关态为灰轨道加描边白滑块。
 * 触摸区 52×48dp，大于 44×26dp 的可见轨道；读屏仍念开/关，具体管什么由调用方补 stateDescription。
 */
class Toggle(ctx: Context) : Switch(ctx) {

    private val pal = Theme.palette(ctx)
    private val density = ctx.resources.displayMetrics.density

    private fun px(v: Float) = v * density

    private val trackOn = pal.primary
    // 关态轨道对白底需达 3:1，否则轨道边界不可辨（WCAG 1.4.11）
    private val trackOff = ColorUtils.blendARGB(pal.card, pal.muted, if (Theme.isDark(ctx)) 0.60f else 0.72f)
    private val thumbOn = pal.onPrimary
    private val thumbOff = pal.card
    private val strokeOff = pal.hairline

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = px(1f)
    }

    /** 0 为关，1 为开；中间值只出现在点击后的动画过程中。 */
    private var fraction = if (isChecked) 1f else 0f
    private var anim: ValueAnimator? = null

    private val trackRect = RectF()

    init {
        setShowText(false)
        isClickable = true
        isFocusable = true
        setPadding(0, 0, 0, 0)
        minimumWidth = 0
        minimumHeight = 0
        background = null
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(px(52f).toInt(), px(48f).toInt())
    }

    /**
     * 只在用户点击时回调，程序设值不回环。
     *
     * 用 setOnCheckedChangeListener 会让 bind() 改状态触发回调、回调又去改开关，
     * 形成自激循环。
     */
    var onUserToggle: ((Boolean) -> Unit)? = null

    /** 最近一次用户点击的时间与目标态，供 [setCheckedSilently] 判断谁说了算。 */
    private var userAt = 0L
    private var userTo = false

    override fun performClick(): Boolean {
        super.performClick()
        if (!isEnabled) return true
        // 不依赖 super 的翻转：目标态自算、落态自写，避免状态被两处逻辑各改一次
        val target = !isChecked
        userAt = System.currentTimeMillis()
        userTo = target
        applyState(target)
        onUserToggle?.invoke(target)
        return true
    }

    /** 只设值不播动画，用于列表复用和首帧绑定。 */
    fun setCheckedSilently(on: Boolean) {
        // 停服务、切副屏都是异步的：用户刚点关，紧接着的 bind() 可能仍读到旧状态。
        // 1.2 秒内以用户点击为准，超时后才接受程序回填。
        if (on != userTo && System.currentTimeMillis() - userAt < 1200) return
        applyState(on)
    }

    private fun applyState(on: Boolean) {
        anim?.cancel()
        fraction = if (on) 1f else 0f
        super.setChecked(on)
        invalidate()
    }

    override fun setChecked(checked: Boolean) {
        if (checked == isChecked) return
        anim?.cancel()
        val from = fraction
        val to = if (checked) 1f else 0f
        super.setChecked(checked)
        // 系统动画时长设为 0 时不补间
        val scale = android.provider.Settings.Global.getFloat(
            context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        )
        if (scale == 0f) {
            fraction = to
            invalidate()
            return
        }
        anim = ValueAnimator.ofFloat(from, to).apply {
            duration = 160
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                fraction = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val dim = if (isEnabled) 255 else 95
        val w = width.toFloat()
        val h = height.toFloat()
        val trackW = px(44f)
        val trackH = px(26f)
        val left = (w - trackW) / 2f
        val top = (h - trackH) / 2f

        trackPaint.color = ColorUtils.blendARGB(trackOff, trackOn, fraction)
        trackPaint.alpha = dim
        trackRect.set(left, top, left + trackW, top + trackH)
        canvas.drawRoundRect(trackRect, trackH / 2f, trackH / 2f, trackPaint)

        val thumbR = px(10f)
        val inset = px(3f)
        val cx = left + inset + thumbR + (trackW - (inset + thumbR) * 2f) * fraction
        val cy = h / 2f

        thumbPaint.color = ColorUtils.blendARGB(thumbOff, thumbOn, fraction)
        thumbPaint.alpha = dim
        canvas.drawCircle(cx, cy, thumbR, thumbPaint)
        // 关态白滑块压在灰轨道上，需要描边才分得清
        if (fraction < 1f) {
            strokePaint.color = ColorUtils.blendARGB(strokeOff, pal.card, fraction)
            strokePaint.alpha = ((1f - fraction) * dim).toInt()
            canvas.drawCircle(cx, cy, thumbR, strokePaint)
        }

        // 不可用时整块压暗而不是画成关态，否则会被误认为点一下就能开
    }
}
