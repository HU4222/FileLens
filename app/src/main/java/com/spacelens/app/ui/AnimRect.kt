package com.spacelens.app.ui

import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.min

/**
 * 四轴一体的矩形弹簧（v1.3.0 / DiskLens）。
 * k=1600, c=80 → ζ=1.0 临界阻尼；内部按 1/120 定步长子步积分（显式欧拉要求 c·h<2）；
 * 静止双阈值 0.28px / 2.5px·s⁻¹。
 */
class AnimRect {

    var x = 0f
    var y = 0f
    var w = 0f
    var h = 0f
    private var vx = 0f
    private var vy = 0f
    private var vw = 0f
    private var vh = 0f

    private var tx = 0f
    private var ty = 0f
    private var tw = 0f
    private var th = 0f

    var alpha = 1f
        private set
    private var delayMs = 0f
    private var ageMs = 0f
    private var started = false

    fun startAtCenter(target: RectF, delayMs: Float) {
        tx = target.left
        ty = target.top
        tw = target.width()
        th = target.height()
        w = (tw * 0.04f).coerceAtLeast(1f)
        h = (th * 0.04f).coerceAtLeast(1f)
        // 位置不插值（见 step）：起点也贴在目标格左上角，4% 大小原地长到格子大小。
        x = target.left
        y = target.top
        vx = 0f
        vy = 0f
        vw = 0f
        vh = 0f
        alpha = 0f
        this.delayMs = delayMs
        ageMs = 0f
        started = true
    }

    /** 从指定矩形（父块当前形状）展开到目标：扫描中新出现的方块用。 */
    fun startIn(from: RectF, target: RectF, delayMs: Float) {
        tx = target.left
        ty = target.top
        tw = target.width()
        th = target.height()
        x = target.left
        y = target.top
        w = from.width().coerceAtLeast(1f)
        h = from.height().coerceAtLeast(1f)
        vx = 0f
        vy = 0f
        vw = 0f
        vh = 0f
        alpha = 0f
        this.delayMs = delayMs
        ageMs = 0f
        started = true
    }

    fun retarget(target: RectF) {
        tx = target.left
        ty = target.top
        tw = target.width()
        th = target.height()
        if (!started) {
            snapToTarget(keepAlpha = false)
        }
    }

    fun snapToTarget(keepAlpha: Boolean = true) {
        x = tx
        y = ty
        w = tw
        h = th
        vx = 0f
        vy = 0f
        vw = 0f
        vh = 0f
        if (!keepAlpha) alpha = 1f
    }

    fun current(out: RectF) {
        out.set(x, y, x + w, y + h)
    }

    fun isActive(): Boolean {
        if (alpha < 1f) return true
        return !settledAxis(x, tx, vx) || !settledAxis(y, ty, vy) ||
                !settledAxis(w, tw, vw) || !settledAxis(h, th, vh)
    }

    /** @return true 表示仍需下一帧。 */
    fun step(dtSeconds: Float): Boolean {
        if (ageMs < delayMs) {
            ageMs += dtSeconds * 1000f
            return true
        }
        alpha = min(1f, alpha + 5.5f * dtSeconds)
        val k = Motion.SETTLE_K
        val c = Motion.SETTLE_C
        // 定步长子步积分。显式欧拉要求 c·h < 2（h 是每步 dt）：
        // 以前直接用调用方给的 dt（上限 1/30），c 就压不过 60，弹簧只能做得很软 —— 150px 位移要 750ms 才停。
        // 内部按 1/120 细分（1/30 正好 4 步），c=80（c·h=0.67）也稳，收敛时间才压得进 300ms 档。
        var remain = dtSeconds.coerceIn(0f, 1f / 30f)
        while (remain > 1e-6f) {
            val st = if (remain > SUBSTEP) SUBSTEP else remain
            vw += (-k * (w - tw) - c * vw) * st
            vh += (-k * (h - th) - c * vh) * st
            w += vw * st
            h += vh * st
            remain -= st
        }
        // 位置不插值，直接贴到目标格；只有尺寸走弹簧。
        // 这样绘制矩形永远是目标格的子集 —— 既不会横穿压住邻居（B3 的"任何时刻不重叠"），
        // 也不会因为"动画矩形跑到格子外被裁掉"而短暂消失（实测裁边版有 0.4% 的块-帧被裁没，最差一步 4/16 块）。
        x = tx
        y = ty
        vx = 0f
        vy = 0f

        val settled = settledAxis(w, tw, vw) && settledAxis(h, th, vh)
        if (settled && alpha >= 1f) {
            snapToTarget()
            return false
        }
        return true
    }

    private companion object {
        /** 积分子步：1/120 秒。 */
        const val SUBSTEP = 1f / 120f
    }

    private fun settledAxis(p: Float, target: Float, v: Float): Boolean =
            abs(p - target) < 0.28f && abs(v) < 2.5f
}
