package com.spacelens.app.core.ai

import kotlin.math.ln

/**
 * 三路混合排序：名称精确、BM25、向量。
 * 每路先取前 50，各自 min-max 归一化后按 0.35/0.35/0.30 加权，再乘时间衰减。
 * 中文 BM25 用 bigram，不引分词库。
 */
class HybridRanker(private val docs: List<Doc>) {

    data class Ranked(
            val doc: Doc,
            val score: Float,
            val nameScore: Float,
            val bm25Score: Float,
            val vectorScore: Float,
            val decay: Float,
    )

    private val tokenized: List<List<String>> = docs.map { tokens(it.text) }
    private val df = HashMap<String, Int>()
    private val avgLen: Float

    init {
        var total = 0
        for (ts in tokenized) {
            total += ts.size
            for (t in ts.toHashSet()) df[t] = (df[t] ?: 0) + 1
        }
        avgLen = if (tokenized.isEmpty()) 1f else total.toFloat() / tokenized.size
    }

    fun rank(query: String, queryVector: FloatArray?, index: VectorIndex, now: Long): List<Ranked> {
        if (docs.isEmpty()) return emptyList()
        val qTokens = tokens(query)
        val nameScores = FloatArray(docs.size)
        val bm25 = FloatArray(docs.size)
        val vec = FloatArray(docs.size)
        val nameTop = topIndices(50) { i -> nameScore(query, docs[i].name).also { nameScores[i] = it } }
        val bmTop = topIndices(50) { i ->
            bm25(i, qTokens).also { bm25[i] = it }
        }
        if (queryVector != null && !index.isEmpty()) {
            val byPath = docs.withIndex().associate { it.value.path to it.index }
            for ((entry, s) in index.search(queryVector, 50)) {
                val i = byPath[entry.path] ?: continue
                vec[i] = s
            }
        }
        val nameNorm = normalize(nameScores, nameTop)
        val bmNorm = normalize(bm25, bmTop)
        val vecNorm = normalize(vec, vec.indices.filter { vec[it] > 0f }.take(50))
        val out = ArrayList<Ranked>()
        for (i in docs.indices) {
            val base = 0.35f * nameNorm[i] + 0.35f * bmNorm[i] + 0.30f * vecNorm[i]
            if (base <= 0f) continue
            val days = ((now - docs[i].mtime) / (24L * 3600 * 1000)).coerceAtLeast(0)
            val decay = when {
                days <= 30 -> 1f
                days >= 180 -> 0.8f
                else -> 1f - (days - 30f) / 150f * 0.2f
            }
            out.add(Ranked(docs[i], base * decay, nameNorm[i], bmNorm[i], vecNorm[i], decay))
        }
        out.sortByDescending { it.score }
        return out
    }

    private fun topIndices(k: Int, score: (Int) -> Float): List<Int> =
            docs.indices.sortedByDescending(score).take(k).filter { score(it) > 0f }

    private fun normalize(values: FloatArray, top: List<Int>): FloatArray {
        val out = FloatArray(values.size)
        if (top.isEmpty()) return out
        var min = Float.MAX_VALUE
        var max = -Float.MAX_VALUE
        for (i in top) {
            if (values[i] < min) min = values[i]
            if (values[i] > max) max = values[i]
        }
        val span = max - min
        if (span <= 1e-9f) {
            for (i in top) out[i] = 1f
        } else {
            for (i in top) out[i] = (values[i] - min) / span
        }
        return out
    }

    private fun nameScore(query: String, name: String): Float {
        if (query.isBlank()) return 0f
        val q = query.lowercase()
        val n = name.lowercase()
        return when {
            n == q -> 1f
            n.startsWith(q) -> 0.8f
            n.contains(q) -> 0.55f
            else -> 0f
        }
    }

    private fun bm25(i: Int, q: List<String>): Float {
        if (q.isEmpty()) return 0f
        val ts = tokenized[i]
        if (ts.isEmpty()) return 0f
        val tf = HashMap<String, Int>()
        for (t in ts) tf[t] = (tf[t] ?: 0) + 1
        val n = docs.size.toFloat()
        var s = 0f
        for (t in q.toHashSet()) {
            val f = tf[t] ?: continue
            val d = df[t] ?: 1
            val idf = ln(1.0 + (n - d + 0.5) / (d + 0.5)).toFloat()
            s += idf * (f * 2.2f) / (f + 1.2f * (0.25f + 0.75f * ts.size / avgLen))
        }
        return s
    }

    private fun tokens(s: String): List<String> {
        val out = ArrayList<String>()
        val word = StringBuilder()
        val cjk = StringBuilder()
        fun flushWord() {
            if (word.isNotEmpty()) { out.add(word.toString().lowercase()); word.setLength(0) }
        }
        fun flushCjk() {
            if (cjk.length == 1) out.add(cjk.toString())
            else for (i in 0 until cjk.length - 1) out.add(cjk.substring(i, i + 2))
            cjk.setLength(0)
        }
        for (ch in s) {
            when {
                ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF -> {
                    flushWord(); cjk.append(ch)
                }
                ch.isLetterOrDigit() -> {
                    flushCjk(); word.append(ch)
                }
                else -> { flushWord(); flushCjk() }
            }
        }
        flushWord(); flushCjk()
        return out
    }

    companion object {
        const val W_NAME = 0.35f
        const val W_BM25 = 0.35f
        const val W_VECTOR = 0.30f
    }
}
