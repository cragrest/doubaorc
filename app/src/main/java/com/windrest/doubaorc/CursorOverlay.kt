package com.windrest.doubaorc

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import kotlin.math.hypot
import kotlin.math.min

/**
 * 执行落点光标：把每一步点在哪、从哪滑过来画给用户看。
 *
 * 与桌面端的三点差别：移动端位移按距离给时长，上限 160ms；触摸屏没有悬停态，
 * 用拖影表示来向；长期驻留，所以 Paint 与 Path 全部复用，只重绘变化区域。
 * 层挂在无障碍服务上（TYPE_ACCESSIBILITY_OVERLAY），FLAG_NOT_TOUCHABLE，不截获触摸。
 */
class CursorOverlay(private val service: AccessibilityService) {

    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private val view = CursorView(service)

    private var params: WindowManager.LayoutParams? = null
    private var attached = false
    private val density = service.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val reduceMotion: Boolean
        get() = Settings.Global.getFloat(
            service.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) == 0f

    fun setEnabled(on: Boolean) {
        if (on) attachInternal() else detachInternal()
    }

    fun isAttached() = attached

    private fun attachInternal(): Boolean {
        if (attached) return true
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
        return try {
            wm.addView(view, p)
            params = p
            attached = true
            view.wake()
            true
        } catch (t: Throwable) {
            attached = false
            false
        }
    }

    private fun detachInternal() {
        if (!attached) return
        try {
            wm.removeView(view)
        } catch (_: Throwable) {
        }
        attached = false
    }

    /** 移动到落点；label 以胶囊跟随，说明这一步在做什么。 */
    fun tap(x: Float, y: Float, label: String? = null) {
        if (!attached) return
        main.post { view.moveTo(x, y, label, reduceMotion) { view.press(x, y) } }
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Int, label: String? = null) {
        if (!attached) return
        main.post { view.drag(x1, y1, x2, y2, durationMs, label, reduceMotion) }
    }

    fun hide() {
        if (!attached) return
        main.post { view.fadeOut() }
    }

    fun destroy() = detachInternal()

