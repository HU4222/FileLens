package com.spacelens.app.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.spacelens.app.core.Fmt
import com.spacelens.app.core.NodeStore
import com.spacelens.app.core.ai.SimilarImages
import com.spacelens.app.core.ai.TagStore
import java.util.concurrent.atomic.AtomicInteger

/**
 * 清理页的「相似图片」段。与「重复文件」完全独立：
 * 一个按字节 SHA-256，一个按 pHash 汉明距离；互不读写对方结果。
 */
class SimilarSection(context: Context) : LinearLayout(context) {

    var store: NodeStore? = null
    var rootPath: String = ""
    var tagStore: TagStore? = null
    var onBatchDeleted: ((String) -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val summary = TextView(context)
    private val status = TextView(context)
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val start = Button(context)
    private val cancel = Button(context)
    private val body = LinearLayout(context)
    private val scroll = ScrollView(context)

    private var groups: List<SimilarImages.Group> = emptyList()
    /** 最近一次渲染的分组行：切回本段时用它重播渐入。 */
    private val lastRows = ArrayList<View>()
    private var engine: SimilarImages? = null
    private var running = false
    private var started = false
    private val generation = AtomicInteger(0)

    init {
        orientation = VERTICAL
        setPadding(0, 0, 0, dp(92f))

        val head = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        summary.apply {
            text = "相似图片"
            textSize = 15f
            typeface = Draw.SANS_MEDIUM
            setTextColor(Theme.palette.text)
        }
        head.addView(summary, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        start.apply {
            text = "重新扫描"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Theme.palette.brand)
            minWidth = dp(76f)
            setPadding(dp(12f), 0, dp(12f), 0)
            background = rounded(Theme.palette.brandSoft, Theme.palette.brand, dp(16f).toFloat())
            setOnClickListener { start(force = true) }
        }
        head.addView(start, LayoutParams(LayoutParams.WRAP_CONTENT, dp(32f)))
        cancel.apply {
            text = "取消"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Theme.palette.danger)
            setPadding(dp(12f), 0, dp(12f), 0)
            background = rounded(Theme.palette.panelSunken, Theme.palette.line, 999f)
            visibility = View.GONE
            setOnClickListener { cancelScan() }
        }
        val clp = LayoutParams(LayoutParams.WRAP_CONTENT, dp(32f))
        clp.leftMargin = dp(8f)
        head.addView(cancel, clp)
        addView(head, LayoutParams(LayoutParams.MATCH_PARENT, dp(40f)))

        status.apply {
            text = "扫描索引里的图片，按 pHash 分组"
            textSize = 11f
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(2f), 0, dp(6f))
        }
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        progress.max = 100
        progress.progress = 0
        progress.visibility = View.GONE
        addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, dp(4f)))

        body.orientation = VERTICAL
        body.setPadding(0, dp(4f), 0, 0)
        scroll.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        renderEmpty("还没有扫描")
    }

    /** 切到本段时调用；已经扫过就不重复算。 */
    fun startIfNeeded() {
        if (started || running) return
        start(force = false)
    }

    fun start(force: Boolean) {
        val snapshot = store
        if (snapshot == null || snapshot.count <= 1) {
            status.text = "先扫描一次，再找相似图片"
            return
        }
        if (running) {
            if (!force) return
            engine?.cancel()
        }
        val gen = generation.incrementAndGet()
        started = true
        running = true
        groups = emptyList()
        renderEmpty("正在计算 pHash…")
        summary.text = "相似图片"
        status.text = "已处理 0 / ?"
        progress.visibility = View.VISIBLE
        progress.progress = 0
        start.visibility = View.GONE
        cancel.visibility = View.VISIBLE
        cancel.isEnabled = true

        val snap = snapshot
        val runner = SimilarImages()
        engine = runner
        Thread({
            val result = runner.find(snap, rootPath) { done, total ->
                handler.post {
                    if (generation.get() != gen) return@post
                    progress.max = total.coerceAtLeast(1)
                    progress.progress = done
                    status.text = "已处理 $done / $total"
                }
            }
            handler.post {
                if (generation.get() != gen) return@post
                running = false
                groups = result
                progress.visibility = View.GONE
                start.visibility = View.VISIBLE
                cancel.visibility = View.GONE
                render()
            }
        }, "FileLens-Similar").start()
    }

    fun cancelScan() {
        engine?.cancel()
        status.text = "正在停止，已算完的会保留…"
        cancel.isEnabled = false
    }

    /** 扫描根目录变了 / 重新扫盘时清空，避免拿旧结果点进已不存在的文件。 */
    fun reset() {
        generation.incrementAndGet()
        engine?.cancel()
        engine = null
        running = false
        started = false
        groups = emptyList()
        progress.visibility = View.GONE
        start.visibility = View.VISIBLE
        cancel.visibility = View.GONE
        summary.text = "相似图片"
        status.text = "扫描索引里的图片，按 pHash 分组"
        renderEmpty("还没有扫描")
    }

    fun groupCount(): Int = groups.size

    /** 切到本段时重播渐入：扫描完成时本段可能不可见，stagger 已白跑。 */
    fun replayEnter() {
        Motion.stagger(ArrayList(lastRows))
    }

    private fun render() {
        body.removeAllViews()
        if (groups.isEmpty()) {
            renderEmpty("没有发现相似图片")
            summary.text = "相似图片 · 0 组"
            status.text = "距离阈值 ${SimilarImages.MAX_DISTANCE}，未发现同组"
            return
        }
        val reclaim = groups.sumOf { it.reclaim }
        summary.text = "相似图片 · ${groups.size} 组 · 可释放 ${Fmt.bytes(reclaim)}"
        status.text = "距离阈值 ${SimilarImages.MAX_DISTANCE} · 点「查看」进入选择页"
        val rows = ArrayList<View>(groups.size)
        for (group in groups) {
            val row = groupRow(group)
            body.addView(row, groupLp())
            rows.add(row)
        }
        // 每次刷新重播：前 8 个分组行逐项淡入/上移（不改滚动位置）
        lastRows.clear()
        lastRows.addAll(rows)
        Motion.stagger(rows.take(8))
    }

    private fun renderEmpty(text: String) {
        body.removeAllViews()
        body.addView(TextView(context).apply {
            this.text = text
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(32f), 0, 0)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun groupRow(group: SimilarImages.Group): View {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(8f), dp(10f), dp(8f))
            background = rounded(Theme.palette.panel, Theme.palette.line, Radius.SM)
            isClickable = true
            setOnClickListener { showGroup(group) }
        }
        val thumb = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Theme.palette.panelSunken, Theme.palette.line, 8f)
        }
        row.addView(thumb, LayoutParams(dp(58f), dp(58f)))
        loadThumb(thumb, group.files.firstOrNull()?.path)

        val mid = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(10f), 0, 0, 0)
        }
        mid.addView(TextView(context).apply {
            text = "${group.files.size} 张相似图片"
            textSize = 14f
            setTextColor(Theme.palette.text)
        })
        mid.addView(TextView(context).apply {
            text = "可释放 ${Fmt.bytes(group.reclaim)}"
            textSize = 11f
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(3f), 0, 0)
        })
        row.addView(mid, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(context).apply {
            text = "查看 ›"
            textSize = 13f
            setTextColor(Theme.palette.brand)
        })
        return row
    }

    private fun showGroup(group: SimilarImages.Group) {
        val dialog = Dialog(context, com.spacelens.app.R.style.Theme_SpaceLens_Dialog)
        val page = SimilarGroupPage(context, group, rootPath)
        page.store = store
        page.tagStore = tagStore
        page.onClose = { dialog.dismiss() }
        page.onDeleted = { batch, _ ->
            onBatchDeleted?.invoke(batch)
            start(force = true)
        }
        dialog.setContentView(page)
        dialog.show()
    }

    private fun loadThumb(view: ImageView, path: String?) {
        if (path == null) return
        view.tag = path
        Thread({
            val bmp = decodeThumb(path)
            if (bmp != null) {
                handler.post {
                    if (view.tag == path) view.setImageBitmap(bmp) else bmp.recycle()
                }
            }
        }, "FileLens-SimilarThumb").start()
    }

    private fun decodeThumb(path: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeFile(path, bounds)
        } catch (_: Throwable) {
            return null
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 160) sample *= 2
        return try {
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            })
        } catch (_: Throwable) {
            null
        }
    }

    private fun groupLp(): LayoutParams = LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(8f)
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
}
