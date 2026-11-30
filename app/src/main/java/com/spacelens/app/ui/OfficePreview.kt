package com.spacelens.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/**
 * docx / xlsx 预览：用 Apache POI（依赖已由构建脚本接入），只读、不写原文件。
 * 解析在调用方后台线程执行；这里只做提取与渲染。
 */
object OfficePreview {

    const val MAX_BYTES = 20L * 1024 * 1024

    data class Doc(val paragraphs: List<String>, val tables: List<List<List<String>>>)
    data class Sheet(val name: String, val rows: List<List<String>>)

    fun docx(f: File): Doc? = try {
        // 句柄必须关：XWPFDocument 持有 OPC 包（zip），底层就是这个 InputStream 的文件句柄。
        f.inputStream().use { ins ->
            val doc = org.apache.poi.xwpf.usermodel.XWPFDocument(ins)
            try {
                val ps = doc.paragraphs.map { it.text ?: "" }
                val tables = doc.tables.map { t ->
                    (0 until t.rows.size).map { r ->
                        val row = t.getRow(r)
                        if (row == null) emptyList<String>()
                        else row.tableCells.map { it.text ?: "" }
                    }
                }
                Doc(ps, tables)
            } finally {
                // close 失败不能把"已经解析成功"变成 null，单独吞掉
                runCatching { doc.close() }
            }
        }
    } catch (_: Throwable) {
        null
    }

    /** .doc（Word 97-2003）：HWPF 取 Range 文本，按 \r 与单元格符 \u0007 切段。 */
    fun doc(f: File): Doc? = try {
        f.inputStream().use { ins ->
            val doc = org.apache.poi.hwpf.HWPFDocument(ins)
            try {
                val raw = doc.range.text() ?: ""
                Doc(raw.split('\r', '\u0007').map { it.trim() }.filter { it.isNotEmpty() }, emptyList())
            } finally {
                runCatching { doc.close() }
            }
        }
    } catch (t: Throwable) {
        null
    }

    /** .pptx：逐页取 TextShape 文本，段落行按 \n 拆。 */
    fun pptx(f: File): Doc? = try {
        f.inputStream().use { ins ->
            val show = org.apache.poi.xslf.usermodel.XMLSlideShow(ins)
            try {
                val ps = ArrayList<String>()
                for (slide in show.slides) {
                    for (shape in slide.shapes) {
                        if (shape is org.apache.poi.xslf.usermodel.XSLFTextShape) {
                            val t = shape.text ?: continue
                            for (line in t.split('\n')) if (line.isNotBlank()) ps.add(line.trim())
                        }
                    }
                }
                Doc(ps, emptyList())
            } finally {
                runCatching { show.close() }
            }
        }
    } catch (_: Throwable) {
        null
    }

    fun xlsx(f: File): Sheet? = try {
        val wb = org.apache.poi.ss.usermodel.WorkbookFactory.create(f)
        try {
            val sheet = wb.getSheetAt(0)
            val fmt = org.apache.poi.ss.usermodel.DataFormatter()
            val rows = ArrayList<List<String>>()
            val last = sheet.lastRowNum.coerceIn(0, 500)
            for (r in 0..last) {
                val row = sheet.getRow(r)
                if (row == null) {
                    rows.add(emptyList())
                    continue
                }
                val cells = ArrayList<String>()
                val it = row.cellIterator()
                var guard = 0
                while (it.hasNext() && guard < 64) {
                    cells.add(fmt.formatCellValue(it.next()))
                    guard++
                }
                rows.add(cells)
            }
            Sheet(sheet.sheetName ?: "Sheet1", rows)
        } finally {
            wb.close()
        }
    } catch (_: Throwable) {
        null
    }

    /** docx：段落 + 表格文本，放进可滚动 TextView。 */
    fun docxView(context: Context, doc: Doc): View {
        val sb = StringBuilder()
        for (p in doc.paragraphs) sb.append(p).append('\n')
        for (t in doc.tables) {
            sb.append('\n')
            for (row in t) sb.append(row.joinToString(" | ")).append('\n')
        }
        val tv = TextView(context).apply {
            text = sb.toString()
            textSize = 14f
            setLineSpacing(0f, 1.45f)
            setTextColor(Theme.palette.text)
            setTextIsSelectable(true)
            setPadding(dp(context, 14f), dp(context, 12f), dp(context, 14f), dp(context, 24f))
        }
        return ScrollView(context).apply { addView(tv) }
    }

    /** xlsx：Canvas 表格，横向滚动。 */
    fun sheetView(context: Context, sheet: Sheet): View {
        val table = TableView(context, sheet.rows)
        val h = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = true
            addView(table)
        }
        return ScrollView(context).apply { addView(h) }
    }

    private fun dp(context: Context, v: Float): Int =
            (v * context.resources.displayMetrics.density).toInt()

    /** 首行加粗、列宽按内容自适应（上限 200dp），超出横向滚动。 */
    private class TableView(
            context: Context,
            private val rows: List<List<String>>,
    ) : View(context) {

        private val d = resources.displayMetrics.density
        private val pad = 6f * d
        private val rowH = 22f * d
        private val maxCol = 200f * d
        private val cols = (rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
        private val widths = FloatArray(cols) { 40f * d }

        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12f * d
            color = Theme.palette.text
        }
        private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12f * d
            color = Theme.palette.text
            typeface = Draw.SANS_MEDIUM
        }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Theme.palette.line
            strokeWidth = 1f * d
        }
        private val cell = RectF()

        init {
            for (c in 0 until cols) {
                var w = 40f * d
                for (r in rows.indices) {
                    val s = rows[r].getOrNull(c) ?: continue
                    w = maxOf(w, textPaint.measureText(s) + pad * 2)
                }
                widths[c] = w.coerceAtMost(maxCol)
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(widths.sum().toInt().coerceAtLeast(1),
                    (rows.size * rowH).toInt().coerceAtLeast(1))
        }

        override fun onDraw(canvas: Canvas) {
            var y = 0f
            for (r in rows.indices) {
                var x = 0f
                val head = r == 0
                for (c in 0 until cols) {
                    val w = widths[c]
                    cell.set(x, y, x + w, y + rowH)
                    val s = rows[r].getOrNull(c).orEmpty()
                    canvas.save()
                    canvas.clipRect(cell)
                    canvas.drawText(s, x + pad, y + rowH * 0.7f, if (head) headPaint else textPaint)
                    canvas.restore()
                    canvas.drawLine(x + w, y, x + w, y + rowH, line)
                    x += w
                }
                canvas.drawLine(0f, y + rowH, widths.sum(), y + rowH, line)
                y += rowH
            }
        }
    }

    /** 顶部提示条：只显示文本/表格。 */
    fun tip(context: Context): TextView = TextView(context).apply {
        text = "仅显示文本/表格内容，不含图片、图表、公式"
        textSize = 11f
        gravity = Gravity.CENTER
        setTextColor(Theme.palette.muted)
        setPadding(dp(context, 8f), dp(context, 6f), dp(context, 8f), dp(context, 6f))
    }
}