    /** 画布内容：落点、拖影、按下涟漪、步骤标签。 */
    private class CursorView(ctx: Context) : View(ctx) {

        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG)
        private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val hudBg = Paint(Paint.ANTI_ALIAS_FLAG)
        private val hudText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 11f * resources.displayMetrics.scaledDensity
            typeface = Typeface.DEFAULT_BOLD
        }
        private val hudRect = RectF()

        private val pos = PointF(-1000f, -1000f)
        private val trail = ArrayList<PointF>(32)
        private val dragFrom = PointF(-1000f, -1000f)
        private var dragOn = false
        private var dragAlpha = 0f
        /** 拖影透明度：点完就归零，否则那条线会一直挂在屏上，只是变淡。 */
        private var trailAlpha = 1f
        private val loc = IntArray(2)
        private var offX = 0f
        private var offY = 0f
        private var offsetDone = false
        private var rippleR = 0f
        private var rippleAlpha = 0f
        private var pressScale = 1f
        private var visible = true
        private var label = ""
        private var labelAlpha = 0f
        private var idleAlpha = 1f

        private val d: Float get() = resources.displayMetrics.density
        private val radius = 7f * d

        private val idle = Runnable {
            ValueAnimator.ofFloat(1f, 0.28f).apply {
                duration = 600
                addUpdateListener { idleAlpha = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        init {
            dot.color = Color.parseColor("#4C6FFF")
            ring.color = Color.parseColor("#4C6FFF")
            ring.style = Paint.Style.STROKE
            ring.strokeWidth = 2f * d
            trailPaint.color = Color.parseColor("#4C6FFF")
            trailPaint.strokeCap = Paint.Cap.ROUND
            hudBg.color = Color.parseColor("#2B3244")
            hudText.color = Color.WHITE
        }

        /** 有动作时恢复不透明度并重置空闲计时。 */
        fun wake() {
            visible = true
            idleAlpha = 1f
            removeCallbacks(idle)
            postDelayed(idle, 9000)
            invalidate()
        }

        /** 按距离插值，时长夹在 90–160ms。 */
        fun moveTo(x: Float, y: Float, text: String? = null, reduce: Boolean = false, then: (() -> Unit)? = null) {
            wake()
            text?.let { showLabel(it) }
            val fromX = if (pos.x < -900f) x else pos.x
            val fromY = if (pos.y < -900f) y else pos.y
            val dist = hypot(x - fromX, y - fromY)

            if (reduce || dist < d * 2f) {
                pos.set(x, y)
                pushTrail(x, y)
                invalidate()
                then?.invoke()
                return
            }

            val ms = (90 + (dist / d) * 4f).toLong().coerceIn(90L, 160L)
            val anim = ValueAnimator.ofFloat(0f, 1f)
            anim.duration = ms
            // 1.6 比标准减速收得更早，末段贴近目标
            anim.interpolator = DecelerateInterpolator(1.6f)
            anim.addUpdateListener {
                val t = it.animatedFraction
                val nx = fromX + (x - fromX) * t
                val ny = fromY + (y - fromY) * t
                dirty(pos.x, pos.y)
                pos.set(nx, ny)
                pushTrail(nx, ny)
                dirty(nx, ny)
            }
            anim.addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    pos.set(x, y)
                    pushTrail(x, y)
                    invalidate()
                    then?.invoke()
                }
            })
            anim.start()
        }

        /** 按下：点先缩到 0.55 再弹回，配一圈涟漪。幅度小到看不见就等于没反馈。 */
        fun press(x: Float, y: Float) {
            val s = ValueAnimator.ofFloat(1f, 0.55f, 1f)
            s.duration = 220
            s.addUpdateListener {
                pressScale = it.animatedValue as Float
                dirty(x, y, 40f * d)
                invalidate()
            }
            s.start()

            val r = ValueAnimator.ofFloat(0f, 1f)
            r.duration = 460
            r.addUpdateListener {
                val t = it.animatedFraction
                rippleR = (6f + 38f * t) * d
                rippleAlpha = (1f - t) * (1f - t) * 0.9f
                dirty(x, y, 50f * d)
                invalidate()
            }
            r.addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    rippleAlpha = 0f
                    fadeTrail()
                    invalidate()
                }
            })
            r.start()
        }

        /** 拖动：滑到起点，沿路径出尾，落点补涟漪，尾随后消散。 */
        fun drag(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Int, text: String?, reduce: Boolean) {
            wake()
            text?.let { showLabel(it) }
            if (reduce) {
                pos.set(x2, y2)
                pushTrail(x2, y2)
                invalidate()
                return
            }
            moveTo(x1, y1, null, false) {
                trail.clear()
                dragFrom.set(x1, y1)
                dragAlpha = 0.9f
                dragOn = true
                val ms = durationMs.toLong().coerceIn(90L, 700L)
                val anim = ValueAnimator.ofFloat(0f, 1f)
                anim.duration = ms
                anim.interpolator = DecelerateInterpolator(1.2f)
                anim.addUpdateListener {
                    val t = it.animatedFraction
                    val nx = x1 + (x2 - x1) * t
                    val ny = y1 + (y2 - y1) * t
                    dirty(pos.x, pos.y, 46f * d)
                    pos.set(nx, ny)
                    invalidate()
                }
                anim.addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        press(x2, y2)
                        fadeDrag()
                    }
                })
                anim.start()
            }
        }

        private fun fadeDrag() {
            ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 320
                addUpdateListener {
                    dragAlpha = it.animatedValue as Float
                    if (it.animatedFraction >= 0.99f) dragOn = false
                    invalidate()
                }
                start()
            }
        }

        fun showLabel(t: String) {
            label = t
            if (labelAlpha < 0.05f) {
                ValueAnimator.ofFloat(labelAlpha, 1f).apply {
                    duration = 140
                    addUpdateListener { labelAlpha = it.animatedValue as Float; invalidate() }
                    start()
                }
            } else {
                labelAlpha = 1f
                invalidate()
            }
            removeCallbacks(labelFade)
            postDelayed(labelFade, 1600)
        }

        private val labelFade = Runnable {
            ValueAnimator.ofFloat(labelAlpha, 0f).apply {
                duration = 200
                addUpdateListener { labelAlpha = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        fun fadeOut() {
            visible = false
            invalidate()
        }

        private fun pushTrail(x: Float, y: Float, cap: Int = 18) {
            trail.add(PointF(x, y))
            while (trail.size > cap) trail.removeAt(0)
            trailAlpha = 1f
        }

        /**
         * 拖影散掉。
         *
         * 原来只靠 idleAlpha 统一变淡到 0.28，那条从上一落点连过来的线就一直留在屏幕上——
         * 用户看到的是"点完还有一道影子不消失"。这里让它自己淡到零并清空点序列。
         */
        private fun fadeTrail() {
            if (trail.size <= 1) { trail.clear(); return }
            ValueAnimator.ofFloat(trailAlpha, 0f).apply {
                duration = 420
                addUpdateListener {
                    trailAlpha = it.animatedValue as Float
                    invalidate()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) {
                        trail.clear()
                        dragOn = false
                        invalidate()
                    }
                })
                start()
            }
        }

        private fun dirty(x: Float, y: Float, pad: Float = 44f * d) {
            invalidate((x - pad).toInt(), (y - pad).toInt(), (x + pad).toInt(), (y + pad).toInt())
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            // 无障碍报的坐标是屏幕坐标，画布却是这个浮层窗口自己的坐标。
            // 窗口只要没有真正贴到屏幕原点（带刘海/状态栏的机器上很常见），
            // 画出来的点就会整体偏一段——用户看到的是"光标比实际点的位置低一截"。
            if (!offsetDone) {
                getLocationOnScreen(loc)
                offX = loc[0].toFloat()
                offY = loc[1].toFloat()
                offsetDone = true
            }
            if (offX != 0f || offY != 0f) canvas.translate(-offX, -offY)
            if (!visible) return
            if (pos.x < -900f) return

            val am = idleAlpha

            // 拖影：一条直线，起点到当前落点。点序列连出来会呈锯齿，屏幕上像碎屑。
            val lineFrom = when {
                dragOn -> dragFrom
                trail.size > 1 -> trail.first()
                else -> null
            }
            if (lineFrom != null) {
                val alpha = if (dragOn) dragAlpha else trailAlpha * am * 0.55f
                trailPaint.color = Color.parseColor("#4C6FFF")
                trailPaint.strokeCap = Paint.Cap.ROUND
                trailPaint.strokeWidth = 7f * d
                trailPaint.alpha = (alpha * 0.18f * 255).toInt()
                canvas.drawLine(lineFrom.x, lineFrom.y, pos.x, pos.y, trailPaint)
                trailPaint.strokeWidth = 2.4f * d
                trailPaint.alpha = (alpha * 0.75f * 255).toInt()
                canvas.drawLine(lineFrom.x, lineFrom.y, pos.x, pos.y, trailPaint)
            }

            // 涟漪
            if (rippleAlpha > 0.01f) {
                ring.alpha = (rippleAlpha * am * 220).toInt()
                ring.strokeWidth = min(3.2f * d, 2f * d + rippleR / 60f)
                canvas.drawCircle(pos.x, pos.y, rippleR, ring)
            }

            // 落点：外圈柔光、实心点、白芯
            val r = radius * pressScale
            dot.color = Color.parseColor("#4C6FFF")
            dot.style = Paint.Style.FILL
            dot.alpha = (am * 0.22f * 255).toInt()
            canvas.drawCircle(pos.x, pos.y, r * 2.4f, dot)

            dot.alpha = (am * 0.88f * 255).toInt()
            canvas.drawCircle(pos.x, pos.y, r, dot)

            dot.color = Color.WHITE
            dot.alpha = (am * 0.95f * 255).toInt()
            canvas.drawCircle(pos.x, pos.y, r * 0.36f, dot)

            // 标签：默认在右上，贴边翻到左侧，上边放不下翻到下方
            if (labelAlpha > 0.02f && label.isNotEmpty()) {
                val textW = hudText.measureText(label)
                val padH = 8f * d
                val padV = 5f * d
                val w = textW + padH * 2
                val h = hudText.textSize + padV * 2
                var left = pos.x + 18f * d
                var top = pos.y - 34f * d
                if (left + w > width - 6f * d) left = pos.x - 18f * d - w
                if (top < 6f * d) top = pos.y + 22f * d
                hudRect.set(left, top, left + w, top + h)
                hudBg.alpha = (labelAlpha * am * 0.82f * 255).toInt()
                canvas.drawRoundRect(hudRect, h / 2f, h / 2f, hudBg)
                hudText.alpha = (labelAlpha * am * 255).toInt()
                canvas.drawText(label, left + padH, top + padV + hudText.textSize * 0.82f, hudText)
            }
        }
    }
}
