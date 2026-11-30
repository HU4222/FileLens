package com.spacelens.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 四页横向容器：拖动 1:1 跟手，松手按速度/位置吸附。
 * 页面全部常驻，切换只改 scrollX，避免 Fragment 生命周期与重建开销。
 */
class SwipePager(context: Context) : ViewGroup(context) {

    var onProgress: ((Float) -> Unit)? = null
    var onPageChanged: ((Int) -> Unit)? = null
    var onDragStateChanged: ((Boolean) -> Unit)? = null
    /** 只裁剪绘制，不缩高度：背景仍铺满，内容止于胶囊顶部。 */
    var clipBottomPx: Int = 0

    var currentPage: Int = 0
        private set

    /**
     * 本次落位是否来自手指拖动。
     * 手势落位时目标页在拖动过程中已经完整显示过，落位后再播一次入场（alpha 0→1）
     * 就是"手指一松整页闪一下"。调用方据此跳过入场动画。
     */
    var lastSettleFromGesture: Boolean = false
        private set

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat() * 1.5f
    private var downX = 0f
    private var downY = 0f
    private var downScroll = 0
    private var dragging = false
    private var anim: Motion.Animation? = null
    private var velocity: VelocityTracker? = null
    private var targetPage = 0
    private var lastW = 0

    init {
        isChildrenDrawingOrderEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        // 悬浮球在页面顶部方向有少量外溢，不要裁掉第 4 颗。
        clipChildren = false
    }

