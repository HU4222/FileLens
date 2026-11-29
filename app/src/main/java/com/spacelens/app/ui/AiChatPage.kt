package com.spacelens.app.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.spacelens.app.core.Fmt
import com.spacelens.app.core.NodeStore
import com.spacelens.app.core.ai.AgentLoop
import com.spacelens.app.core.ai.AiConfig
import com.spacelens.app.core.ai.AiSettings
import com.spacelens.app.core.ai.CostLedger
import com.spacelens.app.core.ai.MemoryStore
import com.spacelens.app.core.ai.Workspace
import java.io.File

/** 多轮对话页：短期记忆 + 显式附带文件；工具循环最多 6 轮。 */
class AiChatPage(
        context: Context,
        private val initialFile: String? = null,
) : LinearLayout(context) {

    var store: NodeStore? = null
    var rootPath: String = ""
    var onClose: (() -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val history = ArrayList<AgentLoop.Msg>()
    private val attached = ArrayList<String>()
    private val messages = LinearLayout(context)
    private val input = EditText(context)
    private val info = TextView(context)
    private val send = Button(context)
    private val scroll = ScrollView(context)
    private var running: AgentLoop.Cancelable? = null
    private val memory = MemoryStore(context)

    init {
        orientation = VERTICAL
        setBackgroundColor(Theme.palette.bg)
        setPadding(dp(16f), dp(8f), dp(16f), dp(8f))

        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(TextView(context).apply {
            text = "AI 对话"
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

        messages.orientation = VERTICAL
        scroll.addView(messages, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        info.textSize = 11f
        info.setTextColor(Theme.palette.muted)
        info.setPadding(0, dp(4f), 0, dp(4f))
        addView(info, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val attach = TextView(context).apply {
            text = "＋ 附带当前文件"
            textSize = 12f
            setTextColor(Theme.palette.brand)
            background = rounded(Theme.palette.brandSoft, Theme.palette.brand, 999f)
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            visibility = if (initialFile != null) View.VISIBLE else View.GONE
            setOnClickListener {
                initialFile?.let {
                    if (!attached.contains(it)) attached.add(it)
                    updateInfo()
                }
            }
        }
        addView(attach, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        input.apply {
            hint = "问文件、目录或相册里的内容"
            textSize = 14f
            minLines = 2
            maxLines = 4
            setTextColor(Theme.palette.text)
            setHintTextColor(Theme.palette.muted)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            background = rounded(Theme.palette.panel, Theme.palette.line, 12f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        addView(input, LayoutParams(LayoutParams.MATCH_PARENT, dp(76f)).apply { topMargin = dp(6f) })
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = updateInfo()
        })

        send.apply {
            text = "发送"
            textSize = 14f
            typeface = Draw.SANS_MEDIUM
            setTextColor(Theme.color.onBrand)
            background = rounded(Theme.palette.brand, Theme.palette.brand, 999f)
            setOnClickListener { confirmSend() }
        }
        addView(send, LayoutParams(LayoutParams.MATCH_PARENT, dp(44f)).apply { topMargin = dp(6f) })

        history.add(AgentLoop.Msg("system",
                "你是 FileLens 的本地文件助手。只能通过只读工具查看文件；" +
                        "不要编造不存在的路径。回答简洁，必要时列出文件路径。"))
        bubble("可以问：最近下载里有哪些大文件？", false)
        updateInfo()
    }

    fun debugSend(text: String) {
        input.setText(text)
        confirmSend()
    }

    private fun confirmSend() {
        val text = input.text?.toString()?.trim().orEmpty()
        if (text.isEmpty() || running != null) return
        if (CostLedger.overBudget(context, AiSettings.load(context))) {
            toast("本月 AI 预算已用完；可在设置里调整预算")
            return
        }
        val prompt = buildPrompt(text)
        val chars = prompt.length
        val files = attached.size
        AlertDialog.Builder(context)
                .setTitle("确认发送")
                .setMessage("本次将发送：$chars 字 + $files 个文件摘要\n\n" +
                        "只发送到你自己配置的 API；不会上传文件内容。")
                .setNegativeButton("取消", null)
                .setPositiveButton("发送") { _, _ -> start(text, prompt) }
                .show()
    }

    private fun start(original: String, prompt: String) {
        running?.cancel()
        input.setText("")
        bubble(original, true)
        val waiting = bubble("正在思考…", false)
        send.isEnabled = false
        send.text = "取消"
        send.setOnClickListener { running?.cancel(); toast("已取消") }
        val loop = AgentLoop(context, store, rootPath)
        running = loop.run(
                history = history,
                userText = prompt,
                onDelta = { reply ->
                    handler.post {
                        waiting.text = reply.ifBlank { "（空回答）" }
                        history.add(AgentLoop.Msg("assistant", reply))
                        memory.setShortContext("最近问题：$original")
                    }
                },
                onTool = { name -> handler.post { waiting.text = "正在调用 $name…" } },
                onDone = { reply ->
                    handler.post {
                        running = null
                        send.isEnabled = true
                        send.text = "发送"
                        send.setOnClickListener { confirmSend() }
                        if (waiting.text.isBlank() || waiting.text == "正在思考…") {
                            waiting.text = reply.text.ifBlank { "（空回答）" }
                            history.add(AgentLoop.Msg("assistant", reply.text))
                        }
                        info.text = "已完成 ${reply.rounds} 轮、${reply.toolCalls} 次工具调用"
                        memory.recordSession("AI 对话", "用户：$original\n助手：${reply.text}")
                        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                    }
                },
                onError = { msg ->
                    handler.post {
                        running = null
                        waiting.text = "失败：$msg"
                        send.isEnabled = true
                        send.text = "发送"
                        send.setOnClickListener { confirmSend() }
                    }
                },
        )
    }

    private fun buildPrompt(user: String): String {
        val sb = StringBuilder()
        val short = memory.shortContext()
        if (short.isNotBlank()) sb.append("短期上下文：").append(short).append('\n')
        if (attached.isNotEmpty()) {
            sb.append("附带文件：\n")
            for (p in attached) {
                val f = File(p)
                sb.append(f.name).append(" · ").append(Fmt.bytes(f.length()))
                        .append(" · ").append(p.replace("/storage/emulated/0/", ""))
                val summary = Workspace(context).summary(p)
                if (!summary.isNullOrBlank()) sb.append("\n摘要：").append(summary.take(300))
                sb.append('\n')
            }
        }
        sb.append("用户：").append(user)
        return sb.toString()
    }

    private fun updateInfo() {
        val text = input.text?.toString().orEmpty()
        info.text = "本次将发送：${text.length + attached.size * 80} 字 + ${attached.size} 个文件摘要"
    }

    private fun bubble(text: String, user: Boolean): TextView {
        val tv = TextView(context).apply {
            this.text = text
            textSize = 13.5f
            setTextColor(if (user) Theme.color.onBrand else Theme.palette.text)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
            background = rounded(if (user) Theme.palette.brand else Theme.palette.panel,
                    if (user) Theme.palette.brand else Theme.palette.line, 12f)
        }
        val lp = LayoutParams(
                if (user) (resources.displayMetrics.widthPixels * 0.78f).toInt()
                else LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT)
        lp.gravity = if (user) Gravity.END else Gravity.START
        lp.topMargin = dp(6f)
        messages.addView(tv, lp)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    private fun toast(t: String) = Toast.makeText(context, t, Toast.LENGTH_SHORT).show()

    private fun rounded(fill: Int, stroke: Int, radiusDp: Float): GradientDrawable =
            GradientDrawable().apply {
                cornerRadius = dp(radiusDp).toFloat()
                setColor(fill)
                setStroke(dp(1f).coerceAtLeast(1), stroke)
            }

    private fun dp(v: Float): Int = (v * resources.displayMetrics.density).toInt()
}
