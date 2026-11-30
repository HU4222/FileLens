package com.spacelens.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.spacelens.app.core.Classifier
import com.spacelens.app.core.Fmt
import com.spacelens.app.core.NodeStore
import com.spacelens.app.core.Squarify
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.min

/**
 * 自绘矩形树图（PRD 5.3 / 5.4 / 8.5）。
 * 手机只布局当前层；>=840dp（maxDepth=2）在每个大块内多画一层子块。
 * 面积 < 0.4% 聚合；同屏最多 1200（手机）/ 1800（平板）块。
 */
class TreemapView(context: Context) : View(context) {

    var onDrill: ((Int) -> Unit)? = null
    var onNodeTap: ((Int) -> Unit)? = null
    var onLongPressNode: ((Int) -> Unit)? = null
    var onAggregateTap: ((IntArray) -> Unit)? = null
    var onSelectionToggle: ((Int) -> Unit)? = null

    private var store: NodeStore? = null
    private var rootIndex: Int = 0
    private var emptyHint: String = "还没有空间树"
    private var maxDepth = 1
    private var maxBlocks = 1200
    private var selectedNode = -1
    private var selectionActive = false
    private var selectedSet: Set<Int> = emptySet()
    private var hoveredNode = -1

    private val blocks = ArrayList<Block>()
    private val panelRect = RectF()
    private val clipPath = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Draw.SANS_MEDIUM
        fontFeatureSettings = "tnum"
    }
    private val textSub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Draw.SANS
        fontFeatureSettings = "tnum"
    }
    private val hatch = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val innerShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val gradientMatrix = Matrix()
    private val sweepMatrix = Matrix()
    private val sweepClip = Path()
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sweepShader: LinearGradient by lazy {
        LinearGradient(0f, 0f, 1f, 0f,
                intArrayOf(0x00FFFFFF, 0x18FFFFFF, 0x00FFFFFF),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    }
    private var sweepDrawn = 0
    // P2#9：扫描完成后逐块点亮（≤200 块，12ms/块，上限 600ms）；>200 块整屏淡入。
    private var revealStart = 0L
    private var revealActive = false
    private val animMap = HashMap<Int, AnimRect>()
    private val ghosts = ArrayList<Ghost>()
    private val pendingGhosts = ArrayList<Ghost>()
    private var animEngine: Motion.Animation? = null
    private var fastMode = false
    private var scanning = false
    private var lastScanItems = 0
    private var lastScanTime = 0L
    private var scanRate = 0f
    private var newAnimated = 0
    private var drawCount = 0
    private var forbidden = emptyMap<Int, String>()
    private val ripples = ArrayList<Ripple>()
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val tmpRect = RectF()
    private val ghostRect = RectF()

    private var dirty = true
    /** 扫描中推快照时为 true：rebuild 走增量合并，结束后不点亮。 */
    private var mergeMode = false
    /** 最近一次 rebuild 的布局区（含 pad），绘制时把动画矩形裁回这块区域。 */
    private val layoutBounds = RectF()
    private val overlapA = RectF()
    private val overlapB = RectF()
    private val parentTmp = RectF()
    private var downX = 0f
    private var downY = 0f
    private var downBlock: Block? = null
    private var longPressDone = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPress = Runnable {
        val b = downBlock
        if (b != null && !b.aggregate) {
            longPressDone = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onLongPressNode?.invoke(b.node)
        }
    }

    init {
        isClickable = true
    }

    fun setLayoutMode(maxDepth: Int, maxBlocks: Int) {
        val changed = this.maxDepth != maxDepth || this.maxBlocks != maxBlocks
        this.maxDepth = maxDepth.coerceIn(1, 2)
        this.maxBlocks = maxBlocks.coerceAtLeast(100)
        if (changed) {
            dirty = true
            invalidate()
        }
    }

    fun setTree(store: NodeStore, root: Int) {
        this.store = store
        this.rootIndex = root
        ghosts.clear()
        pendingGhosts.clear()
        dirty = true
        invalidate()
    }

    /**
     * 扫描中每 300ms 推一帧快照（与扫描速度解耦）。
     * 只做增量合并：已有块 retarget、新块从父块展开、消失的块本次不删；
     * 动画全走绘制层（只改 renderRect + invalidate），不 requestLayout，也不点亮。
     */
    fun pushSnapshot(store: NodeStore, root: Int) {
        this.store = store
        this.rootIndex = root
        mergeMode = true
        dirty = true
        invalidate()
    }

    fun setForbidden(nodes: Map<Int, String>) {
        forbidden = nodes
        invalidate()
    }

    fun setScanning(scanning: Boolean) {
        this.scanning = scanning
        if (!scanning) scanRate = 0f
    }

    fun onScanProgress(items: Int) {
        val now = SystemClock.uptimeMillis()
        if (lastScanTime > 0L && now > lastScanTime) {
            val dt = (now - lastScanTime) / 1000f
            val delta = items - lastScanItems
            if (dt > 0.02f) scanRate = (delta / dt).coerceAtLeast(0f)
        }
        lastScanTime = now
        lastScanItems = items
    }

    fun setRoot(root: Int) {
        // P2#9 下钻放大：拿被点方块（旧树里的矩形）当起点，新内容从它往外展开。
        val src = blocks.firstOrNull { it.node == root }?.rect
        if (src != null && Motion.animationScale(this) > 0f) {
            drillFrom = RectF(src)
            drillStart = android.os.SystemClock.uptimeMillis()
            drillActive = true
        }
        captureGhosts()
        rootIndex = root
        animMap.clear()
        dirty = true
        invalidate()
    }

    fun setEmpty(hint: String) {
        store = null
        emptyHint = hint
        blocks.clear()
        ghosts.clear()
        pendingGhosts.clear()
        animMap.clear()
        animEngine?.cancel()
        animEngine = null
        dirty = true
        invalidate()
    }

    fun setEmptyHint(hint: String) {
        emptyHint = hint
        invalidate()
    }

    fun setSelectedNode(node: Int) {
        selectedNode = node
        invalidate()
    }

    fun setSelection(indices: Set<Int>, active: Boolean) {
        selectedSet = indices.toSet()
        selectionActive = active
        invalidate()
    }

    fun hitNodeAt(x: Float, y: Float): Int = blockAt(x, y)?.node ?: -1

    fun refresh() {
        dirty = true
        postInvalidateOnAnimation()
    }

    fun currentRoot(): Int = rootIndex

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        dirty = true
    }

    override fun onDraw(canvas: Canvas) {
        val drawStart = System.nanoTime()
        val p = Theme.palette
        val d = resources.displayMetrics.density
        panelRect.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(panelRect, 18f * d, 18f * d, Draw.fill(p.bg))
        clipPath.reset()
        clipPath.addRoundRect(panelRect, 18f * d, 18f * d, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)

        val s = store
        if (s == null || s.count <= 1) {
            drawEmpty(canvas, p, d)
            canvas.restore()
            return
        }
        if (dirty) {
            rebuild(s)
            dirty = false
            // 扫描中（含收尾那一次）一律不点亮：方块自己会长出来，再点亮就是闪。
            if (mergeMode) mergeMode = false
            else if (!scanning) startReveal()
        }
        if (blocks.isEmpty()) {
            drawEmpty(canvas, p, d)
            canvas.restore()
            return
        }
        sweepDrawn = 0
        var drillScaled = false
        if (drillActive) {
            val t = ((android.os.SystemClock.uptimeMillis() - drillStart) / 280f).coerceIn(0f, 1f)
            val e = Ease.softOut(t)
            val from = drillFrom
            val cx = from?.centerX() ?: (width / 2f)
            val cy = from?.centerY() ?: (height / 2f)
            val w = width.coerceAtLeast(1)
            val h = height.coerceAtLeast(1)
            val s0 = if (from != null) minOf(from.width() / w, from.height() / h).coerceIn(0.25f, 1f)
                    else 0.9f
            val sc = s0 + (1f - s0) * e
            canvas.save()
            canvas.scale(sc, sc, cx, cy)
            drillScaled = true
            if (t >= 1f) drillActive = false else postInvalidateOnAnimation()
        }
        drawGhosts(canvas, p, d)
        if (revealActive) {
            val el = android.os.SystemClock.uptimeMillis() - revealStart
            var idx = 0
            for (b in blocks) {
                if (el >= idx * 12L) drawBlock(canvas, b, p, d)
                idx++
            }
            if (el > blocks.size * 12L + 160L) revealActive = false
            if (revealActive) postInvalidateOnAnimation()
        } else {
            for (b in blocks) drawBlock(canvas, b, p, d)
        }
        drawRipples(canvas, p, d)
        if (drillScaled) canvas.restore()
        canvas.restore()
        drawCount++
        if (drawCount % 60 == 0 && blocks.isNotEmpty()) {
            val ms = (System.nanoTime() - drawStart) / 1_000_000.0
            android.util.Log.i("SpaceLens", "treemap draw=%.2fms blocks=%d ghosts=%d fast=%s".format(ms, blocks.size, ghosts.size, fastMode))
        }
    }

    /** P2#9：数据重建后点亮。块多时改用整屏淡入，避免 600ms 上限被拉长。 */
    // P2#9：下钻放大（父矩形位置 → 新内容展开），动画结束后变换恒等，静态渲染不变。
    private var drillFrom: RectF? = null
    private var drillStart = 0L
    private var drillActive = false

    private fun startReveal() {
        revealActive = false
        alpha = 1f
        if (blocks.isEmpty()) return
        if (com.spacelens.app.BuildConfig.DEBUG) {
            android.util.Log.d("FL-P2", "treemap reveal n=${blocks.size}")
        }
        val scale = Motion.animationScale(this)
        if (scale <= 0f) return
        if (blocks.size > 200) {
            alpha = 0f
            Motion.tween((MotionDurations.PAGE * scale).toInt(), Ease::softOut,
                    { t -> alpha = t }, { alpha = 1f })
        } else {
            revealStart = android.os.SystemClock.uptimeMillis()
            revealActive = true
            postInvalidateOnAnimation()
        }
    }

    private fun drawEmpty(canvas: Canvas, p: Palette, d: Float) {
        val cx = width / 2f
        val cy = height / 2f
        val icon = 46f * d
        canvas.drawCircle(cx, cy - 34f * d, 34f * d, Draw.fill(p.panelSunken))
        Draw.icon(canvas, Icon.TREE, cx, cy - 34f * d, icon * 0.62f, p.muted, 2f * d)
        val title = Draw.text(context, 15f, p.text2, medium = true, align = Paint.Align.CENTER)
        canvas.drawText(emptyHint, cx, cy + 18f * d, title)
        val sub = Draw.text(context, 10.5f, p.muted, align = Paint.Align.CENTER)
        canvas.drawText("扫描后，每个方块就是一块真实空间", cx, cy + 38f * d, sub)
    }

    private fun rebuild(s: NodeStore) {
        val merge = mergeMode
        val hadFast = blocks.size > 1000
        blocks.clear()
        newAnimated = 0
        // 扫描中不用 fastMode：fastMode 会直接 snap，看不出"长出来"。
        fastMode = !merge && (hadFast || (scanning && scanRate > 500f))
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = 9f * d()
        if (w <= pad * 2 || h <= pad * 2) return
        val bounds = RectF(pad, pad, w - pad, h - pad)
        layoutBounds.set(bounds)
        val rootSize = max(s.sizeOf(rootIndex), 1L)
        val children = s.childrenInfo(rootIndex)
        if (children.isEmpty()) return
        if (children.size > 1000) fastMode = true

        val topLimit = if (maxDepth >= 2) min(maxBlocks / 2, 600) else maxBlocks - 1
        val threshold = rootSize * 0.004
        val visible = ArrayList<NodeStore.NodeInfo>(min(children.size, topLimit))
        val hidden = ArrayList<Int>()
        var hiddenSize = 0L
        for (c in children) {
            if (c.size <= 0L) {
                hidden.add(c.index)
                continue
            }
            if (c.size >= threshold && visible.size < topLimit) visible.add(c) else {
                hidden.add(c.index)
                hiddenSize += c.size
            }
        }
        visible.sortByDescending { it.size }

        val items = ArrayList<LayoutItem>(visible.size + 1)
        for (c in visible) items.add(LayoutItem(c.size.toDouble(), c, null))
        if (hidden.isNotEmpty()) {
            items.add(LayoutItem(max(hiddenSize.toDouble(), rootSize * 0.0008), null, hidden.toIntArray()))
        }
        items.sortByDescending { it.size }
        // 视觉地板：小文件不再压成一条线，布局占比与真实字节解耦。
        val minShare = rootSize * 0.008
        val areas = DoubleArray(items.size) { max(items[it].size, minShare) }
        val rects = Squarify.layoutAreas(areas, bounds)
        for (i in items.indices) {
            val r = rects.getOrNull(i) ?: continue
            if (r.isEmpty) continue
            val it = items[i]
            val target = RectF(r)
            val key = it.info?.index ?: -1
            val anim = animFor(key, target, it.info?.depth ?: 1)
            blocks.add(Block(
                    node = it.info?.index ?: -1,
                    rect = target,
                    anim = anim,
                    aggregate = it.aggregate != null,
                    aggregateNodes = it.aggregate ?: IntArray(0),
                    name = it.info?.name ?: "其他 " + (it.aggregate?.size ?: 0) + " 项",
                    size = it.info?.size ?: hiddenSize,
                    category = it.info?.category ?: Classifier.OTHER,
                    flags = it.info?.flags ?: 0,
                    nodeDepth = it.info?.depth ?: 0,
                    childCount = it.info?.children ?: 0,
                    level = 0,
            ))
        }

        if (maxDepth >= 2) {
            expandNested(s, merge)
        }
        // P2-7：合并帧也不留"本帧没排进布局"的旧块。
        // 旧做法是把 vanished 插回列表最前面、停在上一帧的位置，理由是"扫描中不删、避免闪"；
        // 实测（_dsh_tasks/_out_grow/vanish-return.txt，24 帧）没有任何节点掉出布局后又回来，
        // 所以它没拦住任何闪，只让 23 对矩形在整段扫描里一直相交（旧块全堆在右下角互相压）。
        // 真正防闪的是 from→to 插值 + 300ms 采样 + 不 clear 动画表，不是留旧块。
        if (merge && com.spacelens.app.BuildConfig.DEBUG) {
            android.util.Log.d("FL-GROW", "merge blocks=" + blocks.size)
        }
        // 布局不变量现在每一帧都成立，所以每一帧都校验（扫描中也不例外）。
        if (com.spacelens.app.BuildConfig.DEBUG) assertNoOverlap()
        ensureEngine()
    }

    /**
     * DEBUG 不变量：同一层的任意两块在**布局矩形**上不得相交。
     * 父子两块是设计内的嵌套（用 level 区分），不参与比较。
     * 相交就说明布局或合并出错了，把两块的 node/名字/矩形打到日志，别让它只在真机上靠肉眼发现。
     * 注意比较的是落位矩形（b.rect），不是动画中的矩形 —— 扫描中位置在飞的块本来就会临时交叉。
     */
    private fun assertNoOverlap() {
        val n = blocks.size
        if (n < 2) return
        val order = blocks.indices.sortedBy { blocks[it].rect.left }
        var hits = 0
        for (ai in order.indices) {
            val a = blocks[order[ai]]
            val ra = a.rect
            overlapA.set(ra)
            overlapA.inset(0.5f, 0.5f)          // 共享边界（浮点误差）不算相交
            for (bi in ai + 1 until order.size) {
                val b = blocks[order[bi]]
                if (b.rect.left >= ra.right) break
                if (b.level != a.level) continue
                overlapB.set(b.rect)
                if (!RectF.intersects(overlapA, overlapB)) continue
                hits++
                android.util.Log.w("FL-TREE", "overlap a=${a.node}:${a.name} ${ra.left},${ra.top}," +
                        "${ra.right},${ra.bottom} b=${b.node}:${b.name} ${b.rect.left},${b.rect.top}," +
                        "${b.rect.right},${b.rect.bottom}")
            }
        }
        if (hits > 0) {
            android.util.Log.w("FL-TREE", "overlap total=$hits blocks=$n")
        }
    }

    /** 平板：对面积够大的目录再画一层子块，总数不超过 maxBlocks。 */
    private fun expandNested(s: NodeStore, merge: Boolean) {
        val d = d()
        val budget = maxBlocks - blocks.size
        if (budget <= 0) return
        val parents = blocks.filter {
            !it.aggregate && it.node >= 1 && it.childCount > 0 &&
                    it.rect.width() * it.rect.height() > 5000f * d * d
        }.sortedByDescending { it.rect.width() * it.rect.height() }.take(32)

        var used = 0
        for (b in parents) {
            if (used >= budget) break
            val kids = s.childrenInfo(b.node)
            if (kids.isEmpty()) continue
            val parentSize = max(b.size, 1L)
            val minChild = max(parentSize / 100L, 1L)
            val pick = kids.filter { it.size >= minChild && it.size > 0 }
                    .sortedByDescending { it.size }
                    .take(min(16, budget - used))
            if (pick.isEmpty()) continue
            val inner = RectF(b.rect)
            inner.inset(3f * d, 3f * d)
            val header = if (inner.height() > 52f * d) 18f * d else 4f * d
            inner.top += header
            if (inner.width() < 8f * d || inner.height() < 8f * d) continue
            val areas = DoubleArray(pick.size) { pick[it].size.toDouble() }
            val rects = Squarify.layoutAreas(areas, inner)
            var added = 0
            for (i in pick.indices) {
                val r = rects.getOrNull(i) ?: continue
                if (r.isEmpty || r.width() < 2f || r.height() < 2f) continue
                val info = pick[i]
                val target = RectF(r)
                val anim = animFor(info.index, target, info.depth)
                blocks.add(Block(
                        node = info.index,
                        rect = target,
                        anim = anim,
                        aggregate = false,
                        aggregateNodes = IntArray(0),
                        name = info.name,
                        size = info.size,
                        category = info.category,
                        flags = info.flags,
                        nodeDepth = info.depth,
                        childCount = info.children,
                        level = 1,
                ))
                added++
                used++
                if (used >= budget) break
            }
            if (added > 0) b.hasNested = true
        }
        val newNodes = blocks.mapTo(HashSet()) { it.node }
        for (g in pendingGhosts) {
            if (g.node !in newNodes) ghosts.add(g)
        }
        pendingGhosts.clear()
        while (ghosts.size > 160) ghosts.removeAt(0)
        ensureEngine()
    }

    private fun animFor(key: Int, target: RectF, depth: Int): AnimRect {
        var anim = animMap[key]
        if (anim == null) {
            anim = AnimRect()
            // 新块从自己格子的 4% 原地长到格子大小。
            // 位置不再插值（见 AnimRect.step）：以前会从"父块当前形状"横穿过去，
            // 那一趟会压住沿途所有块 —— B3 的"任何时刻不重叠"就是被这段穿越打破的。
            val delay = min(90, depth * 22).toFloat()
            if (newAnimated < 30) {
                anim.startAtCenter(target, delay)
                newAnimated++
            } else {
                anim.startAtCenter(target, 0f)
                anim.snapToTarget(keepAlpha = true)
            }
            animMap[key] = anim
        } else {
            anim.retarget(target)
        }
        if (fastMode) anim.snapToTarget()
        return anim
    }

    private fun d(): Float = resources.displayMetrics.density

    private fun drawBlock(canvas: Canvas, b: Block, p: Palette, d: Float) {
        if (b.anim.alpha < 0.01f) return
        val r = tmpRect
        b.anim.current(r)
        if (r.isEmpty) return
        // B3 字面验收：任何一帧都不许和邻块重叠。块"在飞"（换位穿越）时动画矩形会探出自己的格子，
        // 所以先裁到目标格 b.rect —— 每个块只在自己格里画。
        // 生长感不受影响：新块仍然是从 4% 大小放大到格子大小（幅值在格内），只是不再横穿面板。
        // 离线复算：24 帧 × 18 步 里改前 75/432 帧有相交（峰值 15.82% 面板），裁后 0 帧、0 面积。
        r.set(max(r.left, b.rect.left), max(r.top, b.rect.top),
                min(r.right, b.rect.right), min(r.bottom, b.rect.bottom))
        if (r.isEmpty) return
        // 相邻块之间留 4.4dp 的 gap（每边 2.2dp），再把矩形裁回布局区：
        // Squarify 的浮点累加万一溢出，宁可少画半像素也不要让块探出面板。
        r.inset(2.2f * d, 2.2f * d)
        if (!layoutBounds.isEmpty) {
            r.set(max(r.left, layoutBounds.left), max(r.top, layoutBounds.top),
                    min(r.right, layoutBounds.right), min(r.bottom, layoutBounds.bottom))
        }
        if (r.width() < 1f || r.height() < 1f) return

        val area = r.width() * r.height()
        val viewArea = max(width.toFloat() * height.toFloat(), 1f)
        val ratio = area / viewArea
        val base = if (b.aggregate) p.muted else p.category[b.category.coerceIn(0, 6)]
        val dim = selectionActive && b.node >= 0 && !selectedSet.contains(b.node)
        val chosen = b.node >= 0 && (b.node == selectedNode || (selectionActive && selectedSet.contains(b.node)))
        val radius = min(if (r.width() > 26f * d && r.height() > 26f * d) 7f * d else 3f * d,
                min(r.width(), r.height()) / 2f)

        canvas.save()

        fill.shader = null
        val fillAlpha = (when {
            b.aggregate -> 0
            b.hasNested -> 19
            else -> 62
        } + if (chosen) 15 else 0)
        fill.color = if (b.aggregate) p.panelSunken
        else {
            val tint = Draw.desaturate(base, 0.63f)
            Theme.alpha(Theme.blend(tint, p.bg, 0.05f), if (dim) (fillAlpha * 0.55f).toInt() else fillAlpha)
        }
        canvas.drawRoundRect(r, radius, radius, fill)

        stroke.color = Theme.alpha(base, if (dim) 70 else 140)
        stroke.strokeWidth = 1f * d
        canvas.drawRoundRect(r, radius, radius, stroke)
        if (chosen) {
            // 选中只靠填充亮度 + 紧贴方块边缘的 1.5dp brand 描边 + 勾号表达。
            stroke.color = Theme.alpha(p.brand, 255)
            stroke.strokeWidth = 1.5f * d
            canvas.drawRoundRect(r, radius, radius, stroke)
        }

        if (r.height() > 10f * d && r.width() > 16f * d) {
            highlightPaint.color = Color.argb((41 * b.anim.alpha).toInt().coerceIn(0, 255), 255, 255, 255)
            canvas.drawLine(r.left + radius, r.top + 0.5f * d, r.right - radius, r.top + 0.5f * d, highlightPaint)
        }

        if (b.flags and NodeStore.CLUSTER != 0) drawCluster(canvas, r, radius, p, d)
        if (b.flags and NodeStore.DENIED != 0) drawDenied(canvas, r, radius, p, d)

        if (b.hasNested) {
            if (chosen) drawCheck(canvas, r, p, d)
            canvas.restore()
            return
        }

        val textAlpha = if (dim) 130 else 235
        // 文字起点跟随圆角，避免首字符被弧线切掉。
        val padX = maxOf(6f * d, radius + 4f * d)
        // 可写宽度：块内左右各留 padX 与 6dp 呼吸。连省略号都放不下就整块不写字，
        // 否则字会画到块外，和邻居的标签叠成一团（用户截图里 "Downloads"+"Mozilla" 那种）。
        val textMax = r.width() - padX - 6f * d
        val canText = textMax > 0f
        if (b.aggregate) {
            if (ratio > 0.02f && canText) {
                text.color = Theme.alpha(p.text2, textAlpha)
                text.textSize = Draw.sp(context, 12f)
                text.typeface = Draw.SANS_MEDIUM
                val base = r.bottom - maxOf(10f * d, -text.fontMetrics.descent + 4f * d)
                val shown = Draw.ellipsize(b.name, text, textMax)
                if (text.measureText(shown) <= textMax) canvas.drawText(shown, r.left + padX, base, text)
            }
        } else if (ratio > 0.08f && canText) {
            text.color = Theme.alpha(Theme.color.mediaText, (textAlpha * b.anim.alpha).toInt().coerceIn(0, 255))
            text.textSize = Draw.sp(context, 12f)
            text.typeface = Draw.SANS_MEDIUM
            textSub.textSize = Draw.sp(context, 11f)
            textSub.typeface = Draw.SANS_MEDIUM
            val fmName = text.fontMetrics
            val fmSize = textSub.fontMetrics
            val sizeText = Fmt.bytes(b.size)
            // 第二行要同时满足：高度够两行、名称整名放得下、体积也放得下；否则只画名称。
            val twoLines = r.height() >
                    ((fmSize.descent - fmSize.ascent) + (fmName.descent - fmName.ascent) + 14f * d) &&
                    text.measureText(b.name) + 2f * padX <= r.width() &&
                    textSub.measureText(sizeText) <= textMax
            if (twoLines) {
                val sizeBaseline = r.bottom - maxOf(10f * d, -fmSize.descent + 4f * d)
                val nameBaseline = sizeBaseline - (fmSize.descent - fmName.ascent) - 2f * d
                canvas.drawText(b.name, r.left + padX, nameBaseline, text)
                textSub.color = Theme.alpha(Theme.color.mediaText,
                        ((if (dim) 90 else 158) * b.anim.alpha).toInt().coerceIn(0, 255))
                canvas.drawText(sizeText, r.left + padX, sizeBaseline, textSub)
            } else {
                val base = r.bottom - maxOf(10f * d, -fmName.descent + 4f * d)
                val shown = Draw.ellipsize(b.name, text, textMax)
                if (text.measureText(shown) <= textMax) canvas.drawText(shown, r.left + padX, base, text)
            }
        } else if (ratio > 0.02f && canText) {
            text.color = Theme.alpha(Theme.color.mediaText, (textAlpha * b.anim.alpha).toInt().coerceIn(0, 255))
            text.textSize = Draw.sp(context, 12f)
            text.typeface = Draw.SANS_MEDIUM
            val base = r.bottom - maxOf(10f * d, -text.fontMetrics.descent + 4f * d)
            val shown = Draw.ellipsize(b.name, text, textMax)
            if (text.measureText(shown) <= textMax) canvas.drawText(shown, r.left + padX, base, text)
        }
        if (forbidden.containsKey(b.node)) {
            canvas.drawRoundRect(r, radius, radius, Draw.fill(Theme.alpha(p.bg, 170)))
            val lp = Draw.text(context, 8f, p.muted, align = Paint.Align.CENTER)
            val reason = forbidden[b.node] ?: "禁选"
            canvas.drawText(Draw.ellipsize(reason, lp, r.width() - 8f * d),
                    r.centerX(), r.centerY() + 3f * d, lp)
        }
        if (chosen) drawCheck(canvas, r, p, d)
        canvas.restore()
    }
    private fun drawSweep(canvas: Canvas, r: RectF, radius: Float, d: Float) {
        if (sweepDrawn >= 8) return
        sweepDrawn++
        val t = (SystemClock.uptimeMillis() % 4000L) / 4000f
        val band = r.width() * 0.30f
        val x = r.left - band + t * (r.width() + band * 2f)
        sweepMatrix.reset()
        sweepMatrix.setScale(band, 1f)
        sweepMatrix.postTranslate(x, 0f)
        sweepShader.setLocalMatrix(sweepMatrix)
        sweepPaint.shader = sweepShader
        val pulse = (1f - kotlin.math.abs(2f * t - 1f)).coerceIn(0f, 1f)
        val eased = pulse * pulse * (3f - 2f * pulse)
        sweepPaint.alpha = (eased * 24f).toInt().coerceIn(0, 24)
        sweepClip.reset()
        sweepClip.addRoundRect(r, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(sweepClip)
        canvas.rotate(-18f, r.centerX(), r.centerY())
        canvas.drawRect(x, r.top - r.height(), x + band, r.bottom + r.height(), sweepPaint)
        canvas.restore()
        sweepPaint.shader = null
        sweepPaint.alpha = 255
    }
    private fun textColor(fillColor: Int, threshold: Float): Int {
        val lum = (Color.red(fillColor) * 0.299f + Color.green(fillColor) * 0.587f +
                Color.blue(fillColor) * 0.114f) / 255f
        return if (lum > threshold) Color.argb(235, 15, 23, 42) else Color.argb(245, 255, 255, 255)
    }

    private fun drawCheck(canvas: Canvas, r: RectF, p: Palette, d: Float) {
        val cx = r.right - 13f * d
        val cy = r.top + 13f * d
        canvas.drawCircle(cx, cy, 8f * d, Draw.fill(p.brand))
        val tick = Draw.stroke(Theme.color.mediaText, 1.8f * d)
        canvas.drawLine(cx - 4f * d, cy, cx - 1f * d, cy + 3f * d, tick)
        canvas.drawLine(cx - 1f * d, cy + 3f * d, cx + 4f * d, cy - 3f * d, tick)
    }

    private fun drawDenied(canvas: Canvas, r: RectF, radius: Float, p: Palette, d: Float) {
        val path = Path()
        path.addRoundRect(r, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(path)
        hatch.color = if (p.dark) Color.argb(60, 255, 255, 255) else Color.argb(55, 15, 23, 42)
        hatch.strokeWidth = 1.2f * d
        var x = r.left - r.height()
        while (x < r.right) {
            canvas.drawLine(x, r.bottom, x + r.height(), r.top, hatch)
            x += 9f * d
        }
        canvas.restore()
        if (r.width() > 38f * d && r.height() > 30f * d) {
            Draw.icon(canvas, Icon.LOCK, r.right - 14f * d, r.top + 14f * d, 12f * d,
                    if (p.dark) Theme.color.mediaText else p.text, 1.6f * d)
        }
    }

    private fun drawCluster(canvas: Canvas, r: RectF, radius: Float, p: Palette, d: Float) {
        val path = Path()
        path.addRoundRect(r, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(path)
        dot.color = if (p.dark) Color.argb(60, 255, 255, 255) else Color.argb(50, 15, 23, 42)
        val step = 6f * d
        var y = r.top + step
        while (y < r.bottom) {
            var x = r.left + step
            while (x < r.right) {
                canvas.drawCircle(x, y, 1f * d, dot)
                x += step
            }
            y += step
        }
        canvas.restore()
    }

    private fun blockAt(x: Float, y: Float): Block? {
        for (i in blocks.indices.reversed()) {
            if (blocks[i].rect.contains(x, y)) return blocks[i]
        }
        return null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downBlock = blockAt(event.x, event.y)
                longPressDone = false
                if (downBlock != null) postDelayed(longPress, 480L)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (downBlock != null && (Math.abs(event.x - downX) > slop || Math.abs(event.y - downY) > slop)) {
                    removeCallbacks(longPress)
                    downBlock = null
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                // 用抬起点重新命中同一套 blocks.rect；布局/动画后 downBlock 可能过期。
                val b = blockAt(event.x, event.y) ?: downBlock
                downBlock = null
                if (!longPressDone && b != null && b.node >= 0) startRipple(event.x, event.y)
                if (!longPressDone && b != null && !b.aggregate && selectionActive) {
                    onSelectionToggle?.invoke(b.node)
                } else if (!longPressDone && b != null && !b.aggregate) {
                    if ((store?.childCountOf(b.node) ?: 0) > 0) onDrill?.invoke(b.node)
                    else onNodeTap?.invoke(b.node)
                } else if (!longPressDone && b != null && b.aggregate) {
                    onAggregateTap?.invoke(b.aggregateNodes)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                downBlock = null
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                val hit = blockAt(event.x, event.y)?.node ?: -1
                if (hit != hoveredNode) {
                    hoveredNode = hit
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                hoveredNode = -1
                invalidate()
                return true
            }
        }
        return super.onHoverEvent(event)
    }

    private fun startRipple(x: Float, y: Float) {
        if (FrameStats.degraded || Motion.powerSave) return
        while (ripples.size >= 3) ripples.removeAt(0)
        ripples.add(Ripple(x, y, SystemClock.uptimeMillis()))
        ensureEngine()
        invalidate()
    }

    private fun drawRipples(canvas: Canvas, p: Palette, d: Float) {
        val now = SystemClock.uptimeMillis()
        for (r in ripples) {
            val t = ((now - r.startMs) / MotionDurations.PAGE.toFloat()).coerceIn(0f, 1f)
            val radius = (8f + 80f * Ease.softOut(t)) * d
            ripplePaint.color = Theme.alpha(p.brand, ((1f - t) * 0.18f * 255f).toInt())
            ripplePaint.strokeWidth = 1.5f * d
            canvas.drawCircle(r.cx, r.cy, radius, ripplePaint)
        }
    }
    private fun captureGhosts() {
        if (FrameStats.degraded || Motion.powerSave) return
        for (b in blocks) {
            if (b.node < 0) continue
            val r = RectF()
            b.anim.current(r)
            pendingGhosts.add(Ghost(b.node, r, 0.5f))
        }
        while (pendingGhosts.size > 160) pendingGhosts.removeAt(0)
    }

    private fun drawGhosts(canvas: Canvas, p: Palette, d: Float) {
        for (g in ghosts) {
            ghostPaint.color = Theme.alpha(p.brand, (g.alpha * 150f).toInt().coerceIn(0, 255))
            ghostPaint.strokeWidth = 1f * d
            canvas.drawRoundRect(g.rect, 6f * d, 6f * d, ghostPaint)
        }
    }

    private fun ensureEngine() {
        if (animEngine != null) return
        var active = ghosts.isNotEmpty() || ripples.isNotEmpty()
        for (b in blocks) if (b.anim.isActive()) active = true
        if (!active) return
        animEngine = Motion.add(object : Motion.FrameListener {
            override fun onFrame(frameTimeNanos: Long, dtMs: Float): Boolean {
                val dt = (dtMs / 1000f).coerceIn(0f, 1f / 30f)
                var moving = false
                for (b in blocks) {
                    if (b.anim.step(dt)) moving = true
                }
                val now = SystemClock.uptimeMillis()
                var r = ripples.size - 1
                while (r >= 0) {
                    if (now - ripples[r].startMs > 380L) ripples.removeAt(r) else moving = true
                    r--
                }
                var i = ghosts.size - 1
                while (i >= 0) {
                    val g = ghosts[i]
                    g.alpha -= 3.2f * dt
                    if (g.alpha <= 0f) ghosts.removeAt(i) else moving = true
                    i--
                }
                invalidate()
                if (!moving) {
                    animEngine = null
                    return false
                }
                return true
            }
        })
    }
    override fun onDetachedFromWindow() {
        animEngine?.cancel()
        animEngine = null
        removeCallbacks(longPress)
        super.onDetachedFromWindow()
    }

    private data class Ghost(val node: Int, val rect: RectF, var alpha: Float)

    private data class Ripple(val cx: Float, val cy: Float, val startMs: Long)

    private data class LayoutItem(val size: Double, val info: NodeStore.NodeInfo?, val aggregate: IntArray?)

    private data class Block(
            val node: Int,
            val rect: RectF,
            val anim: AnimRect,
            val aggregate: Boolean,
            val aggregateNodes: IntArray,
            val name: String,
            val size: Long,
            val category: Int,
            val flags: Int,
            val nodeDepth: Int,
            val childCount: Int,
            val level: Int,
            var hasNested: Boolean = false,
    )
}