    fun setCurrent(index: Int, animate: Boolean) {
        val target = index.coerceIn(0, childCount - 1)
        targetPage = target
        lastSettleFromGesture = false
        val to = target * width
        anim?.cancel()
        anim = null          // 取消后必须清空：anim == null 是所有"静止"判断的唯一依据
        showAllPages()
        if (!animate || width == 0) {
            scrollX = to
            currentPage = target
            updatePageTransforms()
            applySettledVisibility()
            onPageChanged?.invoke(target)
            onProgress?.invoke(target.toFloat())
            return
        }
        val from = scrollX.toFloat()
        val duration = (settleDuration(from, to.toFloat(), 0f) * Motion.animationScale(this)).toInt()
        android.util.Log.d("FL-SETTLE", "total=$duration mode=setCurrent")
        anim = Motion.tween(duration, Ease::apple, { t ->
            scrollX = (from + (to - from) * t).roundToInt()
            onProgress?.invoke(scrollX / width.toFloat())
            updatePageTransforms()
        }, {
            currentPage = target
            onProgress?.invoke(target.toFloat())
            updatePageTransforms()
            // 动画结束必须把 anim 清掉：applySettledVisibility / onLayout 的静止判断都以 anim == null 为门，
            // 不清就会永远停在"动画中"，可见窗口与兜底对齐从此失效。
            anim = null
            applySettledVisibility()
            onPageChanged?.invoke(target)
        })
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            child.measure(
                    MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
            )
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        val save = canvas.save()
        if (clipBottomPx > 0) canvas.clipRect(0, 0, width, clipBottomPx)
        super.dispatchDraw(canvas)
        // 页面内容全部画完后，再盖一层底部淡出；不依赖兄弟 View 的 z 序。
        val fadeH = 82f * resources.displayMetrics.density
        val bg = Theme.palette.bg
        val paint = Paint().apply {
            shader = LinearGradient(0f, height - fadeH, 0f, height.toFloat(),
                    intArrayOf(Color.TRANSPARENT, Theme.alpha(bg, 217), bg),
                    floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, height - fadeH, width.toFloat(), height.toFloat(), paint)
        canvas.restoreToCount(save)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        for (i in 0 until childCount) {
            getChildAt(i).layout(i * w, 0, (i + 1) * w, h)
        }
        // 宽度变化（旋转/分屏）：旧几何作废，取消动画并直接对齐目标页。
        if (w != lastW) {
            lastW = w
            anim?.cancel()
            anim = null
            currentPage = targetPage
            scrollX = targetPage * w
            updatePageTransforms()
            applySettledVisibility()
            return
        }
        // 动画/拖拽过程中绝不把 scrollX 拽回旧页；只在静止时用目标页兜底对齐。
        if (anim == null && !dragging && scrollX != targetPage * w) {
            scrollX = targetPage * w
        }
        updatePageTransforms()
        if (anim == null && !dragging && scrollX == targetPage * w) {
            applySettledVisibility()
        }
    }

    private fun horizontalDrag(dx: Float, dy: Float): Boolean =
            abs(dx) > slop && abs(dx) > abs(dy) * 1.2f

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                downScroll = scrollX
                dragging = false
                anim?.cancel()
                anim = null
                // B1：按下不再把所有页翻成 VISIBLE —— 那会让 4 页内容整屏重录，
                // 用户看到的就是"手指一拖就闪一下"。邻居页由 updateVisibleWindow 常驻。
            }
            MotionEvent.ACTION_MOVE -> {
                if (horizontalDrag(ev.x - downX, ev.y - downY)) {
                    dragging = true
                    onDragStateChanged?.invoke(true)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (velocity == null) velocity = VelocityTracker.obtain()
        velocity?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                downScroll = scrollX
                anim?.cancel()
                anim = null
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                var dx = downX - ev.x
                var target = downScroll + dx
                val max = (childCount - 1) * width.toFloat()
                if (target < 0f) target *= 0.35f
                if (target > max) target = max + (target - max) * 0.35f
                // 一次手势拖过一整页才会露出第二邻居：把可见窗口跟着挪，不要全开。
                if (width > 0 && abs(target - currentPage * width.toFloat()) > width) {
                    updateVisibleWindow((target / width).roundToInt().coerceIn(0, childCount - 1))
                }
                scrollX = target.roundToInt()
                updatePageTransforms()
                val progress = if (width > 0) scrollX.toFloat() / width else 0f
                onProgress?.invoke(progress.coerceIn(0f, (childCount - 1).toFloat()))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                var page = if (width > 0) (scrollX.toFloat() / width).roundToInt() else currentPage
                velocity?.computeCurrentVelocity(1000)
                val vx = velocity?.xVelocity ?: 0f
                if (abs(vx) > minFling) {
                    page = if (vx < 0) currentPage + 1 else currentPage - 1
                }
                page = page.coerceIn(0, childCount - 1)
                lastSettleFromGesture = true
                settleTo(page, if (ev.actionMasked == MotionEvent.ACTION_UP) vx else 0f)
                velocity?.recycle()
                velocity = null
                if (dragging) {
                    dragging = false
                    onDragStateChanged?.invoke(false)
                }
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun settleTo(page: Int, velocityX: Float) {
        targetPage = page
        val from = scrollX.toFloat()
        val to = (page * width).toFloat()
        val duration = (settleDuration(from, to, velocityX) * Motion.animationScale(this)).toInt()
        anim?.cancel()
        anim = null
        // B1：拖回原页（没换页）走轻量路径 —— 只把 scrollX 动回原位，
        // 不切可见性、不重算其它页变换、不触发 onPageChanged。
        // 整页可见性翻转会让同一块内容被画两遍（差一帧），用户看到的就是撕裂。
        if (page == currentPage) {
            android.util.Log.d("FL-SETTLE", "total=$duration mode=settleSame v=${velocityX.toInt()}")
            settleBackSamePage(from, to, duration)
            return
        }
        android.util.Log.d("FL-SETTLE", "total=$duration mode=settleTo v=${velocityX.toInt()}")
        // 目标页必然是邻居页，它一直是 VISIBLE；这里只把"新邻居"提前开出来，
        // 放在动画开始而不是结束，避免动画最后一帧整页重录。
        updateVisibleWindow(page)
        anim = Motion.tween(duration, Ease::apple, { t ->
            scrollX = (from + (to - from) * t).roundToInt()
            onProgress?.invoke(scrollX / width.toFloat())
            updatePageTransforms()
        }, {
            currentPage = page
            onProgress?.invoke(page.toFloat())
            updatePageTransforms()
            anim = null
            applySettledVisibility()
            onPageChanged?.invoke(page)
        })
    }

    /** 同页回弹：只动 scrollX，顺带把本页在拖动中被动过的 alpha/位移收回去。 */
    private fun settleBackSamePage(from: Float, to: Float, duration: Int) {
        val cur = if (currentPage in 0 until childCount) getChildAt(currentPage) else null
        val fromAlpha = cur?.alpha ?: 1f
        val fromY = cur?.translationY ?: 0f
        if (from == to) {
            cur?.alpha = 1f
            cur?.translationY = 0f
            onProgress?.invoke(currentPage.toFloat())
            return
        }
        anim = Motion.tween(duration, Ease::apple, { t ->
            scrollX = (from + (to - from) * t).roundToInt()
            cur?.alpha = fromAlpha + (1f - fromAlpha) * t
            cur?.translationY = fromY * (1f - t)
            onProgress?.invoke(if (width > 0) scrollX / width.toFloat() else currentPage.toFloat())
        }, {
            scrollX = to.roundToInt()
            cur?.alpha = 1f
            cur?.translationY = 0f
            anim = null
            onProgress?.invoke(currentPage.toFloat())
        })
    }

    /** 点按固定 350ms（对齐 UINavigationController）；手势按距离/速度，240..380ms。 */
    private fun settleDuration(from: Float, to: Float, velocityX: Float): Int {
        if (velocityX == 0f) return 350
        val distance = abs(to - from)
        val speed = maxOf(abs(velocityX), 800f)
        return (distance / speed * 1000f).roundToInt().coerceIn(240, 380)
    }

    /** 动画/拖动期间所有页可见；停稳后只保留当前页与左右邻居。 */
    private fun showAllPages() {
        for (i in 0 until childCount) getChildAt(i).visibility = VISIBLE
    }

    /**
     * 停稳后的可见窗口 = 当前页 + 左右各一页。
     * B1：邻居必须常驻 VISIBLE —— 只留当前页的话，手指一动就得把邻居从
     * INVISIBLE 翻成 VISIBLE（整页重新录制 display list），那一帧就是"拖动必闪一下"；
     * 而且拖动露出的那一条也会是空白。更远的页保持 INVISIBLE，避免它们白跑 invalidate。
     */
    private fun updateVisibleWindow(page: Int) {
        for (i in 0 until childCount) {
            getChildAt(i).visibility = if (abs(i - page) <= 1) VISIBLE else INVISIBLE
        }
    }

    private fun applySettledVisibility() {
        val page = currentPage
        // 延后一帧再隐藏旧页：等新页完成这一帧的绘制，避免短空档。
        post {
            if (anim == null && !dragging && currentPage == page && scrollX == page * width) {
                updateVisibleWindow(page)
            }
        }
    }

    /** 页面切换：只做 6dp 上移 + 淡入，不缩放、不做 3D。 */
    private fun updatePageTransforms() {
        if (width <= 0) return
        val progress = scrollX.toFloat() / width
        val d = resources.displayMetrics.density
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val delta = i - progress
            val ad = abs(delta).coerceIn(0f, 1f)
            child.scaleX = 1f
            child.scaleY = 1f
            child.translationY = 6f * d * ad
            // 只给"正在过渡"的页降 alpha；已经整页出画的页保持 1f，
            // 否则它会一直挂着一层半透明离屏 layer（视口外的页白占内存与合成时间）。
            child.alpha = if (ad >= 1f) 1f else (1f - 0.25f * ad)
        }
    }

    override fun onDetachedFromWindow() {
        anim?.cancel()
        velocity?.recycle()
        velocity = null
        super.onDetachedFromWindow()
    }
}
