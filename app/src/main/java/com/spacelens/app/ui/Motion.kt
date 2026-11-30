package com.spacelens.app.ui

import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Choreographer
import android.view.View
import android.view.ViewTreeObserver
import java.util.WeakHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp

object Ease {
    /** 仅限跟手：拖拽进度直连手指、进度条、进度环。跟手不许有缓动。 */
    fun linear(t: Float): Float = t

    @Deprecated("见 docs/MOTION.md，改用 apple/softOut/linear")
    fun outCubic(t: Float): Float {
        val u = 1f - t
        return 1f - u * u * u
    }

    /** 出场曲线：先慢后快，避免关闭/消失拖沓。 */
    @Deprecated("见 docs/MOTION.md，改用 apple/softOut/linear")
    fun inCubic(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * x
    }

    /** 位置互换：两端缓，中段快。 */
    @Deprecated("见 docs/MOTION.md，改用 apple/softOut/linear")
    fun inOutSoft(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return if (x < 0.5f) 4f * x * x * x
        else 1f - (-2f * x + 2f).let { it * it * it } / 2f
    }
    @Deprecated("见 docs/MOTION.md，改用 apple/softOut/linear")
    fun inOutCubic(t: Float): Float =
            if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).let { it * it * it } / 2f
    @Deprecated("见 docs/MOTION.md，改用 apple/softOut/linear")
    fun outExpo(t: Float): Float = if (t >= 1f) 1f else 1f - exp((-10f * t)).toFloat()

    /**
     * 时间反演：g(x) = 1 - f(1 - x)。
     * 正向用 f，反向就用 mirror(f)，天然对称；不要手写 softIn / appleIn。
     */
    fun mirror(f: (Float) -> Float): (Float) -> Float = { x ->
        1f - f(1f - x.coerceIn(0f, 1f))
    }

    /**
     * FileLens 曲线：cubic-bezier(0.22, 0.9, 0.3, 1)。
     * 三次贝塞尔求值，不用 outCubic 近似。
     */
    fun softOut(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        var lo = 0f
        var hi = 1f
        repeat(12) {
            val mid = (lo + hi) / 2f
            if (bezier(mid, 0.22f, 0.3f) < x) lo = mid else hi = mid
        }
        return bezier((lo + hi) / 2f, 0.9f, 1f)
    }

    /**
     * 苹果系统导航转场近似：cubic-bezier(0.1878, 0.0023, 0.5399, 0.9629)。
     * 逆向实测值，用于切页；不是弹性曲线，无过冲。
     */
    fun apple(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        var lo = 0f
        var hi = 1f
        repeat(12) {
            val mid = (lo + hi) / 2f
            if (bezier(mid, 0.1878f, 0.5399f) < x) lo = mid else hi = mid
        }
        return bezier((lo + hi) / 2f, 0.0023f, 0.9629f)
    }

    /**
     * 容器转场：两端慢、中段快（cubic-bezier(0.42,0,0.58,1)，iOS UIView 默认 ease-in-out）。
     */
    fun inOut(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        var lo = 0f
        var hi = 1f
        repeat(12) {
            val mid = (lo + hi) / 2f
            if (bezier(mid, 0.42f, 0.58f) < x) lo = mid else hi = mid
        }
        return bezier((lo + hi) / 2f, 0f, 1f)
    }

    private fun bezier(t: Float, p1: Float, p2: Float): Float {
        val u = 1f - t
        return 3f * u * u * t * p1 + 3f * u * t * t * p2 + t * t * t
    }
}

/** 动效时长（ms）：只允许在这里出现，页面/控件不散落时长。 */
object MotionDurations {
    /** 对齐 UINavigationController 的 0.35s。 */
    const val PAGE = 350
    /** 页面入场（内容层，比整页略快）。 */
    const val ENTER = 300
    const val ITEM = 240
    const val SHEET = 260
    const val FADE = 180
    const val PRESS = 150
    const val INDICATOR = 220
    /** 下拉刷新回位。 */
    const val REFRESH = 260
}

