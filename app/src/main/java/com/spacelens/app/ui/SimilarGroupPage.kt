package com.spacelens.app.ui

import android.app.Activity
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
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.spacelens.app.core.DeletePolicy
import com.spacelens.app.core.Fmt
import com.spacelens.app.core.NodeStore
import com.spacelens.app.core.Trash
import com.spacelens.app.core.ai.SimilarImages
import com.spacelens.app.core.ai.TagStore
import java.io.File

/**
 * 某一组相似图片的选择页：勾选后走 Trash（回收站），不直接删文件。
 * 默认保留体积最大的一张，其余预先勾选。
 */
class SimilarGroupPage(
        context: Context,
        private val group: SimilarImages.Group,
        private val rootPath: String,
) : LinearLayout(context) {

    var onClose: (() -> Unit)? = null
    var onDeleted: ((String, IntArray) -> Unit)? = null
    var store: NodeStore? = null
    var tagStore: TagStore? = null

    private val handler = Handler(Looper.getMainLooper())
    private val rows = ArrayList<Row>()
    private val delete = Button(context)
    private val tagButton = Button(context)

    private data class Row(val item: SimilarImages.Item, val check: CheckBox)

    init {
        orientation = VERTICAL
        setBackgroundColor(Theme.palette.bg)
        setPadding(dp(18f), dp(10f), dp(18f), dp(12f))

        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(TextView(context).apply {
            text = "相似图片 · ${group.files.size} 张"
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
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, dp(52f)))

        addView(TextView(context).apply {
            text = "可释放 ${Fmt.bytes(group.reclaim)} · 默认保留最大的一张"
            textSize = 12f
            setTextColor(Theme.palette.muted)
            setPadding(dp(2f), 0, 0, dp(8f))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(context)
        val body = LinearLayout(context).apply { orientation = VERTICAL }
        scroll.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val keep = group.files.maxByOrNull { it.size } ?: group.files.first()
        for (item in group.files) {
            val row = buildRow(item, checked = item !== keep)
            body.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        delete.apply {
            text = "移入回收站（0）"
            textSize = 14f
            setTextColor(Theme.color.onBrand)
            background = rounded(Theme.palette.danger, Theme.palette.danger, 999f)
            setOnClickListener { confirmDelete() }
        }
        tagButton.apply {
            text = "打标签（0）"
            textSize = 14f
            setTextColor(Theme.palette.brand)
            background = rounded(Theme.palette.brandSoft, Theme.palette.brand, 999f)
            setOnClickListener { tagSelected() }
        }
        val bottom = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val lp1 = LayoutParams(0, dp(46f), 1f)
        lp1.rightMargin = dp(8f)
        bottom.addView(tagButton, lp1)
        bottom.addView(delete, LayoutParams(0, dp(46f), 1.35f))
        addView(bottom, LayoutParams(LayoutParams.MATCH_PARENT, dp(46f)))
        updateDelete()
    }

    private fun buildRow(item: SimilarImages.Item, checked: Boolean): View {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            background = rounded(Theme.palette.panel, Theme.palette.line, 12f)
        }
        val check = CheckBox(context).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, _ -> updateDelete() }
        }
        row.addView(check, LayoutParams(dp(38f), dp(38f)))
        rows.add(Row(item, check))

        val thumb = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Theme.palette.panelSunken, Theme.palette.line, 8f)
        }
        row.addView(thumb, LayoutParams(dp(56f), dp(56f)))
        loadThumb(thumb, item.path)

        val mid = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(10f), 0, 0, 0)
        }
        mid.addView(TextView(context).apply {
            text = item.name
            textSize = 13f
            setTextColor(Theme.palette.text)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        })
        mid.addView(TextView(context).apply {
            val dir = item.relativePath.substringBeforeLast('/', "")
            text = (if (dir.isEmpty()) "根目录" else dir) + " · ${Fmt.bytes(item.size)}"
            textSize = 11f
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(3f), 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        })
        row.addView(mid, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(8f)
        row.layoutParams = lp
        return row
    }

    private fun loadThumb(view: ImageView, path: String) {
        view.tag = path
        Thread({
            val bmp = decodeThumb(path)
            if (bmp != null) {
                handler.post {
                    if (view.tag == path) {
                        view.setImageBitmap(bmp)
                    } else {
                        bmp.recycle()
                    }
                }
            }
        }, "FileLens-Thumb").start()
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

    private fun updateDelete() {
        val n = rows.count { it.check.isChecked }
        delete.isEnabled = n > 0
        delete.alpha = if (n > 0) 1f else 0.5f
        delete.text = "移入回收站（$n）"
        tagButton.isEnabled = n > 0
        tagButton.alpha = if (n > 0) 1f else 0.5f
        tagButton.text = "打标签（$n）"
    }

    /** 清理页多选后的批量打标入口。 */
    private fun tagSelected() {
        val checked = rows.filter { it.check.isChecked }.map { it.item }
        if (checked.isEmpty()) return
        val activity = activity() ?: return
        val tags = tagStore?.tags().orEmpty()
        val actions = ArrayList<Dialogs.Action>()
        for (tag in tags) {
            actions.add(Dialogs.Action(tag.name) {
                applyTag(checked, tag)
            })
        }
        actions.add(Dialogs.Action("＋ 新建标签") {
            Dialogs.showInput(activity, "新建标签", "标签名称", "", "创建") { raw ->
                val name = raw.trim()
                if (name.isEmpty()) {
                    toast("标签名不能为空")
                    return@showInput
                }
                val color = Theme.palette.category[tags.size % Theme.palette.category.size]
                val created = tagStore?.createTag(name, color)
                if (created == null) {
                    toast("已有同名标签")
                } else {
                    applyTag(checked, created)
                }
            }
        })
        Dialogs.showActions(activity, "给 ${checked.size} 个文件打标签", actions)
    }

    private fun applyTag(items: List<SimilarImages.Item>, tag: TagStore.Tag) {
        var n = 0
        for (item in items) {
            if (tagStore?.tag(item.relativePath, item.size, tag.id) == true) n++
        }
        toast("已给 $n 个文件打上「${tag.name}」")
    }

    private fun confirmDelete() {
        val checked = rows.filter { it.check.isChecked }.map { it.item }
        if (checked.isEmpty()) return
        val activity = activity() ?: return
        Dialogs.showDeleteConfirm(activity, "删除相似图片",
                "将把 ${checked.size} 个文件移入回收站，可恢复。\n" +
                        "保留的一张不会被删除。") {
            doDelete(checked)
        }
    }

    private fun doDelete(checked: List<SimilarImages.Item>) {
        val snapshot = store
        val targets = ArrayList<SimilarImages.Item>()
        for (item in checked) {
            if (snapshot == null || item.node <= 0) {
                targets.add(item)
                continue
            }
            val decision = DeletePolicy.decide(context, snapshot, item.node, rootPath)
            if (!decision.selectable) {
                toast("跳过：${decision.reason}")
                continue
            }
            targets.add(item)
        }
        if (targets.isEmpty()) return
        delete.isEnabled = false
        delete.text = "正在移入回收站…"
        val batch = Trash.batchId()
        Thread({
            val result = Trash.move(context,
                    targets.map { File(it.path) to it.relativePath }, batch)
            val moved = targets.filter { !File(it.path).exists() }.map { it.node }.toIntArray()
            if (moved.isNotEmpty() && snapshot != null) snapshot.markDeleted(moved)
            handler.post {
                if (result.moved > 0) {
                    toast("已移入回收站 ${result.moved} 个")
                    onDeleted?.invoke(batch, moved)
                    onClose?.invoke()
                } else {
                    toast(if (result.skipped > 0) "移入失败，跳过 ${result.skipped} 个" else "移入失败")
                    updateDelete()
                }
            }
        }, "FileLens-SimilarTrash").start()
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
}
