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

    /** 指示线位置。写入口唯一，顺手在 --ez fp 打开时逐次打点，供验收"逐帧单调不回中"。 */
    private var progress = 0f
        set(value) {
            field = value
            if (com.spacelens.app.debug.FrameProbe.enabled) {
                android.util.Log.d("FL-PROG", "p=" + String.format("%.3f", value))
            }
        }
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

    // 帧间复用：高亮已离散，labelPaint 的颜色只在选中项变化时改一次。
    private val labelPaint = Draw.text(context, 9.5f, Theme.palette.muted, medium = false)
    private var labelColor = Int.MIN_VALUE
    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val indicatorRect = RectF()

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

    /**
     * @param drivenByPager pager 正在做切页动画：本视图只更新离散 [selected]，
     *   [progress] 由 pager 的 onProgress 独占驱动。
     *   两个驱动源同时写 progress 会先到位再被拉回，就是"到位后又闪"。
     */
    fun setPage(index: Int, animate: Boolean, drivenByPager: Boolean = false) {
        val target = index.coerceIn(0, labels.size - 1)
        val same = target == selected
        selected = target
        if (drivenByPager) {
            // 切页期间不接受按压态，也绝不起指示器动画：progress 归 pager 独占。
            pressAnim?.cancel()
            pressAnim = null
            pressIndex = -1
            pressScale = 1f
            pressAlpha = 1f
            indicatorAnim?.cancel()
            indicatorAnim = null
            invalidate()
            return
        }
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
        // 切页期间不接受按压态，避免 pressAnim 与指示器插值叠加造成非目标项闪烁。
        pressAnim?.cancel()
        pressAnim = null
        pressIndex = -1
        pressScale = 1f
        pressAlpha = 1f
        probeFlicker()
        probeHighlights()
        val scale = if (com.spacelens.app.debug.FrameProbe.noIndicator) 0f
                else Motion.animationScale(this)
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
        if (!com.spacelens.app.debug.FrameProbe.noShadow) {
            Draw.softShadow(canvas, capsule, radius, d)
        }
        // 实验 A 已撤回：胶囊恢复 235（低透明度不是抖动来源）。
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
            // 高亮离散：只看 selected，不看 progress —— 跨页跳转时中间页签不会依次点亮。
            val isSel = i == selected
            val pressed = pressIndex == i
            val color = if (isSel) selectedColor else Theme.palette.muted
            val textColor = if (isSel) selectedText else Theme.palette.muted
            // 图标尺寸/描边固定：选中只靠颜色 + 短线 + 文字变亮，不再连续缩放（那是跳动的来源）。
            val size = 18f * d
            val stroke = 1.5f * d
            val alpha = if (pressed) (255 * pressAlpha).toInt() else 255
            canvas.save()
            if (pressed) canvas.scale(pressScale, pressScale, cx, capsule.centerY())
            Draw.icon(canvas, icons[i], Math.round(cx).toFloat(),
                    Math.round(capsule.top + 0.32f * barH).toFloat(),
                    size, Theme.alpha(color, alpha), stroke)
            val label = labels[i]
            if (labelColor != textColor || labelPaint.alpha != alpha) {
                labelPaint.color = textColor
                labelPaint.alpha = alpha
                labelColor = textColor
            }
            canvas.drawText(label,
                    Math.round(cx - labelPaint.measureText(label) / 2f).toFloat(),
                    Math.round(capsule.top + 0.79f * barH).toFloat(), labelPaint)
            canvas.restore()
        }
        // 指示器：一条线按 progress 连续移动，只属于当前/目标之间，不点亮经过的页签。
        val indicatorX = contentLeft() + iw * (progress + 0.5f)
        indicatorRect.set(indicatorX - 8f * d, capsule.top + 0.57f * barH,
                indicatorX + 8f * d, capsule.top + 0.605f * barH)
        indicatorPaint.color = selectedColor
        canvas.drawRoundRect(indicatorRect, 1f * d, 1f * d, indicatorPaint)
    }

    /** 逐帧记录 5 个页签的高亮布尔值（只在 --ez fp true 时开）。 */
    private fun probeHighlights() {
        if (!com.spacelens.app.debug.FrameProbe.enabled) return
        val start = android.os.SystemClock.uptimeMillis()
        val cb = object : android.view.Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                val t = android.os.SystemClock.uptimeMillis() - start
                val flags = labels.indices.joinToString(",") { if (it == selected) "1" else "0" }
                android.util.Log.d("FL-HL", "t=$t sel=$selected flags=[$flags]")
                if (t < 400) android.view.Choreographer.getInstance().postFrameCallback(this)
            }
        }
        android.view.Choreographer.getInstance().postFrameCallback(cb)
    }

    internal fun probeProgress(): Float = progress
    internal fun probePressAlpha(): Float = pressAlpha

    /** MainActivity 注入，供 ACTION_DOWN 时提前起帧采样（停在动画之前）。 */
    internal var probeWindow: android.view.Window? = null

    /** 胶囊在窗口坐标里的矩形，供 PixelCopy 采样真实窗口。 */
    internal fun capsuleWindowRect(): android.graphics.Rect {
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val gap = barH * 0.25f
        return android.graphics.Rect(
                (loc[0] + Draw.dp(context, 16f)).toInt(),
                (loc[1] + height - gap - barH).toInt(),
                (loc[0] + width - Draw.dp(context, 16f)).toInt(),
                (loc[1] + height - gap).toInt())
    }

    private fun pressDown(index: Int) {
        if (index < 0) return
        if (com.spacelens.app.debug.FrameProbe.noPress) return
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
        pressAnim = Motion.tween(MotionDurations.PRESS, Ease::softOut, { t ->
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

    private val probeHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var probeGen = 0

    /** P0#1 取证：切页前基线 + 切页后 0/40/80/160/240ms 各采一次自身绘制，记录 5 个页签亮度（仅 Debug）。 */
    private fun probeFlicker() {
        if (!com.spacelens.app.BuildConfig.DEBUG) return
        val w = width
        val h = height
        if (w <= 0 || h <= 0 || barH <= 0f) return
        val gen = ++probeGen
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val start = android.os.SystemClock.uptimeMillis()
        fun sample(label: String) {
            canvas.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR)
            draw(canvas)
            val iw = itemWidth()
            val top = h - barH * 0.95f
            val bottom = top + barH * 0.42f
            val sb = StringBuilder()
            for (i in labels.indices) {
                val left = contentLeft() + iw * i
                var sum = 0L
                var n = 0
                var x = left + iw * 0.2f
                while (x < left + iw * 0.8f) {
                    var y = top
                    while (y < bottom) {
                        val c = bmp.getPixel(x.toInt().coerceIn(0, w - 1),
                                y.toInt().coerceIn(0, h - 1))
                        sum += (c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)
                        n++
                        y += 4f
                    }
                    x += 4f
                }
                sb.append(if (n > 0) sum / n else 0).append(' ')
            }
            android.util.Log.d("FL-P0",
                    "tp $label el=${android.os.SystemClock.uptimeMillis() - start} lum=$sb")
        }
        sample("pre")
        for (t in longArrayOf(0L, 40L, 80L, 160L, 240L)) {
            probeHandler.postDelayed({
                if (gen == probeGen) sample("t=$t")
            }, t)
        }
        // 无条件回收：过期代的采样回调会先判 gen 再绘制，不会用到已回收的位图。
        probeHandler.postDelayed({ bmp.recycle() }, 400L)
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
                // 探针提前到按下时启动：第一帧落在指示器动画开始之前。
                val pw = probeWindow
                if (com.spacelens.app.debug.FrameProbe.enabled && pw != null) {
                    com.spacelens.app.debug.FrameProbe.start(pw, capsuleWindowRect()) {
                        "collapse=-- prog=%.2f pressA=%.2f".format(
                                probeProgress(), probePressAlpha())
                    }
                }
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
