package com.spacelens.app.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.spacelens.app.core.ai.MemoryStore

/** 长期记忆管理：列表 + 分类筛选 + 新增/编辑/删除。 */
class MemoryPage(context: Context) : LinearLayout(context) {

    var onClose: (() -> Unit)? = null
    var onPickWorkspace: (() -> Unit)? = null
    private val store = MemoryStore(context)
    private val handler = Handler(Looper.getMainLooper())
    private val list = LinearLayout(context)
    private val status = TextView(context)
    private var filter = "全部"

    init {
        orientation = VERTICAL
        setBackgroundColor(Theme.palette.bg)
        setPadding(dp(16f), dp(8f), dp(16f), dp(8f))

        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(TextView(context).apply {
            text = "长期记忆"
            textSize = 22f
            typeface = Draw.SANS_MEDIUM
            setTextColor(Theme.palette.text)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(TextView(context).apply {
            text = "关闭"
            textSize = 13f
            setTextColor(Theme.palette.muted)
            setPadding(dp(8f), dp(8f), 0, dp(8f))
            setOnClickListener { onClose?.invoke() }
        })
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, dp(50f)))

        val filters = LinearLayout(context).apply { orientation = HORIZONTAL }
        for (c in arrayOf("全部", "项目", "偏好", "灵感")) {
            val tv = TextView(context).apply {
                text = c
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                setOnClickListener { filter = c; render() }
            }
            val lp = LayoutParams(LayoutParams.WRAP_CONTENT, dp(34f))
            lp.rightMargin = dp(6f)
            filters.addView(tv, lp)
        }
        addView(filters, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        status.textSize = 12f
        status.setTextColor(Theme.palette.muted)
        status.setPadding(0, dp(6f), 0, dp(4f))
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(context)
        list.orientation = VERTICAL
        scroll.addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val add = Button(context).apply {
            text = "新增长期记忆（需确认）"
            textSize = 14f
            setTextColor(Theme.color.onBrand)
            background = rounded(Theme.palette.brand, Theme.palette.brand, 999f)
            setOnClickListener { edit(null) }
        }
        addView(add, LayoutParams(LayoutParams.MATCH_PARENT, dp(46f)).apply { topMargin = dp(8f) })
        addView(TextView(context).apply {
            text = if (com.spacelens.app.core.ai.Workspace(context).hasExternal())
                "外部工作区已连接" else "选择外部工作区目录（SAF，可回退私有区）"
            textSize = 11f
            setTextColor(Theme.palette.muted)
            setPadding(0, dp(6f), 0, dp(4f))
            setOnClickListener { onPickWorkspace?.invoke() }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        render()
    }

    private fun render() {
        list.removeAllViews()
        val items = store.longTerm().filter { filter == "全部" || it.category == filter }
        status.text = "共 ${store.longTerm().size} 条 · 当前 ${items.size} 条；" +
                "长期记忆只在确认后写入"
        if (items.isEmpty()) {
            list.addView(TextView(context).apply {
                text = "还没有长期记忆。\n对话里确认过的项目/偏好/灵感会出现在这里。"
                textSize = 13f
                setTextColor(Theme.palette.muted)
                setPadding(0, dp(20f), 0, 0)
            })
            return
        }
        for (item in items) {
            val card = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = rounded(Theme.palette.panel, Theme.palette.line, 12f)
                setOnClickListener { edit(item) }
            }
            card.addView(TextView(context).apply {
                text = "${item.category} · ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",
                        java.util.Locale.US).format(java.util.Date(item.confirmedAt))}"
                textSize = 11f
                setTextColor(Theme.palette.brand)
            })
            card.addView(TextView(context).apply {
                text = item.text
                textSize = 13f
                setTextColor(Theme.palette.text)
                setPadding(0, dp(4f), 0, dp(4f))
            })
            if (item.files.isNotEmpty()) {
                card.addView(TextView(context).apply {
                    text = "关联 ${item.files.size} 个文件"
                    textSize = 10f
                    setTextColor(Theme.palette.muted)
                })
            }
            card.addView(TextView(context).apply {
                text = "删除"
                textSize = 11f
                setTextColor(Theme.palette.danger)
                setPadding(0, dp(6f), 0, 0)
                setOnClickListener {
                    AlertDialog.Builder(context).setTitle("删除长期记忆")
                            .setMessage("删除后不可恢复；相关索引会同步清理。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除") { _, _ ->
                                store.delete(item.id)
                                render()
                            }.show()
                }
            })
            val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(8f)
            list.addView(card, lp)
        }
    }

    private fun edit(item: MemoryStore.Item?) {
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(18f), dp(8f), dp(18f), 0)
        }
        val category = EditText(context).apply {
            hint = "类别：项目 / 偏好 / 灵感"
            setText(item?.category ?: "项目")
            textSize = 13f
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = Ui.inputBackground(context)
        }
        val body = EditText(context).apply {
            hint = "长期记忆正文"
            setText(item?.text ?: "")
            textSize = 13f
            minLines = 3
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = Ui.inputBackground(context)
        }
        box.addView(category, LayoutParams(LayoutParams.MATCH_PARENT, dp(48f)))
        box.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, dp(110f)))
        val dialog = AlertDialog.Builder(context)
                .setTitle(if (item == null) "新增长期记忆" else "修正长期记忆")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("确认保存") { _, _ ->
                    val text = body.text.toString().trim()
                    if (text.isEmpty()) return@setPositiveButton
                    val cat = category.text.toString().trim().ifBlank { "项目" }
                    if (item == null) store.confirm(cat, text) else store.update(
                            item.id, cat, text, item.files)
                    render()
                }.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(Theme.palette.brand)
        }
        dialog.show()
    }

    private fun rounded(fill: Int, stroke: Int, radiusDp: Float): GradientDrawable =
            GradientDrawable().apply {
                cornerRadius = dp(radiusDp).toFloat()
                setColor(fill)
                setStroke(dp(1f).coerceAtLeast(1), stroke)
            }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()
}
