package com.spacelens.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import com.spacelens.app.core.Fmt
import com.spacelens.app.core.NodeStore
import com.spacelens.app.core.ai.TagStore
import java.io.File

/**
 * 标签分类页：标签列表 → 标签下的文件。
 *
 * 进入标签时先做失效检测（文件被移动/删除/大小变化），清掉记录并提示条数。
 * 点文件跳到它真实所在目录；跳转由 MainActivity 复用现有的 showTreeAt()。
 */
class CategoryPage(context: Context) : LinearLayout(context) {

    var store: NodeStore? = null
    var rootPath: String = ""
    var tagStore: TagStore? = null
    var onClose: (() -> Unit)? = null
    var onOpenLocation: ((Int) -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val title = TextView(context)
    private val subtitle = TextView(context)
    private val notice = TextView(context)
    private val actionRow = LinearLayout(context)
    private val list = ListView(context)

    private val empty = TextView(context)
    private val adapter = Adapter()

    private var tags: List<TagStore.Tag> = emptyList()
    private var files: List<TagStore.FileRef> = emptyList()
    private var openTag: TagStore.Tag? = null
    private var counts = HashMap<Int, Int>()
    private var sizes = HashMap<Int, Long>()

    init {
        orientation = VERTICAL
        setBackgroundColor(Theme.palette.bg)
        setPadding(dp(18f), dp(10f), dp(18f), 0)

        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(title.apply {
            text = "标签分类"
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

        subtitle.apply {
            textSize = 12f
            setTextColor(Theme.palette.muted)
            setPadding(dp(2f), 0, 0, dp(8f))
        }
        addView(subtitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        notice.apply {
            textSize = 12f
            setTextColor(Theme.palette.warn)
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            background = rounded(Theme.palette.panelSunken, Theme.palette.line, 10f)
            visibility = View.GONE
        }
        addView(notice, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        actionRow.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f), 0, dp(6f))
        }
        addView(actionRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        empty.apply {
            text = "还没有标签"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Theme.palette.muted)
            visibility = View.GONE
        }
        addView(empty, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        list.divider = null
        list.dividerHeight = 0
        list.isVerticalScrollBarEnabled = false
        list.clipToPadding = false
        list.setPadding(0, 0, 0, dp(20f))
        list.adapter = adapter
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        refreshList()
    }

    /**
     * 进页渐入由 Insets.applyDialog() 统一负责（对话框 attach 后对 content 调 Motion.enter），
     * 这里不再单独对内容容器播一次，否则两层 alpha/位移叠加，入场会重一倍。
     */
    fun onShown() {
        refreshList()
    }

    // ------------------------------------------------------------ 标签列表

    private fun refreshList() {
        openTag = null
        title.text = "标签分类"
        notice.visibility = View.GONE
        tags = tagStore?.tags().orEmpty()
        counts.clear()
        sizes.clear()
        for (tag in tags) {
            val refs = tagStore?.filesOf(tag.id).orEmpty()
            counts[tag.id] = refs.size
            sizes[tag.id] = refs.sumOf { it.size }
        }
        subtitle.text = "${tags.size} 个标签"
        buildActions(showNew = true, showBack = false)
        empty.text = "还没有标签，点右上角「新建」"
        empty.visibility = if (tags.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (tags.isEmpty()) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
    }

    // ------------------------------------------------------------ 标签详情

    private fun showTag(tag: TagStore.Tag) {
        val pruned = tagStore?.pruneMissing(rootPath) ?: 0
        openTag = tag
        title.text = "标签：${tag.name}"
        files = tagStore?.filesOf(tag.id).orEmpty().sortedBy { it.relativePath }
        subtitle.text = "${files.size} 个文件 · ${Fmt.bytes(files.sumOf { it.size })}"
        buildActions(showNew = false, showBack = true, tag = tag)
        if (pruned > 0) {
            showNotice("已清理 $pruned 条失效记录")
            Toast.makeText(context, "已清理 $pruned 条失效记录", Toast.LENGTH_SHORT).show()
        } else {
            notice.visibility = View.GONE
        }
        empty.text = "这个标签下没有文件"
        empty.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (files.isEmpty()) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
    }

    private fun buildActions(showNew: Boolean, showBack: Boolean, tag: TagStore.Tag? = null) {
        actionRow.removeAllViews()
        if (showBack) {
            actionRow.addView(chip("‹ 返回") { refreshList() })
        }
        if (showNew) {
            actionRow.addView(chip("＋ 新建标签") { createTag() })
        }
        if (tag != null) {
            actionRow.addView(chip("改名") { renameTag(tag) })
            actionRow.addView(chip("删除标签", danger = true) { deleteTag(tag) })
        }
        actionRow.addView(chip("刷新") {
            if (openTag == null) refreshList() else showTag(openTag!!)
        })
    }

    private fun chip(text: String, danger: Boolean = false, click: () -> Unit): TextView =
            TextView(context).apply {
                this.text = text
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(if (danger) Theme.palette.danger else Theme.palette.brand)
                setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
                background = rounded(
                        if (danger) Theme.palette.panelSunken else Theme.palette.brandSoft,
                        if (danger) Theme.palette.line else Theme.palette.brand, 999f)
                setOnClickListener { click() }
                Motion.pressable(this)
                val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                lp.rightMargin = dp(8f)
                layoutParams = lp
            }

    private fun createTag() {
        val activity = activity() ?: return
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
                toast("已创建「${created.name}」")
                refreshList()
            }
        }
    }

    private fun renameTag(tag: TagStore.Tag) {
        val activity = activity() ?: return
        Dialogs.showInput(activity, "标签改名", "标签名称", tag.name, "保存") { raw ->
            val name = raw.trim()
            if (name.isEmpty()) {
                toast("标签名不能为空")
                return@showInput
            }
            if (tagStore?.renameTag(tag.id, name) == true) {
                toast("已改名为「$name」")
                showTag(tagStore!!.tags().first { it.id == tag.id })
            } else {
                toast("改名失败：名称为空或重名")
            }
        }
    }

    private fun deleteTag(tag: TagStore.Tag) {
        val activity = activity() ?: return
        Dialogs.showMessage(activity, "删除标签",
                "将删除标签「${tag.name}」及其 ${counts[tag.id] ?: 0} 条文件记录。\n" +
                        "只删标签，不删文件。",
                positive = "删除",
                onPositive = {
                    if (tagStore?.deleteTag(tag.id) == true) {
                        toast("标签已删除")
                        refreshList()
                    }
                },
                negative = "取消") 
    }

    private fun showNotice(text: String) {
        notice.text = text
        notice.visibility = View.VISIBLE
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            if (notice.text == text) notice.visibility = View.GONE
        }, 4_000L)
    }

