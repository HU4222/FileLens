package com.spacelens.app.core.ai

import android.content.Context
import com.spacelens.app.core.NodeStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * 带工具循环的对话代理。
 * 最多 6 轮；工具只有 search_files / list_dir / dir_stats，全部只读。
 */
class AgentLoop(
        private val context: Context,
        private val store: NodeStore?,
        private val rootPath: String,
) {

    data class Call(val id: String, val name: String, val args: String)
    data class Msg(val role: String, val content: String,
                   val calls: List<Call> = emptyList(), val toolCallId: String = "")

    data class Reply(val text: String, val rounds: Int, val toolCalls: Int)

    interface Cancelable { fun cancel() }

    fun run(
            history: List<Msg>,
            userText: String,
            onDelta: (String) -> Unit,
            onTool: (String) -> Unit = {},
            onDone: (Reply) -> Unit,
            onError: (String) -> Unit,
    ): Cancelable {
        val config = AiSettings.load(context)
        val key = KeyVault(context).apiKey
        if (!config.enabled || config.localOnly || key.isNullOrBlank()) {
            onError("AI 未配置或已开启仅本地模式")
            return object : Cancelable { override fun cancel() {} }
        }
        var canceled = false
        val t = Thread({
            try {
                val msgs = ArrayList<Msg>(history)
                msgs.add(Msg("user", userText))
                var rounds = 0
                var tools = 0
                while (rounds < 6 && !canceled) {
                    android.util.Log.i("FileLens-AiLoop", "round=${rounds + 1} msgs=${msgs.size}")
                    val resp = request(config, key, msgs)
                    val msg = resp.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                            ?: throw IllegalStateException("响应缺少 message")
                    val text = msg.optString("content", "")
                    val calls = parseCalls(msg.optJSONArray("tool_calls"))
                    android.util.Log.i("FileLens-AiLoop", "calls=${calls.size} text=${text.length}")
                    if (calls.isEmpty()) {
                        if (!canceled) onDelta(text)
                        onDone(Reply(text, rounds + 1, tools))
                        return@Thread
                    }
                    rounds++
                    tools += calls.size
                    msgs.add(Msg("assistant", text, calls))
                    for (c in calls) {
                        if (canceled) break
                        android.util.Log.i("FileLens-AiLoop", "tool=${c.name}")
                        onTool(c.name)
                        val result = runTool(c)
                        android.util.Log.i("FileLens-AiLoop", "tool result=${result.take(80)}")
                        msgs.add(Msg("tool", result, toolCallId = c.id))
                    }
                }
                onError("工具调用超过 6 轮，已停止；请缩小问题范围")
            } catch (t: Throwable) {
                android.util.Log.w("FileLens-AiLoop", "failed ${t.javaClass.simpleName} ${t.message}")
                if (!canceled) onError(t.message ?: "对话失败")
            }
        }, "FileLens-AiLoop")
        t.isDaemon = true
        t.start()
        return object : Cancelable { override fun cancel() { canceled = true } }
    }

    private fun request(config: AiConfig, key: String, msgs: List<Msg>): JSONObject {
        val arr = JSONArray()
        for (m in msgs) {
            val o = JSONObject().put("role", m.role).put("content", m.content)
            if (m.calls.isNotEmpty()) {
                val cs = JSONArray()
                for (c in m.calls) cs.put(JSONObject().put("id", c.id).put("type", "function")
                        .put("function", JSONObject().put("name", c.name).put("arguments", c.args)))
                o.put("tool_calls", cs)
            }
            if (m.toolCallId.isNotEmpty()) o.put("tool_call_id", m.toolCallId)
            arr.put(o)
        }
        val tools = JSONArray()
                .put(tool("search_files", "按文件名/路径搜索文件，返回最多 10 条",
                        JSONObject().put("type", "object").put("properties",
                                JSONObject().put("q", JSONObject().put("type", "string")))
                                .put("required", JSONArray().put("q"))))
                .put(tool("list_dir", "列出目录下一层文件",
                        JSONObject().put("type", "object").put("properties",
                                JSONObject().put("path", JSONObject().put("type", "string")))
                                .put("required", JSONArray().put("path"))))
                .put(tool("dir_stats", "统计目录文件数与总大小",
                        JSONObject().put("type", "object").put("properties",
                                JSONObject().put("path", JSONObject().put("type", "string")))
                                .put("required", JSONArray().put("path"))))
        val body = JSONObject().put("model", config.chatModel).put("stream", false)
                .put("messages", arr).put("tools", tools).toString()
        val c = (URL(AiSettings.chatEndpoint(config.baseUrl)).openConnection()
                as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 120_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Authorization", "Bearer $key")
        }
        try {
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code !in 200..299) {
                val detail = runCatching {
                    (c.errorStream ?: c.inputStream).bufferedReader().readText().take(300)
                }.getOrDefault("")
                throw IllegalStateException("HTTP $code ${AiErrors.snippet(detail)}")
            }
            val text = BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8))
                    .use { it.readText() }
            CostLedger.record(context, CostLedger.estimateMessages(msgs.map {
                ApiClient.ChatMessage(it.role, it.content)
            }), CostLedger.estimateTokens(text))
            return JSONObject(text)
        } finally {
            runCatching { c.disconnect() }
        }
    }

    private fun tool(name: String, desc: String, params: JSONObject): JSONObject =
            JSONObject().put("type", "function").put("function", JSONObject()
                    .put("name", name).put("description", desc).put("parameters", params))

    private fun parseCalls(arr: JSONArray?): List<Call> {
        if (arr == null) return emptyList()
        val out = ArrayList<Call>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val f = o.optJSONObject("function") ?: continue
            out.add(Call(o.optString("id"), f.optString("name"), f.optString("arguments")))
        }
        return out
    }

    private fun runTool(c: Call): String = try {
        val args = JSONObject(c.args.ifBlank { "{}" })
        when (c.name) {
            "search_files" -> search(args.optString("q"))
            "list_dir" -> listDir(args.optString("path"))
            "dir_stats" -> dirStats(args.optString("path"))
            else -> "未知工具：${c.name}"
        }
    } catch (e: Exception) {
        "工具执行失败：${e.javaClass.simpleName}"
    }

    private fun search(q: String): String {
        if (q.isBlank()) return "q 为空"
        val s = store ?: return "尚未扫描"
        val out = ArrayList<String>()
        s.read {
            for (i in 1 until s.count) {
                if (out.size >= 10) break
                if (s.flagsOf(i) and NodeStore.FILE == 0) continue
                val name = s.nameOf(i)
                val rel = s.relativePathOf(i)
                if (DocText.isSensitive(name, rel)) continue
                if (name.contains(q, true) || rel.contains(q, true)) {
                    out.add(s.absolutePathOf(rootPath, i) + "  (" + FmtProxy.bytes(s.sizeOf(i)) + ")")
                }
            }
        }
        return if (out.isEmpty()) "没有匹配文件" else out.joinToString("\n")
    }

    private fun listDir(path: String): String {
        val f = safe(path) ?: return "路径不在允许范围"
        val children = f.listFiles() ?: return "目录不存在或无权限"
        return children.take(60).joinToString("\n") { c ->
            (if (c.isDirectory) "[D] " else "[F] ") + c.name
        }.ifEmpty { "空目录" }
    }

    private fun dirStats(path: String): String {
        val f = safe(path) ?: return "路径不在允许范围"
        var files = 0
        var size = 0L
        f.walkTopDown().maxDepth(3).forEach {
            if (it.isFile) { files++; size += it.length() }
        }
        return "文件 $files 个，共 ${FmtProxy.bytes(size)}"
    }

    private fun safe(path: String): File? {
        val root = File(rootPath).canonicalFile
        val f = File(if (path.isBlank()) rootPath else path).canonicalFile
        return if (f.path == root.path || f.path.startsWith(root.path + File.separator)) f else null
    }

    private object FmtProxy {
        fun bytes(v: Long): String = when {
            v >= 1L shl 30 -> String.format("%.1f GB", v / (1L shl 30).toDouble())
            v >= 1L shl 20 -> String.format("%.1f MB", v / (1L shl 20).toDouble())
            v >= 1L shl 10 -> String.format("%.1f KB", v / (1L shl 10).toDouble())
            else -> "$v B"
        }
    }
}
