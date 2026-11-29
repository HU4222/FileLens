package com.spacelens.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** 底部胶囊页签：Canvas 自绘，指示器跟手 + 弹簧收口。 */
class TabBar(context: Context) : View(context) {

    private val labels = arrayOf("空间", "搜索", "清理", "传输", "设置")
    private val icons = arrayOf(Icon.TREE, Icon.SEARCH, Icon.TRASH, Icon.SHIELD, Icon.SETTINGS)

    var selected: Int = 0
        private set

    var onSelect: ((Int) -> Unit)? = null

    private var progress = 0f
    private var pressIndex = -1
    private var pressScale = 1f
    private var pressAlpha = 1f
    private var pressAnim: Motion.Animation? = null
    private var indicatorAnim: Motion.Animation? = null
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        isClickable = true
    }

    /**
     * 胶囊高度按屏宽自适应，不再写死 72dp。
     *
     * 参考比例取自 411dp 宽（模拟器）上观感最好的 72dp：72 / 379 ≈ 0.19。
     * 窄屏（如 361dp 的 PKR110）算出来约 62dp，视觉比例与模拟器一致，
     * 不会像固定 72dp 那样显得"又矮又胖"。
     */
    private var barH = 0f

    private fun computeBarH(w: Int): Float {
        val capsuleW = w - 2 * Draw.dp(context, 16f)
        return (capsuleW * 0.19f).coerceIn(Draw.dp(context, 56f), Draw.dp(context, 72f))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        barH = computeBarH(w)
        // 离底间距沿用 72:18 的比例（0.25），视图高度 = 胶囊 + 间距。
        setMeasuredDimension(w, (barH * 1.25f).toInt())
    }

    private fun contentLeft(): Float = Draw.dp(context, 16f)
    private fun contentRight(): Float = width - Draw.dp(context, 16f)
    private fun itemWidth(): Float = (contentRight() - contentLeft()) / labels.size

    fun setPage(index: Int, animate: Boolean) {
        val target = index.coerceIn(0, labels.size - 1)
        val same = target == selected
        selected = target
        if (!animate) {
            if (same && indicatorAnim != null) return
            indicatorAnim?.cancel()
            indicatorAnim = null
            progress = target.toFloat()
            invalidate()
            return
        }
        indicatorAnim?.cancel()
        indicatorAnim = null
        val scale = Motion.animationScale(this)
        if (scale <= 0f) {
            progress = target.toFloat()
            invalidate()
        } else {
            val from = progress
            indicatorAnim = Motion.tween((MotionDurations.INDICATOR * scale).toInt(),
                    Ease::softOut, { t ->
                progress = from + (target - from) * t
                invalidate()
            }, {
                progress = target.toFloat()
                invalidate()
                indicatorAnim = null
            })
        }
    }

    /** 跟手：pager 拖动/收口时实时移动指示器。 */
    fun setSwipeProgress(p: Float) {
        if (indicatorAnim != null) return
        progress = p.coerceIn(0f, (labels.size - 1).toFloat())
        invalidate()
    }

    fun finishSwipe(index: Int) {
        selected = index.coerceIn(0, labels.size - 1)
        // 点击切页时让 setPage 的 180ms 动画继续跑完；只有手势拖动才直接对齐。
        if (indicatorAnim == null) {
            progress = selected.toFloat()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0) return
        val p = Theme.palette
        val d = resources.displayMetrics.density
        val dark = p.dark
        if (barH <= 0f) barH = computeBarH(width)
        val gap = barH * 0.25f
        val capsule = RectF(
                Draw.dp(context, 16f),
                height - gap - barH,
                width - Draw.dp(context, 16f),
                height - gap,
        )
        val radius = barH / 2f
        Draw.softShadow(canvas, capsule, radius, d)
        Glass.draw(canvas, capsule, radius, dark,
                Theme.alpha(p.panel, 235), density = d)
        canvas.drawRoundRect(capsule, radius, radius,
                Draw.fill(Color.argb(31, 18, 18, 28)))
        canvas.drawLine(capsule.left + radius, capsule.top + 0.5f * d,
                capsule.right - radius, capsule.top + 0.5f * d,
                Draw.stroke(Color.argb(20, 255, 255, 255), 1f * d))

        val iw = itemWidth()
        val off = IntArray(2)
        getLocationOnScreen(off)
        com.spacelens.app.debug.ControlRegistry.clear("tabbar")
        val selectedColor = Theme.palette.brand2
        val selectedText = Theme.palette.text
        for (i in labels.indices) {
            val cx = contentLeft() + iw * (i + 0.5f)
            com.spacelens.app.debug.ControlRegistry.put("tabbar", "tab:" + labels[i],
                    labels[i], RectF(cx - iw / 2f + off[0], capsule.top + off[1],
                    cx + iw / 2f + off[0], capsule.bottom + off[1]))
            val k = 1f - abs(progress - i).coerceIn(0f, 1f)
            val pressed = pressIndex == i
            val color = Theme.blend(Theme.palette.muted, selectedColor, k)
            val textColor = Theme.blend(Theme.palette.muted, selectedText, k)
            val size = (18f + 2f * k) * d
            val stroke = (1.5f + 0.5f * k) * d
            val alpha = if (pressed) (255 * pressAlpha).toInt() else 255
            canvas.save()
            if (pressed) canvas.scale(pressScale, pressScale, cx, capsule.centerY())
            Draw.icon(canvas, icons[i], cx, capsule.top + 0.32f * barH,
                    size, Theme.alpha(color, alpha), stroke)
            if (k > 0.01f) {
                val line = RectF(cx - 8f * d, capsule.top + 0.57f * barH,
                        cx + 8f * d, capsule.top + 0.605f * barH)
                canvas.drawRoundRect(line, 1f * d, 1f * d,
                        Draw.fill(Theme.alpha(selectedColor, (255 * k).toInt())))
            }
            val tp = Draw.text(context, 9.5f, textColor, medium = k > 0.5f)
            tp.alpha = alpha
            val label = labels[i]
            canvas.drawText(label, cx - tp.measureText(label) / 2f,
                    capsule.top + 0.79f * barH, tp)
            canvas.restore()
        }
    }

    private fun pressDown(index: Int) {
        if (index < 0) return
        pressAnim?.cancel()
        pressIndex = index
        pressScale = 0.96f
        pressAlpha = 0.85f
        invalidate()
    }

    private fun releasePress() {
        if (pressIndex < 0) return
        val fromScale = pressScale
        val fromAlpha = pressAlpha
        pressAnim?.cancel()
        pressAnim = Motion.tween(130, Ease::softOut, { t ->
            pressScale = fromScale + (1f - fromScale) * t
            pressAlpha = fromAlpha + (1f - fromAlpha) * t
            invalidate()
        }, {
            pressIndex = -1
            pressScale = 1f
            pressAlpha = 1f
            invalidate()
        })
    }

    private fun indexAt(x: Float): Int {
        val iw = itemWidth()
        if (iw <= 0f) return -1
        val i = ((x - contentLeft()) / iw).toInt()
        return if (i in labels.indices) i else -1
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                moved = false
                pressDown(indexAt(event.x))
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && (Math.abs(event.x - downX) > slop ||
                                Math.abs(event.y - downY) > slop)) {
                    moved = true
                    releasePress()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val idx = indexAt(event.x)
                if (!moved && idx >= 0 && idx == indexAt(downX)) {
                    onSelect?.invoke(idx)
                }
                releasePress()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                releasePress()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
