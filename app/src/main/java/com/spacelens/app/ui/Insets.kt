package com.spacelens.app.ui

import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.max

/** 全项目唯一的安全边距来源：状态栏 + 挖孔 + 手势条 + 8dp 圆角兜底。 */
object Insets {

    data class Safe(val left: Int, val top: Int, val right: Int, val bottom: Int)

    fun of(insets: WindowInsetsCompat, ime: Boolean = false, density: Float = 1f): Safe {
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
        val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())
        val extra = (8f * density).toInt()
        val rawLeft = max(bars.left, cutout.left)
        val rawRight = max(bars.right, cutout.right)
        val left = rawLeft + if (rawLeft > 0) extra else 0
        val right = rawRight + if (rawRight > 0) extra else 0
        val top = max(bars.top, cutout.top)
        var bottom = max(bars.bottom, cutout.bottom)
        if (ime && imeInsets.bottom > 0) bottom = max(bottom, imeInsets.bottom)
        return Safe(left, top, right, bottom + extra)
    }

    fun apply(view: View, insets: WindowInsetsCompat, ime: Boolean = false) {
        val s = of(insets, ime, view.resources.displayMetrics.density)
        view.setPadding(s.left, s.top, s.right, s.bottom)
    }

    /**
     * 全屏 Dialog 的 decor 统一吃安全边距。Dialog 的 window 不吃 Activity 的 insets，
     * 必须单独监听；键盘弹起时聊天/输入弹层用 ime=true。
     */
    fun applyDialog(dialog: Dialog, ime: Boolean = false) {
        val window = dialog.window ?: return
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val decor = window.decorView
        window.setBackgroundDrawable(ColorDrawable(Theme.palette.bg))
        decor.setOnApplyWindowInsetsListener { v, insets ->
            val compat = WindowInsetsCompat.toWindowInsetsCompat(insets)
            apply(v, compat, ime)
            insets
        }
        // 只让内容层入场；window 背景已铺页面底色，不会先露黑/露白。
        // 动作延后到 attach 之后：窗口首帧先出底色，再让内容淡入，避免"整屏闪一下"。
        val frame = decor.findViewById<ViewGroup>(android.R.id.content)
        // 内容帧自己铺底：淡入期间看到的是页面底色，而不是上一页（实测无这层会透出旧页面）。
        frame?.setBackgroundColor(Theme.palette.bg)
        val content = frame?.getChildAt(0)
        content?.post {
            if (content.isAttachedToWindow) Motion.enter(content) else content.alpha = 1f
        }
        decor.requestApplyInsets()
    }

    /** 出场：内容层 inCubic 160ms 后再真正 dismiss；动画关闭时直接关。 */
    fun exitDialog(dialog: Dialog) {
        val decor = dialog.window?.decorView ?: run { dialog.dismiss(); return }
        val content = decor.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0)
        if (content == null || Motion.animationScale(content) <= 0f) {
            dialog.dismiss()
            return
        }
        Motion.exit(content)
        content.postDelayed({ dialog.dismiss() }, MotionDurations.FADE.toLong())
    }
}
