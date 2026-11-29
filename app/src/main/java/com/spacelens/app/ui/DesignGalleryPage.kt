package com.spacelens.app.ui

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Debug 画廊：设计系统组件的唯一人工验收入口。
 * 只新增，不迁移旧页面；新增文件里不出现颜色字面量和裸时长。
 */
class DesignGalleryPage(context: Context) : LinearLayout(context) {

    var onClose: (() -> Unit)? = null
    private val animated = ArrayList<View>()

    init {
        orientation = VERTICAL
        setBackgroundColor(Theme.palette.bg)
        setPadding(0, 0, 0, dp(Space.xl))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(Space.l), dp(Space.m), dp(Space.l), dp(Space.s))
        }
        header.addView(TextView(context).apply {
            text = "设计系统画廊"
            textSize = Type.title
            setTextColor(Theme.palette.text)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val replay = Ui.button(context, "重播", Ui.Style.SECONDARY) { replay() }
        header.addView(replay, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
        val close = Ui.button(context, "关闭", Ui.Style.SECONDARY) { onClose?.invoke() }
        header.addView(close, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply {
            leftMargin = dp(Space.s)
        })
        addView(header, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(context)
        val body = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(Space.l), 0, dp(Space.l), dp(Space.xxl))
        }
        scroll.addView(body, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scroll, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        body.addView(Ui.section(context, "卡片与区块", "规范 §5"))
        buildCard(body)
        buildRows(body)
        buildButtons(body)
        buildStates(body)
        buildHint(body)
        buildPath(body)
        buildNumbers(body)
        buildEmpty(body)
        buildDivider(body)

        body.post { replay() }
    }

    private fun buildCard(body: LinearLayout) {
        val card = Ui.card(body)
        card.addView(TextView(context).apply {
            text = "卡片"
            textSize = Type.headline
            setTextColor(Theme.palette.text)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        card.addView(note("Radius.L 18dp · Space.m 12dp · Shadow.rest()"))
        card.addView(TextView(context).apply {
            text = "这是一个标准卡片。圆角、内边距、阴影、描边全部来自 Token。"
            textSize = Type.body
            setTextColor(Theme.palette.text2)
            setPadding(0, dp(Space.s), 0, 0)
        })
        animated.add(card)
    }

    private fun buildRows(body: LinearLayout) {
        body.addView(Ui.section(context, "列表行", "Ui.row"))
        val card = Ui.card(body)
        card.addView(Ui.row(context, "第一行", "无分隔线 · 56dp", "值", first = true))
        card.addView(Ui.row(context, "第二行", "底部分隔线 · 130ms 按压", "进入"))
        card.addView(Ui.row(context, "第三行", "单行标题 + 右侧值", "42"))
        card.addView(note("Space.m · 56dp · Motion.pressable(PRESS)"))
        animated.add(card)
    }

    private fun buildButtons(body: LinearLayout) {
        body.addView(Ui.section(context, "按钮三态", "Ui.button"))
        val card = Ui.card(body)
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val primary = Ui.button(context, "Primary", Ui.Style.PRIMARY) { }
        val secondary = Ui.button(context, "Secondary", Ui.Style.SECONDARY) { }
        val danger = Ui.button(context, "Danger", Ui.Style.DANGER) { }
        listOf(primary, secondary, danger).forEachIndexed { i, b ->
            val lp = LinearLayout.LayoutParams(0, dp(44), 1f)
            if (i > 0) lp.leftMargin = dp(Space.s)
            row.addView(b, lp)
        }
        card.addView(row)
        card.addView(note("44dp 高 · Radius.M 14dp · Primary/Secondary/Danger"))
        animated.add(card)
    }

    private fun buildStates(body: LinearLayout) {
        body.addView(Ui.section(context, "空态三变体", "Ui.state"))
        val noData = Ui.card(body)
        noData.addView(Ui.state(context, Ui.StateVariant.NO_DATA, "还没有扫描",
                "先扫描一次，才能看到文件分布", "开始扫描") { })
        noData.addView(note("NoData：告诉用户下一步做什么"))
        val noResult = Ui.card(body)
        noResult.addView(Ui.state(context, Ui.StateVariant.NO_RESULT, "没有找到匹配的文件",
                "试试清除筛选或换一个关键词", "清除筛选") { })
        noResult.addView(note("NoResult：告诉用户怎么改条件"))
        val error = Ui.card(body)
        error.addView(Ui.state(context, Ui.StateVariant.ERROR, "路径不可访问",
                "权限被拒绝", "重试") { })
        error.addView(note("Error：必须说明原因"))
    }

    private fun buildHint(body: LinearLayout) {
        body.addView(Ui.section(context, "一次性提示条", "Ui.hintBar"))
        val card = Ui.card(body)
        card.addView(Ui.hintBar(context, "gallery_demo",
                "相册整理只做标记，删除必须经系统回收站确认。", "知道了") { })
        card.addView(note("关闭后按 key 永久记住；重启不再出现"))
    }

    private fun buildPath(body: LinearLayout) {
        body.addView(Ui.section(context, "长路径", "Ui.pathText"))
        val card = Ui.card(body)
        card.addView(Ui.pathText(context,
                "/storage/emulated/0/DCIM/Camera/2026/11/29/" +
                        "IMG_20261129_173045_very_long_name_for_overflow_test.jpg"))
        card.addView(note("最多 2 行 · 末尾渐隐 · 点击看完整并复制"))
    }

    private fun buildNumbers(body: LinearLayout) {
        body.addView(Ui.section(context, "等宽数字", "Type.mono + tnum"))
        val card = Ui.card(body)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Ui.numberText(context, "1.2 GB"), LinearLayout.LayoutParams(0, dp(40), 1f))
        row.addView(Ui.numberText(context, "11.3 MB"), LinearLayout.LayoutParams(0, dp(40), 1f))
        card.addView(row)
        card.addView(note("数字列对齐，列表滚动时不左右跳动"))
    }

    private fun buildEmpty(body: LinearLayout) {
        body.addView(Ui.section(context, "空态", "Ui.empty"))
        val card = Ui.card(body)
        card.addView(Ui.empty(context, "这里还没有内容", "重试") { })
        card.addView(note("居中说明 + 一个按钮 · Space.xl/xxl"))
        animated.add(card)
    }

    private fun buildDivider(body: LinearLayout) {
        body.addView(Ui.section(context, "分隔线", "Ui.divider"))
        val card = Ui.card(body)
        card.addView(TextView(context).apply {
            text = "上方内容"
            textSize = Type.body
            setTextColor(Theme.palette.text2)
        })
        card.addView(Ui.divider(context))
        card.addView(TextView(context).apply {
            text = "下方内容"
            textSize = Type.body
            setTextColor(Theme.palette.text2)
            setPadding(0, dp(Space.s), 0, 0)
        })
        card.addView(note("1px · line 色 · 左边距 Space.m"))
        animated.add(card)
    }

    private fun note(text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = Type.caption
        setTextColor(Theme.palette.muted)
        setPadding(0, dp(Space.s), 0, 0)
    }

    private fun replay() {
        animated.forEach {
            it.alpha = 1f
            it.translationY = 0f
        }
        Motion.stagger(animated)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        fun isDebug(): Boolean = com.spacelens.app.BuildConfig.DEBUG
    }
}
