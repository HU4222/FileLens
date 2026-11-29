package com.spacelens.app.core.ai

import android.content.Context
import com.spacelens.app.core.NodeStore
import org.json.JSONObject
import java.io.File

/**
 * 语义建索引与查询的统一入口。
 * 每次只 embed 32 条；每批结束就落盘索引 + checkpoint，中止后从已完成部分继续。
 */
class SemanticService(
        context: Context,
        private val store: NodeStore,
        private val rootPath: String,
        private val tags: TagStore?,
) {
    private val app = context.applicationContext
    private val workspace = Workspace(app)
    private val config = AiSettings.load(app)
    private val key = KeyVault(app).apiKey
    private val index = VectorIndex(app)
    private val checkpoint = File(workspace.indexDir, "embed.checkpoint.json")

    data class BuildState(val done: Int, val total: Int, val message: String)
    data class Result(val ranked: List<HybridRanker.Ranked>, val indexCount: Int)

    fun available(): Boolean =
            config.enabled && !config.localOnly && config.embedModel.isNotBlank() &&
                    !key.isNullOrBlank()

    fun indexCount(): Int {
        if (index.isEmpty()) index.load()
        return index.size()
    }

    fun estimate(): Pair<Int, Float> {
        val docs = docs()
        val tokens = docs.sumOf { CostLedger.estimateTokens(it.text) }
        return tokens to CostLedger.estimateCost(app, tokens, 0)
    }

    fun docs(): List<Doc> = DocText.build(store, rootPath, tags)

    fun build(
            onProgress: (BuildState) -> Unit,
            cancelled: () -> Boolean,
    ): VectorIndex {
        if (!available()) throw IllegalStateException("语义通道未配置")
        val all = docs()
        index.load()
        val existing = index.snapshot().associateBy { it.path }
        val pending = all.filter { it.path !in existing }
        val records = ArrayList<VectorIndex.Entry>(existing.values)
        var done = 0
        onProgress(BuildState(0, all.size, "待处理 ${pending.size} 条"))
        val embedder = Embedder(config, key)
        while (done < pending.size) {
            if (cancelled()) break
            val end = minOf(pending.size, done + Embedder.BATCH)
            val batch = pending.subList(done, end)
            val vectors = embedder.embed(batch.map { it.text })
            for (j in batch.indices) {
                val v = vectors.getOrNull(j) ?: continue
                records.add(VectorIndex.Entry(batch[j].node, batch[j].path, v))
            }
            index.replace(records)
            index.save()
            done = end
            writeCheckpoint(done, all.size)
            CostLedger.record(app, batch.sumOf { CostLedger.estimateTokens(it.text) }, 0)
            onProgress(BuildState(all.size - pending.size + done, all.size,
                    "已完成 ${all.size - pending.size + done}/${all.size}"))
        }
        return index
    }

    fun search(query: String, k: Int = 50): Result {
        if (!available()) return Result(emptyList(), indexCount())
        index.load()
        if (index.isEmpty()) return Result(emptyList(), 0)
        val qv = Embedder(config, key).embedOne(query) ?: return Result(emptyList(), index.size())
        val docs = docs()
        val ranked = HybridRanker(docs).rank(query, qv, index, System.currentTimeMillis())
        return Result(ranked.take(k), index.size())
    }

    fun checkpointText(): String {
        if (!checkpoint.isFile) return ""
        return runCatching {
            val o = JSONObject(checkpoint.readText(Charsets.UTF_8))
            "已完成 ${o.optInt("done")}/${o.optInt("total")}"
        }.getOrDefault("")
    }

    private fun writeCheckpoint(done: Int, total: Int) {
        runCatching {
            checkpoint.writeText(JSONObject().put("done", done).put("total", total)
                    .put("model", config.embedModel).toString(), Charsets.UTF_8)
        }
    }
}
