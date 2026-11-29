package com.spacelens.app.core.ai

/**
 * 候选分组：分数过滤 → 同一天内按 pHash 聚类 → 按时间排序 → 超长切分。
 * 分组只决定「审核顺序」，不代表删除；删除必须由用户逐张标记。
 */
class CandidateGrouper {

    data class Entry(val image: AlbumImage, val score: PreferenceScorer.Score)

    data class Group(
            val date: String,
            val entries: List<Entry>,
    ) {
        val reclaim: Long get() = entries.sumOf { it.image.size }
        val size: Int get() = entries.size
    }

    companion object {
        const val DEFAULT_MIN_SCORE = 0.60f
        const val CHUNK = 100
        const val HARD_MAX = 120
    }

    fun group(all: List<Entry>, minScore: Float = DEFAULT_MIN_SCORE): List<Group> {
        val passed = all.filter { !it.score.sensitive && it.score.score >= minScore }
        if (passed.isEmpty()) return emptyList()

        val byDay = LinkedHashMap<String, MutableList<Entry>>()
        for (e in passed) byDay.getOrPut(e.image.dateDay) { ArrayList() }.add(e)

        val out = ArrayList<Group>()
        for ((day, entries) in byDay) {
            val items = entries.map {
                SimilarImages.Item(
                        node = it.image.node,
                        path = it.image.path,
                        relativePath = it.image.relativePath,
                        name = it.image.name,
                        size = it.image.size,
                        hash = it.image.hash,
                )
            }
            val clusters = SimilarImages().group(items)
            val covered = HashSet<String>()
            for (cluster in clusters) {
                val picked = ArrayList<Entry>(cluster.files.size)
                for (f in cluster.files) {
                    val e = entries.firstOrNull { it.image.path == f.path }
                    if (e != null) {
                        picked.add(e)
                        covered.add(e.image.path)
                    }
                }
                addChunks(out, day, picked)
            }
            for (e in entries) {
                if (e.image.path !in covered) addChunks(out, day, listOf(e))
            }
        }
        out.sortByDescending { it.reclaim }
        return out
    }

    private fun addChunks(out: MutableList<Group>, day: String, picked: List<Entry>) {
        if (picked.isEmpty()) return
        val sorted = picked.sortedBy { it.image.mtime }
        var start = 0
        while (start < sorted.size) {
            val end = minOf(sorted.size, start + CHUNK)
            // 硬上限 120：CHUNK=100 时天然满足，保留断言式截断
            val safeEnd = minOf(end, start + HARD_MAX)
            out.add(Group(day, sorted.subList(start, safeEnd).toList()))
            start = safeEnd
        }
    }
}
