package com.spacelens.app.core.ai

import com.spacelens.app.core.Classifier
import com.spacelens.app.core.NodeStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 相册整理用的一张图：路径、时间、尺寸与 pHash。 */
data class AlbumImage(
        val node: Int,
        val path: String,
        val relativePath: String,
        val name: String,
        val size: Long,
        val mtime: Long,
        val hash: Long = 0L,
        val width: Int = 0,
        val height: Int = 0,
) {
    val dir: String get() = relativePath.substringBeforeLast('/', "")
    val aspect: Float get() = if (height > 0) width.toFloat() / height else 1f
    val dateDay: String get() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(mtime))
    val dateTime: String get() = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(mtime))
    val isScreenshotLike: Boolean
        get() {
            val p = relativePath.lowercase()
            val n = name.lowercase()
            return p.contains("screenshot") || p.contains("截屏") || p.contains("截图") ||
                    n.contains("screenshot") || n.contains("截屏") || n.contains("截图")
        }
}

object AlbumImages {

    private val images = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "gif", "avif")

    fun fromNode(store: NodeStore, rootPath: String, i: Int): AlbumImage? {
        val flags = store.flagsOf(i)
        if (flags and NodeStore.FILE == 0) return null
        val name = store.nameOf(i)
        if (Classifier.categoryOf(name, flags) != Classifier.IMAGE) return null
        return AlbumImage(
                node = i,
                path = store.absolutePathOf(rootPath, i),
                relativePath = store.relativePathOf(i),
                name = name,
                size = store.sizeOf(i),
                mtime = store.mtimeOf(i),
        )
    }

    /** 只读 NodeStore，返回相册候选，不在此阶段算 pHash。 */
    fun list(store: NodeStore, rootPath: String): List<AlbumImage> {
        val out = ArrayList<AlbumImage>()
        store.read {
            for (i in 1 until store.count) {
                fromNode(store, rootPath, i)?.let { out.add(it) }
            }
        }
        return out
    }

    fun listFiles(dir: File): List<AlbumImage> {
        val root = dir.absolutePath.trimEnd('/')
        val out = ArrayList<AlbumImage>()
        if (!dir.isDirectory) return out
        dir.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            if (f.extension.lowercase() !in images) return@forEach
            val rel = f.absolutePath.removePrefix("$root/")
            out.add(AlbumImage(
                    node = 0,
                    path = f.absolutePath,
                    relativePath = rel,
                    name = f.name,
                    size = f.length(),
                    mtime = f.lastModified(),
            ))
        }
        out.sortBy { it.relativePath }
        return out
    }

    /**
     * 并行补 pHash 与原图宽高。每路只持有一张 ≤96px 位图，内存有界。
     * 解码失败的图直接丢弃，不进入候选。
     */
    fun enrich(
            input: List<AlbumImage>,
            onProgress: (Int, Int) -> Unit = { _, _ -> },
            cancelled: () -> Boolean = { false },
    ): List<AlbumImage> {
        if (input.isEmpty()) return emptyList()
        val out = arrayOfNulls<AlbumImage>(input.size)
        val done = AtomicInteger(0)
        val threads = minOf(4, maxOf(1, Runtime.getRuntime().availableProcessors()))
        val pool = Executors.newFixedThreadPool(threads)
        val chunk = (input.size + threads - 1) / threads
        val futures = ArrayList<java.util.concurrent.Future<*>>(threads)
        for (t in 0 until threads) {
            val from = t * chunk
            val to = minOf(input.size, from + chunk)
            if (from >= to) break
            futures.add(pool.submit {
                for (i in from until to) {
                    if (cancelled()) break
                    val img = input[i]
                    val info = Phash.fromFileInfo(img.path)
                    if (info != null) {
                        out[i] = img.copy(hash = info.hash, width = info.width, height = info.height)
                    }
                    val doneNow = done.incrementAndGet()
                    if (doneNow == input.size || doneNow % 16 == 0) {
                        onProgress(doneNow, input.size)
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
        return out.filterNotNull()
    }
}
