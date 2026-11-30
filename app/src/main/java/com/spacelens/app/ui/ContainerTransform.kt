package com.spacelens.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ScrollView
import kotlin.math.abs
import kotlin.math.max

/**
 * 一级 → 二级的"容器形变"（container transform），设置页 5 个入口共用。
 *
 * 进度的唯一真值是 [Motion.ProgressAnim.progress]（0=收起，1=展开）：
 * 正向 apple、反向 `Ease.mirror(apple)`，打断按剩余距离折算时长，不重置端点。
 * 由 progress 同时推出：壳 bounds、圆角、内容 alpha——正反同一段代码，不可能不对称。
 *
 * 角色：二级页形变（MotionDurations.PAGE 350ms / Ease.apple）。
 * 内容淡入窗口：progress 0.55→1（`(p-0.55)/0.45`），反向自动镜像。
 *
 * 几何上只画不排：壳是铺满 overlay 的自绘 View，每帧只画一个插值出来的圆角矩形，
 * 不 layout、不 requestLayout；内容容器固定全屏尺寸，只改 alpha。
 */
class ContainerTransform(
        private val host: ViewGroup,
        /** 目标矩形：宿主坐标系下的"整页"区域（已扣掉状态栏）。 */
        private val target: Rect,
        /** 起始矩形：被点行在宿主坐标系下的位置。 */
        private val from: Rect,
        private val onShown: () -> Unit,
        private val onClosed: () -> Unit,
) {

    companion object {
        /** 内容开始淡入的 progress（20%）。 */
        const val CONTENT_FROM = 0.2f
        private const val CORNER_DP = 8f
    }

    private val ctx: Context = host.context
    private val d = ctx.resources.displayMetrics.density
    private val overlay = FrameLayout(ctx)
    private val shell = ShellView(ctx)
    private val contentHolder = ScrollView(ctx)

    /** 0=收起，1=展开；正向/反向都只改它。 */
    private var progress = 0f
    /**
     * 进度动画器：progress 是唯一真值；正向 apple、反向自动 mirror(apple)；
     * 打断按剩余距离折算时长。角色 = 二级页形变（SHEET 260ms）。
     */
    private val anim = Motion.ProgressAnim(
            onFrame = { applyFrame() },
            durationMs = { MotionDurations.PAGE },
            ease = Ease::inOut,
    )
    private var content: View? = null
    private var disposed = false
    /** 是否已真正 open：init 里的首帧不算收回完成。 */
    private var everOpened = false
    /** 是否处在 close() 之后的收回阶段：只有这时 p/target 归 0 才算收回完成。 */
    private var closing = false
    private var openedNotified = false
    private val cur = RectF()
    /** 当前圆角（px）：壳绘制和 overlay 的 outline 都用它。 */
    private var curRadius = 0f

    init {
        overlay.clipChildren = true
        overlay.clipToOutline = true
        overlay.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) {
                o.setRoundRect(0, 0, v.width, v.height, curRadius)
            }
        }
        shell.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        contentHolder.isFillViewport = true
        contentHolder.overScrollMode = View.OVER_SCROLL_NEVER
        contentHolder.isNestedScrollingEnabled = false
        contentHolder.layoutParams = FrameLayout.LayoutParams(
                target.width().coerceAtLeast(1), target.height().coerceAtLeast(1))
        overlay.addView(shell)
        overlay.addView(contentHolder)
        overlay.elevation = 0f
        val lp = FrameLayout.LayoutParams(target.width().coerceAtLeast(1),
                target.height().coerceAtLeast(1))
        lp.leftMargin = target.left
        lp.topMargin = target.top
        host.addView(overlay, lp)
        applyFrame()
    }

    /** 打开：把 [page] 搬进全屏内容容器，壳从行矩形长成整页，内容在后半程淡入。 */
    fun open(page: View) {
        closing = false
        everOpened = true
        if (disposed) return
        if (content == null) {
            content = page
            page.alpha = 0f
            contentHolder.addView(page, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        contentHolder.isNestedScrollingEnabled = false
        anim.animateTo(1f)
    }

    /** 收回（也用于打断正向）：同一条 progress 反向走，曲线自动 mirror。 */
    fun close() {
        closing = true
        if (disposed) return
        contentHolder.isNestedScrollingEnabled = false
        anim.animateTo(0f)
    }

    /** 唯一的一帧计算：bounds、圆角、内容 alpha 全部由 progress 推出。 */
    private fun applyFrame() {
        val p = anim.progress
        lerpRect(from, target, p, cur)
        // from/target 都在 host 坐标系里，而 overlay 本身已按 target 左上角定位，
        // 所以壳的绘制坐标必须减掉这个偏移 —— 否则整体下移一个 target.top，
        // 静止后那条 1dp 描边会横在页面中间（短内容页尤其明显，像"卡在框线上"）。
        cur.offset(-target.left.toFloat(), -target.top.toFloat())
        curRadius = CORNER_DP * d * (1f - p)
        shell.setRect(cur, curRadius)
        content?.alpha = ((p - CONTENT_FROM) / (1f - CONTENT_FROM)).coerceIn(0f, 1f)
        if (p >= 0.999f) {
            if (!openedNotified) {
                openedNotified = true
                contentHolder.isNestedScrollingEnabled = true
                onShown()
            }
        } else if (p <= 0.001f && anim.target <= 0.001f && !disposed && everOpened && closing) {
            // 不能在帧回调里拆 View，推到下一轮消息
            overlay.post {
                if (!disposed) {
                    dispose()
                    onClosed()
                }
            }
        }
    }

    /** 只摘掉 overlay，不回调（宿主/页面销毁兜底）。 */
    fun dispose() {
        if (disposed) return
        disposed = true
        anim.stop()
        contentHolder.isNestedScrollingEnabled = false
        content?.alpha = 1f
        (content?.parent as? ViewGroup)?.removeView(content)
        host.removeView(overlay)
    }

    fun isOpen(): Boolean = anim.progress >= 0.999f && !disposed

    private fun lerpRect(a: Rect, b: Rect, t: Float, out: RectF) {
        out.set(
                a.left + (b.left - a.left) * t,
                a.top + (b.top - a.top) * t,
                a.right + (b.right - a.right) * t,
                a.bottom + (b.bottom - a.bottom) * t)
    }

    /** 铺满 overlay 的壳：每帧只画一个插值出来的圆角矩形，没有任何 layout。 */
    private class ShellView(context: Context) : View(context) {
        private val dd = resources.displayMetrics.density
        private val rect = RectF()
        private var radius = 0f
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1f, 1f * dd)
        }

        fun setRect(r: RectF, radiusPx: Float) {
            rect.set(r)
            radius = radiusPx.coerceAtLeast(0f)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val p = Theme.palette
            fill.color = p.bg
            stroke.color = p.line
            canvas.drawRoundRect(rect, radius, radius, fill)
            // 停到位（radius 归零）后不再描边：此时壳就是整页，描边只会留下一条
            // 贴着页面边缘的 1px 线，视觉上像页面被框住。
            if (radius > 0.5f) canvas.drawRoundRect(rect, radius, radius, stroke)
        }
    }
}