    // ------------------------------------------------------------ 列表

    private inner class Adapter : BaseAdapter() {
        override fun getCount(): Int = if (openTag == null) tags.size else files.size

        override fun getItem(position: Int): Any? =
                if (openTag == null) tags.getOrNull(position) else files.getOrNull(position)

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            return if (openTag == null) tagRow(position) else fileRow(position)
        }
    }

    private fun tagRow(position: Int): View {
        val tag = tags[position]
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(11f), dp(12f), dp(11f))
            background = rounded(Theme.palette.panel, Theme.palette.line, 12f)
            isClickable = true
            setOnClickListener { showTag(tag) }
        }
        val dot = View(context).apply {
            background = rounded(tag.color, tag.color, 999f)
        }
        row.addView(dot, LayoutParams(dp(10f), dp(10f)))
        val mid = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(10f), 0, 0, 0)
        }
        mid.addView(TextView(context).apply {
            text = tag.name
            textSize = 15f
            typeface = Draw.SANS_MEDIUM
            setTextColor(Theme.palette.text)
        })
        mid.addView(TextView(context).apply {
            text = "${counts[tag.id] ?: 0} 个文件 · ${Fmt.bytes(sizes[tag.id] ?: 0L)}"
            textSize = 11f
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(3f), 0, 0)
        })
        row.addView(mid, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(context).apply {
            text = "›"
            textSize = 18f
            setTextColor(Theme.palette.muted)
        })
        return row
    }

    private fun fileRow(position: Int): View {
        val ref = files[position]
        val name = ref.relativePath.substringAfterLast('/')
        val dir = ref.relativePath.substringBeforeLast('/', "")
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = rounded(Theme.palette.panel, Theme.palette.line, 12f)
            isClickable = true
            setOnLongClickListener {
                activity()?.let { a ->
                    Dialogs.showActions(a, name, listOf(
                            Dialogs.Action("从标签移除") {
                                openTag?.let { tag ->
                                    tagStore?.untag(ref.relativePath, ref.size, tag.id)
                                    toast("已从标签移除")
                                    showTag(tag)
                                }
                            },
                    ))
                }
                true
            }
            setOnClickListener { jump(ref) }
        }
        val mid = LinearLayout(context).apply { orientation = VERTICAL }
        mid.addView(TextView(context).apply {
            text = name
            textSize = 14f
            setTextColor(Theme.palette.text)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
        mid.addView(TextView(context).apply {
            text = (if (dir.isEmpty()) "根目录" else dir) + " · ${Fmt.bytes(ref.size)}"
            textSize = 11f
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(3f), 0, 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
        row.addView(mid, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(context).apply {
            text = "›"
            textSize = 18f
            setTextColor(Theme.palette.muted)
        })
        return row
    }

    private fun jump(ref: TagStore.FileRef) {
        val snapshot = store
        if (snapshot == null || snapshot.count <= 1) {
            toast("先扫描后再跳转")
            return
        }
        val abs = File(rootPath, ref.relativePath).absolutePath
        val node = snapshot.indexOfPath(rootPath, abs)
        if (node > 0) {
            onOpenLocation?.invoke(node)
        } else {
            toast("文件不在当前索引里，重新扫描后再试")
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
                if (fill == Color.TRANSPARENT) setColor(Theme.palette.panel)
            }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()
}
