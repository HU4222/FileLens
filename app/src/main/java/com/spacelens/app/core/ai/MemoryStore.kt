package com.spacelens.app.core.ai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 三层记忆：
 * - 完整会话：sessions/ 下按天 JSON，保留 30 天；
 * - 短期上下文：memory.json 的 short 字段，当前任务用；
 * - 长期记忆：memory.json 的 long 字段，只能 confirm() 写入。
 */
class MemoryStore(context: Context) {

    data class Item(
            val id: String,
            val category: String,
            val text: String,
            val files: List<String>,
            val confirmedAt: Long,
    )

    private val ws = Workspace(context)
    private val file = File(ws.memoryDir, "memory.json")

    fun longTerm(): List<Item> = read().optJSONArray("long")?.let { arr ->
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::parse) }
    } ?: emptyList()

    /** 用户确认后写长期记忆。没有 confirmed=true 的入口不落长期区。 */
    fun confirm(category: String, text: String, files: List<String> = emptyList()): Item {
        val item = Item("m" + System.currentTimeMillis(), category, text,
                files, System.currentTimeMillis())
        val root = read()
        val arr = root.optJSONArray("long") ?: JSONArray()
        arr.put(JSONObject()
                .put("id", item.id).put("category", item.category).put("text", item.text)
                .put("files", JSONArray(item.files)).put("confirmedAt", item.confirmedAt))
        root.put("long", arr)
        write(root)
        return item
    }

    fun update(id: String, category: String, text: String, files: List<String>): Boolean {
        val root = read()
        val arr = root.optJSONArray("long") ?: return false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") == id) {
                o.put("category", category).put("text", text).put("files", JSONArray(files))
                o.put("confirmedAt", System.currentTimeMillis())
                write(root)
                return true
            }
        }
        return false
    }

    fun delete(id: String): Boolean {
        val root = read()
        val arr = root.optJSONArray("long") ?: return false
        val next = JSONArray()
        var removed = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") == id) removed = true else next.put(o)
        }
        if (!removed) return false
        root.put("long", next)
        write(root)
        return true
    }

    fun shortContext(): String = read().optString("short", "")

    fun setShortContext(text: String) {
        val root = read().put("short", text.take(2000))
        write(root)
    }

    fun recordSession(title: String, transcript: String) {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val f = File(ws.sessionDir, "$day.jsonl")
        runCatching {
            f.appendText(JSONObject().put("title", title).put("at", System.currentTimeMillis())
                    .put("text", transcript).toString() + "\n", Charsets.UTF_8)
        }
        pruneSessions()
    }

    fun pruneSessions() {
        val cutoff = System.currentTimeMillis() - 30L * 24 * 3600 * 1000
        ws.sessionDir.listFiles()?.forEach { f ->
            if (f.isFile && f.lastModified() < cutoff) f.delete()
        }
    }

    private fun read(): JSONObject = runCatching {
        if (file.isFile) JSONObject(file.readText(Charsets.UTF_8)) else JSONObject()
    }.getOrDefault(JSONObject())

    private fun write(o: JSONObject) {
        runCatching { file.writeText(o.toString(), Charsets.UTF_8) }
    }

    private fun parse(o: JSONObject): Item = Item(
            o.optString("id"), o.optString("category"), o.optString("text"),
            o.optJSONArray("files")?.let { a -> (0 until a.length()).map { a.optString(it) } }
                    ?: emptyList(),
            o.optLong("confirmedAt"),
    )
}
