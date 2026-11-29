package com.spacelens.app.ui

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/** 深浅主题模式。持久化在 SharedPreferences。 */
enum class ThemeMode(val stored: Int, val label: String) {
    SYSTEM(0, "跟随系统"),
    LIGHT(1, "浅色"),
    DARK(2, "深色");

    fun next(): ThemeMode = when (this) {
        SYSTEM -> LIGHT
        LIGHT -> DARK
        DARK -> SYSTEM
    }

    companion object {
        fun from(v: Int): ThemeMode = entries.firstOrNull { it.stored == v } ?: SYSTEM
    }
}

/**
 * FileLens 视觉 token 的 Android 侧唯一来源。
 * 所有自绘 View 读取 [palette]，禁止在 View 内散落十六进制颜色。
 */
data class Palette(
        val dark: Boolean,
        val bg: Int,
        val panel: Int,
        val panelSoft: Int,
        val panelSunken: Int,
        val text: Int,
        val text2: Int,
        val muted: Int,
        val line: Int,
        val lineStrong: Int,
        val brand: Int,
        val brand2: Int,
        val brandSoft: Int,
        val danger: Int,
        val ok: Int,
        val warn: Int,
        val bgGlow: Int,
        val scrim: Int,
        val category: IntArray,
) {
    fun colorFor(index: Int): Int = category[index % category.size]
}

/** FileLens 视觉圆角（dp）。卡片/列表/按钮只从这里取，不散落魔法数字。 */
object Radius {
    const val PANEL = 18f
    const val SM = 12f
    const val PILL = 999f
    const val S = 10
    const val M = 14
    const val L = 18
    const val XL = 28
}

/** 4pt 间距网格（dp）。 */
object Space {
    const val xs = 4
    const val s = 8
    const val m = 12
    const val l = 18
    const val xl = 24
    const val xxl = 36
}

/** 字号阶梯（sp）。 */
object Type {
    const val display = 28f
    const val title = 20f
    const val headline = 17f
    const val body = 15f
    const val caption = 13f
    const val mono = 15f
}

/**
 * 双层软阴影；深色主题改为顶部亮边 + 半透明描边。
 * 只在 Ui.card 这类新组件里使用，不迁移旧卡片。
 */
object Shadow {
    fun rest(): Drawable = ShadowDrawable(float = false)
    fun float(): Drawable = ShadowDrawable(float = true)
}