/**
 * 全应用唯一帧时钟（PRD 7.1）。所有动画都挂在这里，禁止每个动画各起 ValueAnimator。
 * 只在有监听者时运行，空闲时自动停表。
 */
object FrameStats {
    private const val CAP = 240
    private val samples = FloatArray(CAP)
    private var count = 0
    private var index = 0
    private var slowRun = 0

    @Volatile var degraded = false
        private set

    fun record(dtMs: Float) {
        samples[index] = dtMs
        index = (index + 1) % CAP
        if (count < CAP) count++
        if (dtMs > 24f) slowRun++ else slowRun = 0
        if (slowRun >= 5) degraded = true
        // P2#6：>32ms 的极端帧带场景名落日志，便于定位 2781ms 这类尖峰。
        if (dtMs > 32f && com.spacelens.app.BuildConfig.DEBUG) {
            android.util.Log.d("FL-FRAME", "slow dt=" + dtMs.toInt() + " scene=" + Motion.scene)
        }
    }

    fun avgMs(): Float {
        if (count == 0) return 0f
        var sum = 0f
        for (i in 0 until count) sum += samples[i]
        return sum / count
    }

    fun p95Ms(): Float {
        if (count == 0) return 0f
        val a = samples.copyOf(count)
        a.sort()
        return a[((count - 1) * 0.95f).toInt()]
    }

    fun longFrames(): Int {
        var n = 0
        for (i in 0 until count) if (samples[i] > 32f) n++
        return n
    }

    fun fps(): Float {
        val avg = avgMs()
        return if (avg > 0f) 1000f / avg else 0f
    }

    fun reset() {
        count = 0
        index = 0
        slowRun = 0
        degraded = false
    }
}

object Motion {

    enum class Budget { NORMAL, REDUCED, OFF }

    @Volatile var budget: Budget = Budget.NORMAL

    /** 当前页面名，只用于慢帧日志定位（P2#6）。 */
    @Volatile var scene: String = ""

    /** 供未来的多段编排使用；本阶段只定接口。 */
    data class Step(
            val durationMs: Int = MotionDurations.ITEM,
            val delayMs: Int = 0,
            val easing: (Float) -> Float = Ease::softOut,
            val update: (Float) -> Unit = {},
    ) {
        companion object {
            fun delay(ms: Int): Step = Step(durationMs = 0, delayMs = ms)
        }
    }

    fun sequence(vararg steps: Step): Animation {
        val list = steps.toList()
        val listener = object : FrameListener {
            private var index = 0
            private var waitMs = list.firstOrNull()?.delayMs?.toFloat() ?: 0f
            private var elapsed = 0f

            override fun onFrame(frameTimeNanos: Long, dtMs: Float): Boolean {
                if (budget == Budget.OFF) {
                    list.forEach { it.update(1f) }
                    return false
                }
                if (index >= list.size) return false
                val step = list[index]
                if (waitMs > 0f) {
                    waitMs -= dtMs
                    return true
                }
                if (step.durationMs <= 0) {
                    step.update(1f)
                    index++
                    waitMs = list.getOrNull(index)?.delayMs?.toFloat() ?: 0f
                    elapsed = 0f
                    return index < list.size
                }
                elapsed += dtMs
                val t = (elapsed / step.durationMs).coerceIn(0f, 1f)
                step.update(if (budget == Budget.REDUCED) t else step.easing(t))
                if (t >= 1f) {
                    step.update(1f)
                    index++
                    waitMs = list.getOrNull(index)?.delayMs?.toFloat() ?: 0f
                    elapsed = 0f
                }
                return index < list.size
            }
        }
        return add(listener) {
            list.forEach { it.update(1f) }
        }
    }

