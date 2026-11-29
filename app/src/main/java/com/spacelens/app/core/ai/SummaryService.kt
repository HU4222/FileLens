package com.spacelens.app.core.ai

import android.content.Context
import java.io.File

/** 单文档摘要：只发文本文件前 512 字；结果存 Workspace 并回灌向量索引。 */
class SummaryService(private val context: Context) {

    fun generate(path: String, onDelta: (String) -> Unit, onDone: (String) -> Unit,
                 onError: (String) -> Unit): ApiClient.Cancelable {
        val config = AiSettings.load(context)
        val key = KeyVault(context).apiKey
        if (!config.enabled || config.localOnly || key.isNullOrBlank()) {
            onError("AI 未配置或已开启仅本地模式")
            return object : ApiClient.Cancelable { override fun cancel() {} }
        }
        if (CostLedger.overBudget(context, config)) {
            onError("本月 AI 预算已用完")
            return object : ApiClient.Cancelable { override fun cancel() {} }
        }
        val f = File(path)
        val raw = if (f.isFile && f.length() <= 512 * 1024) {
            runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("")
        } else ""
        val text = (f.name + "\n" + raw.take(512)).trim()
        val prompt = "请用中文概括这个文件，三句话以内，不要编造：\n$text"
        val client = ApiClient()
        return client.streamChat(
                config = config,
                apiKey = key,
                messages = listOf(ApiClient.ChatMessage("system", "你是文件摘要助手，只输出摘要正文。"),
                        ApiClient.ChatMessage("user", prompt)),
                onDelta = onDelta,
                onDone = { result ->
                    val summary = result.text.trim()
                    if (summary.isEmpty()) onError("摘要为空")
                    else {
                        Workspace(context).saveSummary(path, summary)
                        backfill(path, summary)
                        onDone(summary)
                    }
                },
                onError = { onError(it.userMessage) },
        )
    }

    fun saveEdited(path: String, text: String) {
        Workspace(context).saveSummary(path, text)
        backfill(path, text)
    }

    /** 回灌向量索引；没有 embedding 配置时只存摘要，不阻塞保存。 */
    private fun backfill(path: String, summary: String) {
        val config = AiSettings.load(context)
        val key = KeyVault(context).apiKey
        if (!config.enabled || config.localOnly || config.embedModel.isBlank() || key.isNullOrBlank()) return
        Thread({
            runCatching {
                val doc = DocText.one(path, mapOf(path to summary))
                val v = Embedder(config, key).embedOne(doc.text) ?: return@runCatching
                val index = VectorIndex(context)
                index.load()
                val next = index.snapshot().filter { it.path != path }.toMutableList()
                next.add(VectorIndex.Entry(0, path, v))
                index.replace(next)
                index.save()
            }
        }, "FileLens-SummaryIndex").start()
    }
}
