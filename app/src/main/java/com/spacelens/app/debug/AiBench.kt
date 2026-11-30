package com.spacelens.app.debug

import android.os.Debug
import android.os.Environment
import android.util.Log
import com.spacelens.app.core.ai.AiClassifier
import com.spacelens.app.core.ai.Phash
import com.spacelens.app.core.ai.SimilarImages
import com.spacelens.app.core.ai.TagStore
import com.spacelens.app.core.ai.ComputePool
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 仅 Debug 的验证脚手架：跑 pHash 基准、规则分类抽查、标签批量种子数据。
 * 入口在 MainActivity.applyDebugIntent() 里，用 adb am start --es 触发。
 */
object AiBench {

    private const val TAG = "FileLensAiBench"
    private val images = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "gif", "avif")

    fun runPhash(dirPath: String, logHashes: Boolean = true) {
        Thread({
            val dir = File(dirPath)
            val files = ArrayList<File>()
            if (dir.isDirectory) {
                dir.walkTopDown()
                        .filter { it.isFile && it.extension.lowercase() in images }
                        .forEach { files.add(it) }
            }
            files.sortBy { it.absolutePath }
            val began = System.currentTimeMillis()
            val ok = AtomicInteger(0)
            val failed = AtomicInteger(0)
            val javaPeak = AtomicLong(0)
            val nativePeak = AtomicLong(0)
            val base = dir.absolutePath.trimEnd('/')
            val threads = ComputePool.threadCount()
            val pool = ComputePool.newPool("FL-Bench")
            val chunk = (files.size + threads - 1) / threads
            val futures = ArrayList<java.util.concurrent.Future<*>>(threads)
            for (t in 0 until threads) {
                val from = t * chunk
                val to = minOf(files.size, from + chunk)
                if (from >= to) break
                futures.add(pool.submit {
                    for (i in from until to) {
                        val f = files[i]
                        val hash = Phash.fromFile(f.absolutePath)
                        val rel = f.absolutePath.removePrefix("$base/")
                        if (hash == null) {
                            failed.incrementAndGet()
                            if (logHashes) Log.i(TAG, "PHASH_FAIL\t$rel")
                        } else {
                            ok.incrementAndGet()
                            if (logHashes) {
                                Log.i(TAG, "PHASH\t$rel\t${java.lang.Long.toHexString(hash)}")
                            }
                        }
                        if (i % 20 == 0 || i == files.size - 1) {
                            val rt = Runtime.getRuntime()
                            val used = rt.totalMemory() - rt.freeMemory()
                            javaPeak.accumulateAndGet(used) { a, b -> maxOf(a, b) }
                            val native = try {
                                Debug.getNativeHeapAllocatedSize()
                            } catch (_: Throwable) {
                                0L
                            }
                            nativePeak.accumulateAndGet(native) { a, b -> maxOf(a, b) }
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
            val ms = System.currentTimeMillis() - began
            val done = ok.get()
            val avg = if (done > 0) ms.toDouble() / done else 0.0
            Log.i(TAG, "PHASH_BENCH\tcount=${files.size}\tok=$done\tfailed=${failed.get()}\t" +
                    "totalMs=$ms\tavgMs=%.2f\tjavaPeakMb=%.1f\tnativePeakMb=%.1f"
                    .format(avg, javaPeak.get() / 1048576.0, nativePeak.get() / 1048576.0))
        }, "FileLens-AiPhashBench").start()
    }

    /** 用生产代码的 SimilarImages.group() 跑一遍样本，验证分桶没有漏组。 */
    fun runSimilar(dirPath: String) {
        Thread({
            val dir = File(dirPath)
            val files = ArrayList<File>()
            if (dir.isDirectory) {
                dir.walkTopDown()
                        .filter { it.isFile && it.extension.lowercase() in images }
                        .forEach { files.add(it) }
            }
            files.sortBy { it.absolutePath }
            val base = dir.absolutePath.trimEnd('/')
            val items = ArrayList<SimilarImages.Item>()
            for (f in files) {
                val hash = Phash.fromFile(f.absolutePath) ?: continue
                items.add(SimilarImages.Item(
                        node = 0,
                        path = f.absolutePath,
                        relativePath = f.absolutePath.removePrefix("$base/"),
                        name = f.name,
                        size = f.length(),
                        hash = hash,
                ))
            }
            val groups = SimilarImages().group(items)
            for (g in groups) {
                Log.i(TAG, "SIM_GROUP\t${g.files.size}\t${g.reclaim}\t" +
                        g.files.joinToString(",") { it.relativePath })
            }
            Log.i(TAG, "SIM_BENCH\timages=${items.size}\tgroups=${groups.size}")
        }, "FileLens-AiSimilarBench").start()
    }

    fun runClassify(dirPath: String) {        Thread({
            val dir = File(dirPath)
            val files = ArrayList<File>()
            if (dir.isDirectory) {
                dir.walkTopDown().filter { it.isFile }.forEach { files.add(it) }
            }
            files.sortBy { it.absolutePath }
            val base = dir.absolutePath.trimEnd('/')
            for (f in files) {
                val rel = f.absolutePath.removePrefix("$base/")
                val suggestions = AiClassifier.classify(rel, f.name, f.length(), f.lastModified())
                val text = if (suggestions.isEmpty()) "none"
                else suggestions.joinToString("|") { "${it.tag}:${"%.2f".format(it.confidence)}" }
                Log.i(TAG, "CLS\t$rel\t$text")
            }
            Log.i(TAG, "CLS_BENCH\tcount=${files.size}")
        }, "FileLens-AiClassify").start()
    }

    /** 建 5 个标签、给 20 个文件打标，用来验证跨进程持久化。 */
    fun seedTags(tagStore: TagStore, dirPath: String) {
        try {
            val dir = File(dirPath)
            val files = ArrayList<File>()
            if (dir.isDirectory) {
                dir.walkTopDown().filter { it.isFile }.forEach { files.add(it) }
            }
            files.sortBy { it.absolutePath }
            val existing = tagStore.tags().toMutableList()
            val colors = intArrayOf(0xFFF59E0B.toInt(), 0xFF3B82F6.toInt(),
                    0xFF10B981.toInt(), 0xFF8B5CF6.toInt(), 0xFFE11D48.toInt())
            while (existing.size < 5) {
                val n = existing.size + 1
                val tag = tagStore.createTag("测试标签$n", colors[existing.size % colors.size])
                if (tag == null) break
                existing.add(tag)
            }
            val root = Environment.getExternalStorageDirectory().canonicalFile
            if (existing.isEmpty()) {
                Log.w(TAG, "TAG_SEED no tag available")
                return
            }
            var tagged = 0
            for ((i, f) in files.take(20).withIndex()) {
                val tag = existing[i % existing.size]
                val rel = try {
                    f.canonicalFile.relativeTo(root).path
                } catch (_: Throwable) {
                    f.absolutePath
                }
                if (tagStore.tag(rel, f.length(), tag.id)) tagged++
            }
            Log.i(TAG, "TAG_SEED\ttags=${existing.size}\tfiles=$tagged\ttotal=${files.size}")
        } catch (t: Throwable) {
            Log.w(TAG, "TAG_SEED failed: ${t.javaClass.simpleName}")
        }
    }

    fun dumpTags(tagStore: TagStore) {
        val tags = tagStore.tags()
        Log.i(TAG, "TAG_DUMP\tcount=${tags.size}")
        for (tag in tags) {
            Log.i(TAG, "TAG_DUMP\t${tag.id}\t${tag.name}\tfiles=${tagStore.filesOf(tag.id).size}")
        }
    }
}