    fun parallel(vararg steps: Step): Animation {
        val list = steps.toList()
        val listener = object : FrameListener {
            private val elapsed = FloatArray(list.size)
            private var done = 0

            override fun onFrame(frameTimeNanos: Long, dtMs: Float): Boolean {
                if (budget == Budget.OFF) {
                    list.forEach { it.update(1f) }
                    return false
                }
                for (i in list.indices) {
                    if (elapsed[i] < 0f) continue
                    val step = list[i]
                    elapsed[i] += dtMs
                    val active = elapsed[i] - step.delayMs
                    if (active < 0f) continue
                    val t = if (step.durationMs <= 0) 1f
                    else (active / step.durationMs).coerceIn(0f, 1f)
                    step.update(if (budget == Budget.REDUCED) t else step.easing(t))
                    if (t >= 1f) {
                        step.update(1f)
                        elapsed[i] = -1f
                        done++
                    }
                }
                return done < list.size
            }
        }
        return add(listener) {
            list.forEach { it.update(1f) }
        }
    }

    fun scrollLinked(host: View, range: IntRange, progress: (Float) -> Unit) {
        val key = host
        val entry = scrollLinks.getOrPut(key) { ScrollLink(host) }
        entry.consumers.add(progress)
        entry.range = range
        entry.ensureListener()
    }

    private class ScrollLink(val host: View) {
        val consumers = ArrayList<(Float) -> Unit>()
        var range = 0..1
        private val listener = ViewTreeObserver.OnScrollChangedListener {
            val start = range.first
            val span = (range.last - start).coerceAtLeast(1)
            val offset = scrollOffset(host)
            val p = ((offset - start).toFloat() / span).coerceIn(0f, 1f)
            consumers.toList().forEach { it(p) }
        }

        fun ensureListener() {
            host.viewTreeObserver.removeOnScrollChangedListener(listener)
            host.viewTreeObserver.addOnScrollChangedListener(listener)
        }
    }

    private val scrollLinks = WeakHashMap<View, ScrollLink>()

    private fun scrollOffset(host: View): Int {
        if (host is android.widget.AbsListView) {
            val first = host.firstVisiblePosition
            val child = host.getChildAt(0) ?: return 0
            return first * child.height - child.top
        }
        return host.scrollY
    }

    private val sharedRects = HashMap<String, RectF>()

