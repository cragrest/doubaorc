package com.windrest.doubaorc

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.util.TypedValue

/**
 * 设计令牌：颜色按角色命名，页面只引角色不写色值。
 *
 * 角色划分参照 Material 3，只保留实际用到的部分。明暗是两套独立的对比关系，
 * 不是把亮色整体压暗。
 */
class Palette(
    val surface: Int,
    val card: Int,
    val cardMuted: Int,
    val ink: Int,
    val body: Int,
    val muted: Int,
    val hairline: Int,
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val ok: Int,
    val okContainer: Int,
    val warn: Int,
    val warnContainer: Int,
    val error: Int,
    val errorContainer: Int,
    val heroTop: Int,
    val heroBottom: Int,
    val scrim: Int
)

object Theme {

    fun isDark(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

    fun palette(ctx: Context): Palette = if (isDark(ctx)) dark() else light()

    /** 亮色。次要文字 #5C6472 对白底 6.1:1，满足 AA；再淡的灰小字在户外看不清。 */
    fun light() = Palette(
        surface = 0xFFF4F5F7.toInt(),
        card = 0xFFFFFFFF.toInt(),
        cardMuted = 0xFFF7F8FA.toInt(),
        ink = 0xFF15171C.toInt(),
        body = 0xFF4A5160.toInt(),
        muted = 0xFF5C6472.toInt(),
        hairline = 0xFFE4E7ED.toInt(),
        primary = 0xFF2E4BD8.toInt(),
        onPrimary = 0xFFFFFFFF.toInt(),
        primaryContainer = 0xFFE6EBFF.toInt(),
        onPrimaryContainer = 0xFF1B2A78.toInt(),
        ok = 0xFF0E7A55.toInt(),
        okContainer = 0xFFE6F6EF.toInt(),
        warn = 0xFF8A5A08.toInt(),
        warnContainer = 0xFFFFF3DF.toInt(),
        error = 0xFFB3261E.toInt(),
        errorContainer = 0xFFFDECEA.toInt(),
        heroTop = 0xFFE9EEFC.toInt(),
        heroBottom = 0xFFF6F8FE.toInt(),
        scrim = 0x1F0B0D12
    )

    /** 暗色：底色压到近黑但不是纯黑，卡片比底高一档，靠"面"分层而不是靠阴影。 */
    fun dark() = Palette(
        surface = 0xFF0E1014.toInt(),
        card = 0xFF171A20.toInt(),
        cardMuted = 0xFF1F232B.toInt(),
        ink = 0xFFF3F5F9.toInt(),
        body = 0xFFC7CCD6.toInt(),
        muted = 0xFF9AA1AF.toInt(),
        hairline = 0xFF2A2F38.toInt(),
        primary = 0xFFAEBEFF.toInt(),
        onPrimary = 0xFF17204A.toInt(),
        primaryContainer = 0xFF232B4D.toInt(),
        onPrimaryContainer = 0xFFDCE3FF.toInt(),
        ok = 0xFF55D6A0.toInt(),
        okContainer = 0xFF12332A.toInt(),
        warn = 0xFFF5C06B.toInt(),
        warnContainer = 0xFF35280E.toInt(),
        error = 0xFFFFB4AB.toInt(),
        errorContainer = 0xFF3B1512.toInt(),
        heroTop = 0xFF171C28.toInt(),
        heroBottom = 0xFF12151C.toInt(),
        scrim = 0x66000000
    )
}

/**
 * 字号层级，只允许这几档。单位 sp，跟随系统字体缩放；写死 dp 的字在大字体设置下会被裁。
 */
object Type {
    const val DISPLAY = 26f
    const val HEADLINE = 21f
    const val TITLE = 16f
    const val BODY = 14f
    const val BODY_SM = 13f
    const val LABEL = 12f
    const val CAPTION = 11f
    const val NUMERIC = 15f

    /** 标准粗体是 700；原来用的 sans-serif-medium 只有 500，看着像"半粗"，标题压不住。 */
    val bold: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    val regular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val mono: Typeface = Typeface.MONOSPACE
}

/** 间距只有四档：4 贴边、8 组内、12 组件间、20 区块间。 */
object Space {
    const val XS = 4
    const val S = 8
    const val M = 12
    const val L = 16
    const val XL = 20
    const val XXL = 28
}

object Shape {
    const val CARD = 18
    const val BUTTON = 12
    const val PILL = 999
}

fun Context.spToPx(sp: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
