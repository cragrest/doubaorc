package com.windrest.doubaorc

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import kotlin.math.min

/**
 * 顶部状态胶囊：一个呼吸圆点加一行字，任务结束自行消失。
 *
 * 用 TYPE_ACCESSIBILITY_OVERLAY 而不是 SYSTEM_ALERT_WINDOW：后者要用户再单独授权一次，
 * 前者随无障碍服务存在，不额外要权限。整层不接收触摸。
 */
class ProgressOverlay(private val service: AccessibilityService) {

    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private val view = Pill(service)

    private var params: WindowManager.LayoutParams? = null
    private var attached = false
    private var visible = false

    fun setEnabled(on: Boolean) {
        if (on) attach() else { detach(); }
    }

    fun update(text: String) {
        if (!attached) return
        main.post {
            view.text = text
            view.measureNow()
            if (!visible) show()
            view.invalidate()
        }
    }

    fun hide() {
        if (!attached || !visible) return
        visible = false
        main.post {
            view.animate().alpha(0f).translationY(-view.height.toFloat())
                .setDuration(180).withEndAction { view.visibility = View.GONE }.start()
        }
    }

    private fun show() {
        visible = true
        view.visibility = View.VISIBLE
        view.alpha = 0f
        view.translationY = -view.measuredHeight.toFloat()
        view.animate().alpha(1f).translationY(0f)
            .setDuration(220).setInterpolator(DecelerateInterpolator(1.4f)).start()
    }

    private fun attach() {
        if (attached) return
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (14 * service.resources.displayMetrics.density).toInt()
        }
        try {
            wm.addView(view, p)
            params = p
            attached = true
        } catch (_: Throwable) {
            attached = false
        }
    }

    private fun detach() {
        if (!attached) return
        runCatching { wm.removeView(view) }
        attached = false
        visible = false
    }

    fun destroy() = detach()

    private class Pill(ctx: Context) : View(ctx) {
        var text: String = ""
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val d = resources.displayMetrics.density

        init {
            bg.color = Color.parseColor("#F22B3244")
            txt.color = Color.WHITE
            txt.textSize = 12.5f * resources.displayMetrics.scaledDensity
            txt.typeface = android.graphics.Typeface.DEFAULT_BOLD
            dotPaint.color = Color.parseColor("#7CE0A8")
            visibility = View.GONE
        }

        fun measureNow() = requestLayout()

        // WindowManager 拿不到内容的测量结果，视图必须自己报宽高，否则量出来是 0
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val w = (txt.measureText(text) + 46f * d).toInt()
            setMeasuredDimension(w, (32 * d).toInt())
        }

        override fun onDraw(canvas: Canvas) {
            val h = height.toFloat()
            val w = width.toFloat()
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, h / 2f, h / 2f, bg)
            // 呼吸点：表示任务仍在进行
            canvas.drawCircle(16f * d, h / 2f, 3.6f * d, dotPaint)
            canvas.drawText(text, 26f * d, h / 2f - (txt.descent() + txt.ascent()) / 2f, txt)
        }
    }
}