    fun registerSharedElement(view: View, key: String) {
        val r = android.graphics.Rect()
        view.getGlobalVisibleRect(r)
        sharedRects[key] = RectF(r.left.toFloat(), r.top.toFloat(),
                r.right.toFloat(), r.bottom.toFloat())
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                sharedRects.remove(key)
            }
        })
    }

    fun sharedElementRect(key: String): RectF? = sharedRects[key]?.let {
        RectF(it.left, it.top, it.right, it.bottom)
    }

    fun clearSharedElements() = sharedRects.clear()

    fun springApprox(
            from: Float,
            to: Float,
            velocity: Float = 0f,
            update: (Float) -> Unit,
    ): Animation {
        if (budget != Budget.NORMAL) {
            update(to)
            return add(object : FrameListener {
                override fun onFrame(frameTimeNanos: Long, dtMs: Float): Boolean = false
            })
        }
        val lambda = 9f
        val omega = (18f + abs(velocity) * 0.01f).coerceAtMost(32f)
        val l = object : FrameListener {
            private var start = -1L
            override fun onFrame(frameTimeNanos: Long, dtMs: Float): Boolean {
                if (start < 0) start = frameTimeNanos
                val t = (frameTimeNanos - start) / 1_000_000_000f
                val value = to + (from - to) * exp(-lambda * t) * cos(omega * t)
                update(value)
                if (t > 1.2f && abs(value - to) < 0.01f) {
                    update(to)
                    return false
                }
                return t < 1.5f
            }
        }
        return add(l) { update(to) }
    }

    @Volatile var powerSave = false

    private val viewAnimations = WeakHashMap<View, Animation>()
    private const val STAGGER_STEP = 20L
    private const val ENTER_SHIFT_DP = 8

    fun enter(view: View) {
        cancelView(view)
        val scale = animationScale(view)
        if (com.spacelens.app.BuildConfig.DEBUG) {
            android.util.Log.d("FL-ENTER",
                    "start v=${view.javaClass.simpleName} scale=$scale budget=$budget")
        }
        if (scale <= 0f) {
            view.alpha = 1f
            view.translationY = 0f
            return
        }
        view.alpha = 0f
        val shift = if (budget == Budget.REDUCED) 0f else dp(view, ENTER_SHIFT_DP).toFloat()
        view.translationY = shift
        val a = tween((MotionDurations.ENTER * scale).toInt(), Ease::apple, { t ->
            view.alpha = t
            view.translationY = (1f - t) * shift
        }, {
            view.alpha = 1f
            view.translationY = 0f
            viewAnimations.remove(view)
            if (com.spacelens.app.BuildConfig.DEBUG) {
                android.util.Log.d("FL-ENTER", "end v=${view.javaClass.simpleName}")
            }
        })
        viewAnimations[view] = a
    }

    fun exit(view: View) {
        cancelView(view)
        val scale = animationScale(view)
        if (scale <= 0f) {
            view.alpha = 0f
            view.translationY = dp(view, ENTER_SHIFT_DP).toFloat()
            return
        }
        val start = view.alpha
        val shift = view.translationY
        val delta = if (budget == Budget.REDUCED) 0f else dp(view, ENTER_SHIFT_DP).toFloat()
        // 出场 = 入场的反向，用 softOut 的时间反演（不是自己挑一条"看起来像"的曲线）
        val a = tween((MotionDurations.FADE * scale).toInt(), Ease.mirror(Ease::softOut), { t ->
            view.alpha = start * (1f - t)
            view.translationY = shift + delta * t
        }, {
            view.alpha = 0f
            viewAnimations.remove(view)
        })
        viewAnimations[view] = a
    }

    fun pressable(view: View) {
        if (budget != Budget.NORMAL) return
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    cancelView(v)
                    val scale = animatorScale(v)
                    if (scale > 0f) {
                        val a = tween((MotionDurations.PRESS * scale).toInt(), Ease::softOut,
                                { t -> v.scaleX = 1f - 0.03f * t; v.scaleY = v.scaleX })
                        viewAnimations[v] = a
                    }
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    cancelView(v)
                    val scale = animatorScale(v)
                    if (scale <= 0f) {
                        v.scaleX = 1f
                        v.scaleY = 1f
                    } else {
                        val a = tween((MotionDurations.PRESS * scale).toInt(), Ease::softOut,
                                { t -> v.scaleX = 0.97f + 0.03f * t; v.scaleY = v.scaleX })
                        viewAnimations[v] = a
                    }
                }
            }
            false
        }
    }

    fun stagger(views: List<View>) {
        views.take(6).forEachIndexed { i, view ->
            view.postDelayed({ enter(view) }, i * STAGGER_STEP)
        }
    }

    fun animationScale(view: View): Float = when (budget) {
        Budget.OFF -> 0f
        Budget.REDUCED -> animatorScale(view) * 0.5f
        Budget.NORMAL -> animatorScale(view) * if (FrameStats.degraded) 0.5f else 1f
    }

    private fun cancelView(view: View) {
        viewAnimations.remove(view)?.cancel()
    }

    private fun animatorScale(view: View): Float = try {
        Settings.Global.getFloat(view.context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    } catch (_: Throwable) {
        1f
    }

    private fun dp(view: View, v: Int): Float =
            v * view.resources.displayMetrics.density

    fun softOut(t: Float): Float = Ease.softOut(t)

    // v1.2.0 统一弹簧参数：全站只在这里出现
    const val PAGE_STIFFNESS = 380f
    const val INDICATOR_STIFFNESS = 500f
    const val PRESS_STIFFNESS = 600f
    // 树图方块的落位弹簧（只有 AnimRect 用）：k=1600, c=80 → ζ=1.0 临界阻尼、零过冲，
    // 150px 位移在 60/30/120Hz 下分别 317/333/308ms 收敛（到 0.28px），对齐 PAGE 的 350ms 语感。
    // 前一版是 168/25.5（ζ≈0.98），收敛要 750ms —— 扫描结束后方块会再漂 0.75 秒，与"最后一次 300ms 收敛"不符。
    // 注意：这么大的 k/c 只在 AnimRect 内部按 1/120 定步长积分时稳定（显式欧拉要求 c·h < 2）。
    const val SETTLE_K = 1600f
    const val SETTLE_C = 80f

    // 物理阻尼系数 c = 2ζ√k；不再用 20 倍隐式换算。
    @JvmField val PAGE_DAMPING = 2f * 0.90f * kotlin.math.sqrt(380f)
    @JvmField val INDICATOR_DAMPING = 2f * 0.90f * kotlin.math.sqrt(500f)
    @JvmField val PRESS_DAMPING = 2f * 0.90f * kotlin.math.sqrt(600f)

    interface FrameListener {
        /** @return false 表示本帧结束后移除。 */
        fun onFrame(frameTimeNanos: Long, dtMs: Float): Boolean
    }

    class Animation internal constructor(
            private val listener: FrameListener,
            private val onCancel: (() -> Unit)? = null,
    ) {
        @Volatile
        private var cancelled = false

        fun cancel() {
            if (cancelled) return
            cancelled = true
            remove(listener)
            onCancel?.invoke()
        }

        internal fun isCancelled(): Boolean = cancelled
    }

    private val listeners = ArrayList<FrameListener>()
    private var scheduled = false
    private var lastNanos = 0L
    private val choreographer: Choreographer by lazy { Choreographer.getInstance() }

    private val frameCallback: Choreographer.FrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val dt = if (lastNanos == 0L) 16.667f
            else ((frameTimeNanos - lastNanos) / 1_000_000.0).toFloat().coerceIn(0f, 64f)
            lastNanos = frameTimeNanos
            FrameStats.record(dt)
            val snapshot = listeners.toTypedArray()
            for (l in snapshot) {
                if (!listeners.contains(l)) continue
                val keep = try {
                    l.onFrame(frameTimeNanos, dt)
                } catch (t: Throwable) {
                    false
                }
                if (!keep) listeners.remove(l)
            }
            if (listeners.isEmpty()) {
                scheduled = false
                lastNanos = 0L
            } else {
                choreographer.postFrameCallback(this)
            }
        }
    }

    /**
     * P2#6：Debug 常驻慢帧看门狗。与动画帧钟无关（空闲滚动也测），
     * 记录真实帧间隔、不做 64ms 截断，>32ms 带场景名落日志。
     */
    @Volatile private var slowWatchStarted = false

    fun startSlowFrameWatch() {
        if (slowWatchStarted || !com.spacelens.app.BuildConfig.DEBUG) return
        slowWatchStarted = true
        val cb = object : Choreographer.FrameCallback {
            private var last = 0L
            override fun doFrame(frameTimeNanos: Long) {
                if (last != 0L) {
                    val dt = (frameTimeNanos - last) / 1_000_000f
                    if (dt > 32f) {
                        android.util.Log.d("FL-FRAME",
                                "slow dt=" + dt.toInt() + "ms scene=" + scene)
                    }
                }
                last = frameTimeNanos
                choreographer.postFrameCallback(this)
            }
        }
        choreographer.postFrameCallback(cb)
    }

    fun add(listener: FrameListener, onCancel: (() -> Unit)? = null): Animation {
        if (!listeners.contains(listener)) listeners.add(listener)
        if (!scheduled) {
            scheduled = true
            lastNanos = 0L
            choreographer.postFrameCallback(frameCallback)
        }
        return Animation(listener, onCancel)
    }

    fun remove(listener: FrameListener) {
        listeners.remove(listener)    }

    fun clear() {
        listeners.clear()
        scheduled = false
        lastNanos = 0L
    }

    fun tween(
            durationMs: Int,
            easing: (Float) -> Float = Ease::softOut,
            update: (Float) -> Unit,
            end: (() -> Unit)? = null,
    ): Animation {
        val duration = durationMs.coerceAtLeast(1)
        val l = object : FrameListener {
            private var startNanos = -1L
            private var done = false

            override fun onFrame(frameTimeNanos: Long, dtMs: Float): Boolean {
                if (done) return false
                if (startNanos < 0L) startNanos = frameTimeNanos
                val raw = ((frameTimeNanos - startNanos) / 1_000_000.0 / duration).toFloat()
                val t = raw.coerceIn(0f, 1f)
                update(easing(t))
                if (t >= 1f) {
                    done = true
                    end?.invoke()
                    return false
                }
                return true
            }
        }
        return add(l)
    }

    /**
     * 可打断的进度动画器：`progress` 是唯一真值（0..1），正向/反向都只是往 0 或 1 走。
     *
     * - 打断安全：从当前 progress 出发，时长按剩余距离折算（展开到 40% 再返回 = 0.4×时长）
     * - 反向曲线：`Ease.mirror(正向)`，不手写 softIn
     * - 不重置端点、不重播
     *
     * @param onFrame 读 progress 重绘（不回传参数，调用方自己取 [progress]）
     * @param durationMs 走完全程（0→1）的时长，由角色决定（PAGE/ENTER/SHEET…）
     * @param ease 正向曲线；反向自动 mirror
     */
    class ProgressAnim(
            private val onFrame: () -> Unit,
            private val durationMs: () -> Int,
            private val ease: (Float) -> Float = Ease::apple,
    ) {
        @Volatile
        var progress = 0f
            private set

        @Volatile
        var target = 0f
            private set

        private var handle: Animation? = null

        /** 从当前 progress 出发去 [t]；时长按剩余距离折算，方向决定曲线。 */
        fun animateTo(t: Float) {
            val from = progress
            if (kotlin.math.abs(t - from) < 0.0005f) {
                snapTo(t)
                return
            }
            handle?.cancel()
            val remain = kotlin.math.abs(t - from)
            val dur = (durationMs() * remain).toInt().coerceAtLeast(60)
            val curve = if (t > from) ease else Ease.mirror(ease)
            handle = tween(dur, curve, { k ->
                progress = from + (t - from) * k
                onFrame()
            }, {
                handle = null
                target = t
                onFrame()
            })
        }

        /** 直接落位（budget OFF / 打断后收尾 / 首帧对齐）。 */
        fun snapTo(t: Float) {
            handle?.cancel()
            handle = null
            progress = t
            target = t
            onFrame()
        }

        fun stop() {
            handle?.cancel()
            handle = null
        }
    }

    /** 弹簧：页签指示器用 stiffness 500 / damping 0.82。 */
    fun spring(
            from: Float,
            to: Float,
            stiffness: Float = PAGE_STIFFNESS,
            damping: Float = PAGE_DAMPING,
            update: (Float) -> Unit,
            end: (() -> Unit)? = null,
    ): Animation = springInternal(from, to, stiffness, damping, update, end)

    fun pageSpring(
            from: Float,
            to: Float,
            update: (Float) -> Unit,
            end: (() -> Unit)? = null,
    ): Animation = springInternal(from, to, PAGE_STIFFNESS, PAGE_DAMPING, update, end)

    fun indicatorSpring(
            from: Float,
            to: Float,
            update: (Float) -> Unit,
            end: (() -> Unit)? = null,
    ): Animation = springInternal(from, to, INDICATOR_STIFFNESS, INDICATOR_DAMPING, update, end)

    private fun springInternal(
            from: Float,
            to: Float,
            stiffness: Float,
            damping: Float,
            update: (Float) -> Unit,
            end: (() -> Unit)? = null,
    ): Animation {
        val l = object : FrameListener {
            private var value = from
            private var velocity = 0f
            private var settled = 0
            private var finished = false

            override fun onFrame(frameTimeNanos: Long, dtMs: Float): Boolean {
                if (finished) return false
                val dt = (dtMs / 1000f).coerceIn(0f, 1f / 30f)
                var force = -stiffness * (value - to) - damping * velocity
                velocity += force * dt
                value += velocity * dt
                update(value)
                if (abs(value - to) < 0.0008f && abs(velocity) < 0.02f) {
                    settled++
                    if (settled >= 2) {
                        value = to
                        update(to)
                        finished = true
                        end?.invoke()
                        return false
                    }
                } else {
                    settled = 0
                }
                return true
            }
        }
        return add(l)
    }
}
