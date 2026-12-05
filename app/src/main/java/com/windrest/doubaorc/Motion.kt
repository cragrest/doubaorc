package com.windrest.doubaorc

import android.content.Context
import android.provider.Settings
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator

/**
 * 动效时长与曲线的唯一出处。
 *
 * 按改动范围分档：120ms 用于按下反馈，200ms 用于状态变化，260ms 用于整屏切换，
 * 退场比进场短一档。缓动只有一条主曲线（decelerate 1.7）；回弹只用于手势取消后的复位。
 */
object Motion {
    const val PRESS = 120
    const val STATE = 200
    const val PAGE_IN = 260
    const val PAGE_OUT = 180

    fun decel(power: Float = 1.7f): Interpolator = DecelerateInterpolator(power)

    fun reduce(ctx: Context): Boolean = try {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    } catch (_: Throwable) {
        false
    }

    /** 系统关动画时返回 0，让所有 animate() 直接落到终态。 */
    fun duration(ctx: Context, ms: Int): Long = if (reduce(ctx)) 0L else ms.toLong()
}
