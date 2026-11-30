package com.spacelens.app.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import com.spacelens.app.core.Fmt
import com.spacelens.app.core.SystemTrash
import com.spacelens.app.core.ai.AlbumImage
import com.spacelens.app.core.ai.AlbumSession
import com.spacelens.app.core.ai.CandidateGrouper
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 四向滑动审核页。
 * 左/右只切换；上=待清理；下=保留并回灌反样本；撤销恢复上一张状态。
 * 页面本身不删除任何文件，删除必须走「执行待清理」→ 系统回收站。
 */
class AlbumReviewPage(
        context: Context,
        private val session: AlbumSession,
) : LinearLayout(context) {

    var onClose: (() -> Unit)? = null
    /** (可进系统回收站的, 被跳过的)；真正发起 SystemTrash 由 MainActivity 做。 */
    var onTrashRequested: ((List<AlbumImage>, List<AlbumImage>) -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val progress = TextView(context)
    private val date = TextView(context)
    private val reason = TextView(context)
    private val stateBadge = TextView(context)
    private val stateBorder = View(context)
    private val status = TextView(context)
    private val image = ImageView(context)
    private lateinit var undo: TextView
    private val execute = Button(context)
    private lateinit var listButton: TextView
    private lateinit var prev: TextView
    private lateinit var next: TextView

    private var loadToken = 0
    private var currentBitmap: Bitmap? = null
    private var imageUnavailable = false

    init {
        orientation = VERTICAL
        setBackgroundColor(Theme.palette.bg)
        setPadding(dp(18f), dp(10f), dp(18f), dp(10f))

        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(TextView(context).apply {
            text = "相册整理"
            textSize = 22f
            typeface = Draw.SANS_MEDIUM
            setTextColor(Theme.palette.text)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(TextView(context).apply {
            text = "关闭"
            textSize = 13f
            setTextColor(Theme.palette.muted)
            setPadding(dp(10f), dp(8f), 0, dp(8f))
            setOnClickListener { onClose?.invoke() }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, dp(50f)))

        progress.apply {
            textSize = 12f
            setTextColor(Theme.palette.muted)
            setPadding(0, 0, 0, dp(6f))
        }
        addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val card = FrameLayout(context)
        image.apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Theme.color.mediaBg)
        }
        card.addView(image, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        stateBorder.setBackground(rounded(Color.TRANSPARENT, Theme.palette.line, 12f))
        stateBorder.isClickable = false
        card.addView(stateBorder, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        stateBadge.apply {
            textSize = 12f
            typeface = Draw.SANS_MEDIUM
            setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
        }
        val blp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
        blp.gravity = Gravity.START or Gravity.TOP
        blp.leftMargin = dp(10f)
        blp.topMargin = dp(10f)
        card.addView(stateBadge, blp)
        val swipe = SwipeOverlay(context).apply {
            onLeft = { session.previous(); refresh() }
            onRight = { session.next(); refresh() }
            onUp = { mark(AlbumSession.State.PENDING) }
            onDown = { mark(AlbumSession.State.KEEP) }
            onDrag = { dy -> card.translationY = rubber(dy) }
            onRelease = { resetCard(card) }
        }
        card.addView(swipe, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val cardLp = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        cardLp.bottomMargin = dp(8f)
        addView(card, cardLp)

        date.apply {
            textSize = 12f
            setTextColor(Theme.palette.text2)
        }
        addView(date, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        reason.apply {
            textSize = 12f
            setTextColor(Theme.palette.text2)
            setLineSpacing(dp(2f).toFloat(), 1f)
            setPadding(0, dp(4f), 0, dp(4f))
        }
        addView(reason, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        status.apply {
            textSize = 11f
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(2f), 0, dp(4f))
        }
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val nav = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        prev = navChip("‹ 上一张") { session.previous(); refresh() }
        next = navChip("下一张 ›") { session.next(); refresh() }
        undo = navChip("撤销") { if (session.undo()) refresh() else toast("没有可撤销的动作") }
        nav.addView(prev, LayoutParams(0, dp(38f), 1f))
        nav.addView(undo, LayoutParams(0, dp(38f), 1f))
        nav.addView(next, LayoutParams(0, dp(38f), 1f))
        addView(nav, LayoutParams(LayoutParams.MATCH_PARENT, dp(42f)))

        val actions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        listButton = navChip("本组列表") { showStateList() }
        actions.addView(listButton, LayoutParams(0, dp(40f), 1f))
        execute.apply {
            text = "执行待清理（0）"
            textSize = 13f
            typeface = Draw.SANS_MEDIUM
            setTextColor(Theme.color.onBrand)
            background = rounded(Theme.palette.danger, Theme.palette.danger, 999f)
            setOnClickListener { confirmBatch() }
        }
        val elp = LayoutParams(0, dp(40f), 1.4f)
        elp.leftMargin = dp(8f)
        actions.addView(execute, elp)
        addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, dp(46f)))

        refresh()
    }

    fun markTrashed(images: List<AlbumImage>) {
        session.markTrashed(images)
        refresh()
    }

    fun refreshUi() = refresh()

    fun openStateList() = showStateList()

    fun showTrashResult(success: Boolean, okCount: Int, skipped: Int, failed: Int) {
        status.setTextColor(if (success && failed == 0) Theme.palette.ok else Theme.palette.warn)
        status.text = when {
            success -> "已移入系统回收站 $okCount 张；跳过 $skipped 张；失败 $failed 张"
            else -> "系统回收站未执行：成功 0 张，跳过 $skipped 张，失败 $failed 张"
        }
        toast(status.text.toString())
        refresh()
    }

    private fun mark(state: AlbumSession.State) {
        val entry = session.currentEntry ?: return
        session.mark(entry.image, state)
        if (state == AlbumSession.State.PENDING) {
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        }
        val moved = session.next()
        refresh()
        if (!moved) toast(if (state == AlbumSession.State.PENDING) "已标记待清理" else "已标记保留")
    }

    private fun refresh() {
        val group = session.currentGroup
        val entry = session.currentEntry
        if (group == null || entry == null) {
            onClose?.invoke()
            return
        }
        progress.text = "第 ${session.groupIndex + 1} / ${session.groupCount} 组 · " +
                "第 ${session.itemIndex + 1} / ${group.entries.size} 张"
        date.text = entry.image.dateTime + " · " + Fmt.bytes(entry.image.size)
        reason.text = "AI 理由：${entry.score.reason}"

        val st = session.stateOf(entry.image)
        val color = when (st) {
            AlbumSession.State.RECOMMEND -> Theme.palette.muted
            AlbumSession.State.PENDING -> Theme.palette.danger
            AlbumSession.State.KEEP -> Theme.palette.ok
            AlbumSession.State.TRASHED -> Theme.palette.muted
        }
        stateBadge.text = when (st) {
            AlbumSession.State.RECOMMEND -> "推荐"
            AlbumSession.State.PENDING -> "待清理"
            AlbumSession.State.KEEP -> "保留"
            AlbumSession.State.TRASHED -> "已移入回收站"
        }
        stateBadge.setTextColor(if (st == AlbumSession.State.PENDING) Theme.color.onBrand else color)
        stateBadge.background = rounded(
                if (st == AlbumSession.State.PENDING) Theme.palette.danger else Theme.palette.panelSunken,
                color, 999f)
        stateBorder.setBackground(rounded(Color.TRANSPARENT, color, 12f))
        image.alpha = if (st == AlbumSession.State.TRASHED) 0.35f else 1f

        val c = session.counts()
        status.text = "推荐 ${c[AlbumSession.State.RECOMMEND] ?: 0} · " +
                "待清理 ${c[AlbumSession.State.PENDING] ?: 0} · " +
                "保留 ${c[AlbumSession.State.KEEP] ?: 0} · " +
                "已回收 ${c[AlbumSession.State.TRASHED] ?: 0}"
        val pending = session.pending().size
        execute.isEnabled = pending > 0
        execute.alpha = if (pending > 0) 1f else 0.45f
        execute.text = "执行待清理（$pending）"
        undo.alpha = if (session.canUndo()) 1f else 0.4f
        loadImage(entry.image)
    }

    private fun loadImage(img: AlbumImage) {
        val token = ++loadToken
        imageUnavailable = false
        if (currentBitmap != null) {
            image.setImageDrawable(null)
            currentBitmap?.recycle()
            currentBitmap = null
        }
        Thread({
            val bmp = decode(img.path, 1600)
            handler.post {
                if (token != loadToken) {
                    bmp?.recycle()
                    return@post
                }
                if (bmp == null) {
                    imageUnavailable = true
                    image.setImageDrawable(null)
                } else {
                    currentBitmap = bmp
                    image.setImageBitmap(bmp)
                }
            }
        }, "FileLens-AlbumReview").start()
    }

    private fun confirmBatch() {
        val pending = session.pending()
        if (pending.isEmpty()) {
            toast("还没有标记为待清理的图片")
            return
        }
        val activity = activity() ?: return
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val root = LinearLayout(activity).apply {
            orientation = VERTICAL
            setPadding(dp(20f), dp(18f), dp(20f), dp(14f))
            background = rounded(Theme.palette.panel, Theme.palette.line, 16f)
        }
        root.addView(TextView(activity).apply {
            text = "移入系统回收站"
            textSize = 19f
            typeface = Draw.SANS_MEDIUM
            setTextColor(Theme.palette.text)
        })
        root.addView(TextView(activity).apply {
            text = "${pending.size} 张 · ${Fmt.bytes(pending.sumOf { it.size })}\n" +
                    "这些会进入系统相册回收站，可在系统相册回收站里恢复。"
            textSize = 13f
            setTextColor(Theme.palette.text2)
            setLineSpacing(dp(3f).toFloat(), 1f)
            setPadding(0, dp(8f), 0, dp(10f))
        })
        val thumbs = LinearLayout(activity).apply { orientation = HORIZONTAL }
        for (img in pending.take(6)) {
            val v = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(Theme.palette.panelSunken, Theme.palette.line, 8f)
            }
            val lp = LinearLayout.LayoutParams(dp(54f), dp(54f))
            lp.rightMargin = dp(6f)
            thumbs.addView(v, lp)
            loadThumb(v, img.path)
        }
        root.addView(thumbs)
        root.addView(TextView(activity).apply {
            text = "确认后只处理「待清理」；已推荐但未标记的不会动。"
            textSize = 11f
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(10f), 0, dp(8f))
        })
        val buttons = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.END
        }
        buttons.addView(actionButton("取消", false) { dialog.dismiss() })
        buttons.addView(actionButton("移入系统回收站", true) {
            dialog.dismiss()
            requestTrash(pending)
        })
        root.addView(buttons)
        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        dialog.window?.setDimAmount(0.45f)
        dialog.show()
        dialog.window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.92f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun requestTrash(pending: List<AlbumImage>) {
        val activity = activity() ?: return
        val valid = ArrayList<AlbumImage>()
        val skipped = ArrayList<AlbumImage>()
        for (img in pending) {
            if (SystemTrash.findUriCompat(activity, File(img.path)) != null) valid.add(img)
            else skipped.add(img)
        }
        if (valid.isEmpty()) {
            android.util.Log.w("FileLensAlbum", "batch skipped=${skipped.size} valid=0")
            showTrashResult(false, 0, skipped.size, 0)
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
        } else {
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }
        android.util.Log.i("FileLensAlbum", "batch valid=${valid.size} skipped=${skipped.size}")
        onTrashRequested?.invoke(valid, skipped)
                ?: showTrashResult(false, 0, skipped.size, valid.size)
    }

    // ------------------------------------------------------------ 本组列表

    private fun showStateList() {
        val all = ArrayList<Triple<Int, Int, CandidateGrouper.Entry>>()
        session.groups.forEachIndexed { gi, g ->
            g.entries.forEachIndexed { ii, e -> all.add(Triple(gi, ii, e)) }
        }
        if (all.isEmpty()) return
        val activity = activity() ?: return
        val dialog = Dialog(activity, com.spacelens.app.R.style.Theme_SpaceLens_Dialog)
        val page = LinearLayout(activity).apply {
            orientation = VERTICAL
            setBackgroundColor(Theme.palette.bg)
            setPadding(dp(16f), dp(10f), dp(16f), dp(8f))
        }
        val bar = LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(TextView(activity).apply {
            text = "全部状态 · ${all.size} 张"
            textSize = 21f
            typeface = Draw.SANS_MEDIUM
            setTextColor(Theme.palette.text)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(TextView(activity).apply {
            text = "关闭"
            textSize = 13f
            setTextColor(Theme.palette.muted)
            setPadding(dp(10f), dp(8f), 0, dp(8f))
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT))
        page.addView(bar, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48f)))
        val pool = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "FL-Album-Thumb").apply { isDaemon = true }
        }
        val list = ListView(activity)
        list.divider = null
        list.dividerHeight = 0
        list.adapter = StateAdapter(activity, all, pool)
        list.setOnItemClickListener { _, _, position, _ ->
            val item = all[position]
            session.jumpTo(item.first, item.second)
            dialog.dismiss()
            refresh()
        }
        page.addView(list, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        dialog.setContentView(page)
        dialog.setOnDismissListener { pool.shutdownNow() }
        dialog.show()
    }

    private inner class StateAdapter(
            private val activity: Activity,
            private val items: List<Triple<Int, Int, CandidateGrouper.Entry>>,
            private val pool: ExecutorService,
    ) : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val e = items[position].third
            val row = LinearLayout(activity).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
                background = rounded(Theme.palette.panel, Theme.palette.line, 10f)
            }
            val thumb = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(Theme.palette.panelSunken, Theme.palette.line, 6f)
            }
            row.addView(thumb, LinearLayout.LayoutParams(dp(54f), dp(54f)))
            loadThumb(thumb, e.image.path, pool)
            val mid = LinearLayout(activity).apply {
                orientation = VERTICAL
                setPadding(dp(8f), 0, 0, 0)
            }
            mid.addView(TextView(activity).apply {
                text = e.image.name
                textSize = 13f
                setTextColor(Theme.palette.text)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
            })
            mid.addView(TextView(activity).apply {
                text = e.image.dateTime + " · " + Fmt.bytes(e.image.size)
                textSize = 11f
                setTextColor(Theme.palette.muted)
            })
            row.addView(mid, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val st = session.stateOf(e.image)
            val label = when (st) {
                AlbumSession.State.RECOMMEND -> "推荐"
                AlbumSession.State.PENDING -> "待清理"
                AlbumSession.State.KEEP -> "保留"
                AlbumSession.State.TRASHED -> "已移入回收站"
            }
            row.addView(TextView(activity).apply {
                text = label
                textSize = 11f
                setTextColor(when (st) {
                    AlbumSession.State.PENDING -> Theme.palette.danger
                    AlbumSession.State.KEEP -> Theme.palette.ok
                    else -> Theme.palette.muted
                })
                setPadding(dp(6f), 0, dp(4f), 0)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT))
            val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(66f))
            lp.topMargin = dp(5f)
            row.layoutParams = lp
            return row
        }
    }

    // ------------------------------------------------------------ 小工具

    private fun navChip(text: String, click: () -> Unit): TextView = TextView(context).apply {
        this.text = text
        textSize = 12f
        gravity = Gravity.CENTER
        setTextColor(Theme.palette.text2)
        background = rounded(Theme.palette.panelSunken, Theme.palette.line, 999f)
        setOnClickListener { click() }
        Motion.pressable(this)
    }

    private fun actionButton(text: String, primary: Boolean, click: () -> Unit): TextView =
            TextView(context).apply {
                this.text = text
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(if (primary) Theme.color.onBrand else Theme.palette.muted)
                background = rounded(
                        if (primary) Theme.palette.danger else Theme.palette.panelSunken,
                        if (primary) Theme.palette.danger else Theme.palette.line, 999f)
                setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
                setOnClickListener { click() }
                Motion.pressable(this)
            }

    private fun loadThumb(view: ImageView, path: String, pool: ExecutorService? = null) {
        view.tag = path
        val job = Runnable {
            val bmp = decode(path, 140)
            if (bmp != null) {
                handler.post {
                    if (view.tag == path) view.setImageBitmap(bmp) else bmp.recycle()
                }
            }
        }
        if (pool != null) pool.submit(job) else Thread(job, "FileLens-AlbumThumb").start()
    }

    private fun decode(path: String, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeFile(path, bounds)
        } catch (_: Throwable) {
            return null
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxEdge) sample *= 2
        return try {
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            })
        } catch (_: Throwable) {
            null
        }
    }

    private fun activity(): Activity? {
        var c: Context? = context
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }

    private fun toast(text: String) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    private fun rounded(fill: Int, stroke: Int, radiusDp: Float): GradientDrawable =
            GradientDrawable().apply {
                cornerRadius = dp(radiusDp).toFloat()
                setColor(fill)
                setStroke(dp(1f).coerceAtLeast(1), stroke)
            }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()

    private fun rubber(drag: Float): Float {
        val sign = if (drag < 0) -1f else 1f
        val a = 32f * resources.displayMetrics.density
        val b = 90f * resources.displayMetrics.density
        return sign * a * (1f - kotlin.math.exp(-Math.abs(drag) / b))
    }

    private fun resetCard(card: View) {
        val start = card.translationY
        if (start == 0f) return
        val scale = Motion.animationScale(card)
        if (scale <= 0f) {
            card.translationY = 0f
            return
        }
        Motion.tween((MotionDurations.ITEM * scale).toInt(), Ease::softOut, { t ->
            card.translationY = start * (1f - t)
        })
    }
}

private class SwipeOverlay(context: Context) : View(context) {
    var onLeft: (() -> Unit)? = null
    var onRight: (() -> Unit)? = null
    var onUp: (() -> Unit)? = null
    var onDown: (() -> Unit)? = null
    var onDrag: ((Float) -> Unit)? = null
    var onRelease: (() -> Unit)? = null
    private var x0 = 0f
    private var y0 = 0f
    private val threshold = 80f * resources.displayMetrics.density

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = event.x
                y0 = event.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - x0
                val dy = event.y - y0
                if (abs(dy) > abs(dx)) onDrag?.invoke(dy)
                return true
            }
            MotionEvent.ACTION_UP -> {
                val dx = event.x - x0
                val dy = event.y - y0
                onRelease?.invoke()
                if (abs(dx) > abs(dy) && abs(dx) > threshold) {
                    if (dx < 0) onLeft?.invoke() else onRight?.invoke()
                    return true
                }
                if (abs(dy) > threshold) {
                    if (dy < 0) onUp?.invoke() else onDown?.invoke()
                    return true
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                onRelease?.invoke()
                return true
            }
        }
        return true
    }

    private fun abs(v: Float): Float = if (v < 0) -v else v
}
