package com.spacelens.app.core.ai

import android.util.Log
import com.spacelens.app.core.Classifier
import com.spacelens.app.core.NodeStore
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 相似图片分组：对扫描索引里的图片逐张算 pHash，汉明距离 ≤[MAX_DISTANCE] 视为同组。
 *
 * 分桶不是性能优化的小把戏，是为了避免 2000 张图两两比较（约 200 万次）。
 * 64 bit 拆成 11 段（10 段 6 bit + 1 段 4 bit）：距离 ≤10 时最多只能占满 10 段，
 * 按抽屉原理至少有一段完全相同，所以只比较「至少一段相同」的候选不会漏组。
 *
 * 纯本地，不联网；可取消，取消后已算完的图片仍会参与分组。
 */
class SimilarImages {

    companion object {
        private const val TAG = "FileLensPhash"
        const val MAX_DISTANCE = 10
        private const val CHUNK_BITS = 6
        private const val CHUNK_MASK = 0x3F
    }

    data class Item(
            val node: Int,
            val path: String,
            val relativePath: String,
            val name: String,
            val size: Long,
            val hash: Long = 0L,
    )

    data class Group(val files: List<Item>) {
        /** 保留最大的一张，其余可释放。 */
        val reclaim: Long
            get() {
                if (files.size < 2) return 0L
                return files.sumOf { it.size } - files.maxOf { it.size }
            }
    }

    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
    }

    fun isCancelled(): Boolean = cancelled

    /**
     * @param onProgress (已处理, 总数)，在后台线程回调，调用方自己切主线程。
     */
    fun find(
            store: NodeStore,
            rootPath: String,
            onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): List<Group> {
        if (store.count <= 1) return emptyList()

        val candidates = ArrayList<Item>()
        store.read {
            for (i in 1 until store.count) {
                val flags = store.flagsOf(i)
                if (flags and NodeStore.FILE == 0) continue
                val name = store.nameOf(i)
                if (Classifier.categoryOf(name, flags) != Classifier.IMAGE) continue
                candidates.add(Item(
                        node = i,
                        path = store.absolutePathOf(rootPath, i),
                        relativePath = store.relativePathOf(i),
                        name = name,
                        size = store.sizeOf(i),
                ))
            }
        }
        val total = candidates.size
        if (total < 2) return emptyList()
        onProgress(0, total)

        val began = System.currentTimeMillis()
        val hashed = Collections.synchronizedList(ArrayList<Item>(total))
        val done = AtomicInteger(0)
        // 2000 张图串行读文件时，瓶颈常常是每次 open/close 的存储延迟，不是 DCT。
        // 4 路并行把存储延迟叠起来；每路只持有一张 ≤96px 的位图，内存仍是有界的。
        val threads = ComputePool.threadCount()
        val pool = ComputePool.newPool("FL-Similar")
        val queue = java.util.concurrent.ConcurrentLinkedQueue(
                candidates.indices.sortedByDescending { candidates[it].size })
        val futures = ArrayList<java.util.concurrent.Future<*>>(threads)
        for (t in 0 until threads) {
            if (queue.isEmpty()) break
            futures.add(pool.submit {
                while (!cancelled) {
                    val i = queue.poll() ?: break
                    val item = candidates[i]
                    val hash = Phash.fromFile(item.path)
                    if (hash != null) hashed.add(item.copy(hash = hash))
                    val doneNow = done.incrementAndGet()
                    if (doneNow == total || doneNow % 16 == 0) {
                        onProgress(doneNow, total)
                    }
                }
            })
        }
        for (f in futures) {
            try {
                f.get()
            } catch (_: Throwable) {
            }
        }
        pool.shutdown()
        pool.awaitTermination(2, TimeUnit.SECONDS)
        val groups = if (hashed.size >= 2) group(hashed.toList()) else emptyList()
        Log.i(TAG, "similar images=${hashed.size}/$total groups=${groups.size} " +
                "ms=${System.currentTimeMillis() - began} cancelled=$cancelled")
        return groups
    }

    /** 纯分组；拆出来便于测试与不依赖 NodeStore 的样本验证。 */
    fun group(items: List<Item>): List<Group> {
        val n = items.size
        if (n < 2) return emptyList()
        val parent = IntArray(n) { it }

        fun root(x0: Int): Int {
            var x = x0
            while (parent[x] != x) {
                parent[x] = parent[parent[x]]
                x = parent[x]
            }
            return x
        }

        fun union(a: Int, b: Int) {
            val ra = root(a)
            val rb = root(b)
            if (ra != rb) parent[rb] = ra
        }

        val buckets = HashMap<Long, MutableList<Int>>()
        for (i in 0 until n) {
            val hash = items[i].hash
            var shift = 0
            while (shift < 64) {
                val bits = if (shift == 60) 4 else CHUNK_BITS
                val mask = if (bits == 4) 0xF else CHUNK_MASK
                val key = (shift.toLong() shl 8) or ((hash ushr shift) and mask.toLong())
                val bucket = buckets.getOrPut(key) { ArrayList() }
                for (j in bucket) {
                    if (Phash.distance(hash, items[j].hash) <= MAX_DISTANCE) union(i, j)
                }
                bucket.add(i)
                shift += CHUNK_BITS
            }
        }

        val byRoot = LinkedHashMap<Int, MutableList<Item>>()
        for (i in 0 until n) {
            byRoot.getOrPut(root(i)) { ArrayList() }.add(items[i])
        }
        val out = ArrayList<Group>()
        for (files in byRoot.values) {
            if (files.size >= 2) out.add(Group(files))
        }
        out.sortByDescending { it.reclaim }
        return out
    }
}
