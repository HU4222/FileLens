package com.spacelens.app.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.spacelens.app.core.NodeStore
import com.spacelens.app.core.ai.AlbumImage
import com.spacelens.app.core.ai.AlbumImages
import com.spacelens.app.core.ai.AlbumSession
import com.spacelens.app.core.ai.CandidateGrouper
import com.spacelens.app.core.ai.PreferenceScorer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 样本收集页：正/反样本各至少 5 张，可选文字规则。
 * 分析全程本地：只把样本 pHash、元数据与规则字符串交给 PreferenceScorer。
 */
class SamplePickerPage(context: Context) : LinearLayout(context) {

    var store: NodeStore? = null
    var rootPath: String = ""
    var onClose: (() -> Unit)? = null
    var onSessionReady: ((AlbumSession) -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val posList = ArrayList<AlbumImage>()
    private val negList = ArrayList<AlbumImage>()
    private var images: List<AlbumImage> = emptyList()

    private val posRow = LinearLayout(context)
    private val negRow = LinearLayout(context)
    private val posCount = TextView(context)
    private val negCount = TextView(context)
    private val rule = EditText(context)
    private val status = TextView(context)
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val cancel = TextView(context)
    private val analyze = Button(context)

    private val cancelled = AtomicBoolean(false)
    private var running = false

    init {
        orientation = VERTICAL
        setBackgroundColor(Theme.palette.bg)
        setPadding(dp(18f), dp(10f), dp(18f), dp(12f))

        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(TextView(context).apply {
            text = "相册整理"
            textSize = 23f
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
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, dp(52f)))

        val scroll = ScrollView(context)
        val body = LinearLayout(context).apply { orientation = VERTICAL }
        scroll.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        body.addView(roundedText(
                "这是本地分析，不上传任何图片。\n" +
                        "给几张「想删的」和「要留的」样本，应用只在你看得见的候选里做推荐；" +
                        "上滑只是标记待清理，不会自动删除。",
                Theme.palette.brandSoft, Theme.palette.brand), cardLp())

        buildSection(body, true)
        buildSection(body, false)

        val ruleCard = card()
        ruleCard.addView(label("文字规则（可选）"))
        rule.apply {
            hint = "例如：普通聊天截图可清理，工作截图保留"
            textSize = 13f
            setTextColor(Theme.palette.text)
            setHintTextColor(Theme.palette.muted)
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
            minLines = 3
            gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            background = Ui.inputBackground(context)
            setText(rulesPrefs().getString("rules", ""))
        }
        ruleCard.addView(rule, LayoutParams(LayoutParams.MATCH_PARENT, dp(84f)))
        ruleCard.addView(hint("只存本机；本批只用于规则关键词加减分，不联网。"))
        body.addView(ruleCard, cardLp())

        status.apply {
            text = "正/反样本各至少 5 张"
            textSize = 12f
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(10f), 0, dp(4f))
        }
        body.addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        progress.max = 100
        progress.visibility = View.GONE
        body.addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, dp(4f)))

        cancel.apply {
            text = "取消分析"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Theme.palette.danger)
            background = rounded(Theme.palette.panelSunken, Theme.palette.line, 999f)
            visibility = View.GONE
            setOnClickListener { cancelAnalysis() }
        }
        body.addView(cancel, LayoutParams(LayoutParams.MATCH_PARENT, dp(40f)).apply {
            topMargin = dp(8f)
        })

        analyze.apply {
            text = "开始分析"
            textSize = 15f
            typeface = Draw.SANS_MEDIUM
            setTextColor(Theme.color.onBrand)
            background = rounded(Theme.palette.brand, Theme.palette.brand, 999f)
            setOnClickListener { startAnalysis() }
        }
        body.addView(analyze, LayoutParams(LayoutParams.MATCH_PARENT, dp(48f)).apply {
            topMargin = dp(14f)
        })
        body.addView(hint("分析只读相册索引与图片本身，不修改、不压缩、不上传。"), cardLp())

        refreshSelection()
    }

    fun onShown() {
        val snapshot = store
        if (snapshot == null || snapshot.count <= 1) {
            status.text = "先扫描一次，再选样本"
            images = emptyList()
            return
        }
        images = AlbumImages.list(snapshot, rootPath)
        status.text = "相册共 ${images.size} 张图；正/反样本各至少 5 张"
    }

    // ------------------------------------------------------------ 两个样本区

    private fun buildSection(parent: LinearLayout, positive: Boolean) {
        val card = card()
        val head = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(label(if (positive) "我想删的" else "我要留的"),
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val count = if (positive) posCount else negCount
        count.textSize = 11f
        count.setTextColor(Theme.palette.muted)
        head.addView(count, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        card.addView(head)

        val scroll = HorizontalScrollView(context)
        scroll.isHorizontalScrollBarEnabled = false
        val row = if (positive) posRow else negRow
        row.orientation = HORIZONTAL
        row.setPadding(0, dp(8f), 0, dp(4f))
        scroll.addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        card.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, dp(78f)))

        card.addView(actionChip(if (positive) "＋ 从相册选择正样本" else "＋ 从相册选择反样本") {
            pick(positive)
        }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(34f)).apply { topMargin = dp(4f) })
        card.addView(hint(if (positive) "长按缩略图可移除；至少 5 张" else "长按缩略图可移除；至少 5 张"))
        parent.addView(card, cardLp())
    }

    private fun refreshSelection() {
        posCount.text = "${posList.size} / 5"
        negCount.text = "${negList.size} / 5"
        posCount.setTextColor(if (posList.size >= 5) Theme.palette.ok else Theme.palette.warn)
        negCount.setTextColor(if (negList.size >= 5) Theme.palette.ok else Theme.palette.warn)
        renderThumbs(posRow, posList, true)
        renderThumbs(negRow, negList, false)

        val needP = (5 - posList.size).coerceAtLeast(0)
        val needN = (5 - negList.size).coerceAtLeast(0)
        analyze.isEnabled = needP == 0 && needN == 0 && !running
        analyze.alpha = if (analyze.isEnabled) 1f else 0.45f
        analyze.text = when {
            running -> "分析中…"
            needP > 0 && needN > 0 -> "还差正样本 $needP 张、反样本 $needN 张"
            needP > 0 -> "还差正样本 $needP 张"
            needN > 0 -> "还差反样本 $needN 张"
            else -> "开始分析"
        }
    }

    private fun renderThumbs(row: LinearLayout, list: List<AlbumImage>, positive: Boolean) {
        row.removeAllViews()
        if (list.isEmpty()) {
            row.addView(TextView(context).apply {
                text = "还没有选择"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(Theme.palette.muted)
            }, LayoutParams(dp(120f), dp(66f)))
            return
        }
        for (img in list) {
            val frame = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val thumb = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(Theme.palette.panelSunken, Theme.palette.line, 8f)
                setOnLongClickListener {
                    if (positive) posList.remove(img) else negList.remove(img)
                    refreshSelection()
                    toast("已移除")
                    true
                }
            }
            frame.addView(thumb, LayoutParams(dp(62f), dp(62f)))
            loadThumb(thumb, img.path)
            val lp = LayoutParams(dp(66f), dp(76f))
            lp.rightMargin = dp(8f)
            row.addView(frame, lp)
        }
    }

    // ------------------------------------------------------------ 选图

    private fun pick(positive: Boolean) {
        if (images.isEmpty()) {
            toast("先扫描一次相册")
            return
        }
        val current = if (positive) posList else negList
        val selected = current.map { it.path }.toHashSet()
        AlbumImagePicker(context, images, selected) { picked ->
            Thread({
                val valid = AlbumImages.enrich(picked)
                handler.post {
                    val list = if (positive) posList else negList
                    list.clear()
                    list.addAll(valid)
                    refreshSelection()
                    val bad = picked.size - valid.size
                    if (bad > 0) toast("有 $bad 张样本无法读取，已跳过")
                    if (valid.size < 5) {
                        status.text = "可读样本 ${valid.size}/5，请补选"
                    }
                }
            }, "FileLens-AlbumValidate").start()
        }
    }

    // ------------------------------------------------------------ 分析

    private fun startAnalysis() {
        if (running) return
        if (posList.size < 5 || negList.size < 5) {
            refreshSelection()
            return
        }
        val snapshot = store
        if (snapshot == null || snapshot.count <= 1) {
            toast("先扫描一次相册")
            return
        }
        rulesPrefs().edit().putString("rules", rule.text.toString()).apply()
        running = true
        cancelled.set(false)
        analyze.isEnabled = false
        analyze.text = "分析中…"
        cancel.visibility = View.VISIBLE
        progress.visibility = View.VISIBLE
        progress.progress = 0
        status.text = "正在读取样本…"

        val pos = ArrayList(posList)
        val neg = ArrayList(negList)
        val all = images
        val ruleText = rule.text.toString()
        val t0 = System.currentTimeMillis()

        Thread({
            val posE = AlbumImages.enrich(
                    pos,
                    onProgress = { done, total ->
                        handler.post {
                            if (running) {
                                progress.max = 20 + all.size
                                progress.progress = done
                                status.text = "读取正样本 $done / $total"
                            }
                        }
                    },
                    cancelled = { cancelled.get() })
            val negE = AlbumImages.enrich(
                    neg,
                    onProgress = { done, total ->
                        handler.post {
                            if (running) status.text = "读取反样本 $done / $total"
                        }
                    },
                    cancelled = { cancelled.get() })
            android.util.Log.i("FileLensAlbumAnalyze",
                    "pos=${posE.size}/${pos.size} neg=${negE.size}/${neg.size} " +
                            "posMs=${System.currentTimeMillis() - t0}")
            if (posE.size < 5 || negE.size < 5) {
                val msg = "样本读取失败：正 ${posE.size}/5，反 ${negE.size}/5；请移除无法读取的图后重选"
                handler.post {
                    running = false
                    cancel.visibility = View.GONE
                    progress.visibility = View.GONE
                    refreshSelection()
                    status.text = msg
                    toast(msg)
                }
                return@Thread
            }
            val samplePaths = (posE + negE).map { it.path }.toHashSet()
            val candidates = all.filter { it.path !in samplePaths }
            android.util.Log.i("FileLensAlbumAnalyze",
                    "all=${all.size} samplePaths=${samplePaths.size} candidates=${candidates.size} " +
                            "candidateStartMs=${System.currentTimeMillis() - t0}")
            val enriched = AlbumImages.enrich(
                    candidates,
                    onProgress = { done, total ->
                        handler.post {
                            if (running) {
                                progress.max = 20 + total
                                progress.progress = 20 + done
                                status.text = "分析候选 $done / $total"
                            }
                        }
                    },
                    cancelled = { cancelled.get() })
            android.util.Log.i("FileLensAlbumAnalyze",
                    "enriched=${enriched.size} enrichedMs=${System.currentTimeMillis() - t0}")
            val scorer = PreferenceScorer(posE, negE, ruleText)
            val scored = scorer.scoreAll(
                    enriched,
                    onProgress = { done, total ->
                        handler.post {
                            if (running) status.text = "评分 $done / $total"
                        }
                    })
            val entries = scored.map { CandidateGrouper.Entry(it.first, it.second) }
            val groups = CandidateGrouper().group(entries)
            android.util.Log.i("FileLensAlbumAnalyze",
                    "scored=${scored.size} groups=${groups.size} totalMs=${System.currentTimeMillis() - t0}")
            handler.post {
                running = false
                cancel.visibility = View.GONE
                progress.visibility = View.GONE
                refreshSelection()
                if (groups.isEmpty()) {
                    status.text = if (cancelled.get()) {
                        "已取消：扫描 ${enriched.size} 张，未形成候选"
                    } else {
                        "没有足够相似的候选：候选 ${enriched.size} 张，0 组"
                    }
                    toast(if (cancelled.get()) "已取消，未形成候选" else "没有足够相似的候选")
                } else {
                    onSessionReady?.invoke(AlbumSession(groups, scorer))
                }
            }
        }, "FileLens-AlbumAnalyze").start()
    }

    private fun cancelAnalysis() {
        cancelled.set(true)
        status.text = "正在停止，已算完的会保留…"
        cancel.isEnabled = false
    }

    // ------------------------------------------------------------ 小工具

    private fun rulesPrefs() = context.getSharedPreferences("ai_album", Context.MODE_PRIVATE)

    private fun card(): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        background = rounded(Theme.palette.panel, Theme.palette.line, 12f)
    }

    private fun cardLp(): LayoutParams = LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) }

    private fun label(text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = 14f
        typeface = Draw.SANS_MEDIUM
        setTextColor(Theme.palette.text)
    }

    private fun hint(text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = 11f
        setTextColor(Theme.palette.muted)
        setLineSpacing(dp(2f).toFloat(), 1f)
        setPadding(0, dp(5f), 0, 0)
    }

    private fun roundedText(text: String, fill: Int, stroke: Int): TextView = TextView(context).apply {
        this.text = text
        textSize = 12f
        setTextColor(Theme.palette.text2)
        setLineSpacing(dp(3f).toFloat(), 1f)
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        background = rounded(fill, stroke, 12f)
    }

    private fun actionChip(text: String, click: () -> Unit): TextView = TextView(context).apply {
        this.text = text
        textSize = 12f
        gravity = Gravity.CENTER
        setTextColor(Theme.palette.brand)
        setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
        background = rounded(Theme.palette.brandSoft, Theme.palette.brand, 999f)
        setOnClickListener { click() }
        Motion.pressable(this)
    }

    private fun loadThumb(view: ImageView, path: String) {
        view.tag = path
        Thread({
            val bmp = decodeThumb(path, 140)
            if (bmp != null) {
                handler.post {
                    if (view.tag == path) view.setImageBitmap(bmp) else bmp.recycle()
                }
            }
        }, "FileLens-AlbumThumb").start()
    }

    private fun decodeThumb(path: String, maxEdge: Int): Bitmap? {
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

/**
 * 全屏相册选择器：GridView + 缩略图 + 多选。只返回用户点选的 AlbumImage。
 */
private class AlbumImagePicker(
        context: Context,
        private val all: List<AlbumImage>,
        initially: Set<String>,
        private val onDone: (List<AlbumImage>) -> Unit,
) : LinearLayout(context) {

    private val dialog = Dialog(context, com.spacelens.app.R.style.Theme_SpaceLens_Dialog)
    private val handler = Handler(Looper.getMainLooper())
    private val selected = HashSet<String>(initially)
    private val pool = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "FL-Sample-Thumb").apply { isDaemon = true }
    }
    private val adapter = Adapter()
    private val count = TextView(context)

    init {
        orientation = VERTICAL
        setBackgroundColor(Theme.palette.bg)
        setPadding(dp(14f), dp(10f), dp(14f), dp(10f))

        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(TextView(context).apply {
            text = "从相册选择"
            textSize = 22f
            typeface = Draw.SANS_MEDIUM
            setTextColor(Theme.palette.text)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        count.textSize = 12f
        count.setTextColor(Theme.palette.muted)
        bar.addView(count, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, dp(52f)))

        val grid = GridView(context).apply {
            numColumns = 3
            horizontalSpacing = dp(6f)
            verticalSpacing = dp(6f)
            clipToPadding = false
            setPadding(0, dp(6f), 0, dp(6f))
            adapter = this@AlbumImagePicker.adapter
        }
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val bottom = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bottom.addView(TextView(context).apply {
            text = "取消"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Theme.palette.muted)
            setOnClickListener { dialog.dismiss() }
        }, LayoutParams(0, dp(42f), 1f))
        bottom.addView(TextView(context).apply {
            text = "完成"
            textSize = 14f
            typeface = Draw.SANS_MEDIUM
            gravity = Gravity.CENTER
            setTextColor(Theme.color.onBrand)
            background = rounded(Theme.palette.brand, Theme.palette.brand, 999f)
            setOnClickListener {
                val picked = all.filter { it.path in selected }
                if (picked.isEmpty()) {
                    Toast.makeText(context, "还没有选图", Toast.LENGTH_SHORT).show()
                } else {
                    onDone(picked)
                    dialog.dismiss()
                }
            }
        }, LayoutParams(0, dp(42f), 1f))
        addView(bottom, LayoutParams(LayoutParams.MATCH_PARENT, dp(44f)))
        updateCount()

        dialog.setContentView(this)
        dialog.setOnDismissListener { pool.shutdownNow() }
        dialog.show()
    }

    private fun updateCount() {
        count.text = "已选 ${selected.size}"
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int = all.size
        override fun getItem(position: Int): Any = all[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val item = all[position]
            val frame = android.widget.FrameLayout(context)
            val image = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(Theme.palette.panelSunken, Theme.palette.line, 8f)
            }
            frame.addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            val check = CheckBox(context).apply {
                isChecked = item.path in selected
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(item.path) else selected.remove(item.path)
                    updateCount()
                }
            }
            val clp = LayoutParams(dp(34f), dp(34f))
            clp.gravity = Gravity.END or Gravity.BOTTOM
            frame.addView(check, clp)
            frame.setOnClickListener {
                if (item.path in selected) selected.remove(item.path) else selected.add(item.path)
                check.isChecked = item.path in selected
                updateCount()
            }
            load(image, item.path)
            frame.layoutParams = android.widget.AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(122f))
            return frame
        }
    }

    private fun load(view: ImageView, path: String) {
        view.tag = path
        pool.submit {
            val bmp = decode(path, 260)
            if (bmp != null) {
                handler.post {
                    if (view.tag == path) view.setImageBitmap(bmp) else bmp.recycle()
                }
            }
        }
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

    private fun rounded(fill: Int, stroke: Int, radiusDp: Float): GradientDrawable =
            GradientDrawable().apply {
                cornerRadius = dp(radiusDp).toFloat()
                setColor(fill)
                setStroke(dp(1f).coerceAtLeast(1), stroke)
            }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()
}