private class ShadowDrawable(private val float: Boolean) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        val p = Theme.palette
        val d = 1f
        rect.set(bounds.left + d, bounds.top + d, bounds.right - d, bounds.bottom - d)
        val radius = radiusPx()
        if (p.dark) {
            paint.clearShadowLayer()
            paint.style = Paint.Style.FILL
            paint.color = p.panel
            canvas.drawRoundRect(rect, radius, radius, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = strokePx()
            paint.color = p.line
            canvas.drawRoundRect(rect, radius, radius, paint)
            paint.style = Paint.Style.FILL
            paint.color = Theme.alpha(p.text, 26)
            canvas.drawRect(rect.left + radius, rect.top, rect.right - radius,
                    rect.top + strokePx(), paint)
        } else {
            paint.style = Paint.Style.FILL
            paint.color = p.panel
            if (float) {
                paint.setShadowLayer(blurPx(6f), 0f, offsetPx(2f), Theme.alpha(Theme.color.shadow, 15))
                canvas.drawRoundRect(rect, radius, radius, paint)
                paint.setShadowLayer(blurPx(32f), 0f, offsetPx(12f), Theme.alpha(Theme.color.shadow, 26))
                canvas.drawRoundRect(rect, radius, radius, paint)
            } else {
                paint.setShadowLayer(blurPx(2f), 0f, offsetPx(1f), Theme.alpha(Theme.color.shadow, 10))
                canvas.drawRoundRect(rect, radius, radius, paint)
                paint.setShadowLayer(blurPx(16f), 0f, offsetPx(6f), Theme.alpha(Theme.color.shadow, 15))
                canvas.drawRoundRect(rect, radius, radius, paint)
            }
            paint.clearShadowLayer()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = strokePx()
            paint.color = p.line
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private fun radiusPx(): Float = Radius.L * density()
    private fun strokePx(): Float = density()
    private fun density(): Float = Resources.getSystem().displayMetrics.density
    private fun blurPx(dp: Float): Float = dp * density()
    private fun offsetPx(dp: Float): Float = dp * density()
}

object Theme {

    val LIGHT = Palette(
            dark = false,
            bg = Color.rgb(0xF3, 0xF5, 0xFB).toInt(),
            panel = Color.rgb(255, 255, 255).toInt(),
            panelSoft = Color.rgb(0xF7, 0xF9, 0xFD).toInt(),
            panelSunken = Color.rgb(0xEE, 0xF1, 0xF8).toInt(),
            text = Color.rgb(0x0F, 0x17, 0x2A).toInt(),
            text2 = Color.rgb(0x33, 0x41, 0x55).toInt(),
            muted = Color.rgb(0x5F, 0x6E, 0x88).toInt(),
            line = Color.rgb(0xE7, 0xEB, 0xF4).toInt(),
            lineStrong = Color.rgb(0xD9, 0xE0, 0xEE).toInt(),
            brand = Color.rgb(0x4F, 0x46, 0xE5).toInt(),
            brand2 = Color.rgb(0x7C, 0x3A, 0xED).toInt(),
            brandSoft = Color.rgb(0xEE, 0xF0, 255).toInt(),
            danger = Color.rgb(0xE1, 0x1D, 0x48).toInt(),
            ok = Color.rgb(0x04, 0x78, 0x57).toInt(),
            warn = Color.rgb(0xB4, 0x53, 0x09).toInt(),
            bgGlow = Color.rgb(0xE9, 0xED, 255).toInt(),
            scrim = Color.argb(0x66, 0x0F, 0x17, 0x2A),
            category = intArrayOf(
                    Color.rgb(0xF5, 0x9E, 0x0B).toInt(), // 图片
                    Color.rgb(0xE1, 0x1D, 0x48).toInt(), // 视频
                    Color.rgb(0x8B, 0x5C, 0xF6).toInt(), // 音频
                    Color.rgb(0x3B, 0x82, 0xF6).toInt(), // 文档
                    Color.rgb(0x10, 0xB9, 0x81).toInt(), // 安装包
                    Color.rgb(0x0E, 0xA5, 0xE9).toInt(), // 压缩包
                    Color.rgb(0x8B, 0x97, 0xAD).toInt(), // 其他
            ),
    )

    private fun darkAlpha(base: Int, delta: Int): Int {
        val r = (Color.red(base) + delta).coerceIn(0, 255)
        val g = (Color.green(base) + delta).coerceIn(0, 255)
        val b = (Color.blue(base) + delta).coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    val DARK = Palette(
            dark = true,
            bg = Color.rgb(0x0B, 0x10, 0x20).toInt(),
            panel = Color.rgb(0x14, 0x1A, 0x2E).toInt(),
            panelSoft = Color.rgb(0x19, 0x20, 0x3A).toInt(),
            panelSunken = Color.rgb(0x10, 0x16, 0x27).toInt(),
            text = Color.rgb(0xEE, 0xF2, 255).toInt(),
            text2 = Color.rgb(0xB9, 0xC2, 0xDA).toInt(),
            muted = Color.rgb(0x7F, 0x8A, 0xA6).toInt(),
            line = Color.rgb(0x23, 0x2B, 0x45).toInt(),
            lineStrong = Color.rgb(0x2F, 0x39, 0x5A).toInt(),
            brand = Color.rgb(0x8B, 0x87, 255).toInt(),
            brand2 = Color.rgb(0xB1, 0x8C, 255).toInt(),
            brandSoft = Color.rgb(0x1E, 0x24, 0x50).toInt(),
            danger = Color.rgb(255, 0x6B, 0x8A).toInt(),
            ok = Color.rgb(0x10, 0xB9, 0x81).toInt(),
            warn = Color.rgb(0xF5, 0x9E, 0x0B).toInt(),
            bgGlow = Color.rgb(0x11, 0x18, 0x32).toInt(),
            scrim = Color.argb(0x99, 0x0B, 0x10, 0x20).toInt(),
            category = intArrayOf(
                    Color.rgb(0xFB, 0xBF, 0x24).toInt(),
                    Color.rgb(255, 0x6B, 0x8A).toInt(),
                    Color.rgb(0xB1, 0x8C, 255).toInt(),
                    Color.rgb(0x60, 0xA5, 0xFA).toInt(),
                    Color.rgb(0x34, 0xD3, 0x99).toInt(),
                    Color.rgb(0x38, 0xBD, 0xF8).toInt(),
                    Color.rgb(0x7F, 0x8A, 0xA6).toInt(),
            ),
    )
    @Volatile
    var mode: ThemeMode = ThemeMode.SYSTEM
        private set

    @Volatile
    var palette: Palette = LIGHT
        private set

    fun init(context: Context, mode: ThemeMode) {
        this.mode = mode
        palette = resolve(context, mode)
    }

    fun resolve(context: Context, mode: ThemeMode): Palette = when (mode) {
        ThemeMode.LIGHT -> LIGHT
        ThemeMode.DARK -> DARK
        ThemeMode.SYSTEM -> if (isSystemDark(context)) DARK else LIGHT
    }

    fun setMode(context: Context, mode: ThemeMode) {
        this.mode = mode
        palette = resolve(context, mode)
    }

    fun systemChanged(context: Context) {
        if (mode == ThemeMode.SYSTEM) palette = resolve(context, mode)
    }

    private fun isSystemDark(context: Context): Boolean {
        val ui = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return ui == Configuration.UI_MODE_NIGHT_YES
    }

    /** 语义别名：只指向已有色值，不新增色相。 */
    object color {
        val onBrand: Int get() = if (palette.dark) palette.text else palette.panel
        val mediaBg: Int get() = Color.rgb(0, 0, 0)
        val mediaText: Int get() = Color.rgb(255, 255, 255)
        val shadow: Int get() = Color.rgb(0, 0, 0)
        val icon: Int get() = palette.text2
    }

    fun alpha(color: Int, a: Int): Int = (color and 0x00FFFFFF) or ((a.coerceIn(0, 255)) shl 24)

    fun blend(from: Int, to: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * u).toInt()
        val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * u).toInt()
        val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * u).toInt()
        val a = (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * u).toInt()
        return Color.argb(a, r, g, b)
    }

    /** 层级明度：浅色每层 +8%，深色每层 -8%。 */
    fun level(color: Int, depth: Int): Int {
        val step = if (palette.dark) -8 else 8
        return darkAlpha(color, (depth.coerceIn(0, 6)) * step)
    }
}
