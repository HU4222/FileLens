package com.spacelens.app.core.ai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.sqrt

/**
 * 8bit 量化向量索引。
 * vectors.bin 定长记录：node + min + max + dim 个 byte；vectors.idx 是偏移表。
 * 版本不匹配直接返回空，由建索引流程全量重建。
 */
class VectorIndex(context: Context) {

    data class Entry(val node: Int, val path: String, val vector: FloatArray)

    private val bin = File(Workspace(context).indexDir, "vectors.bin")
    private val idx = File(Workspace(context).indexDir, "vectors.idx")
    private var entries: List<Entry> = emptyList()
    private var dim = 0

    fun size(): Int = entries.size
    fun isEmpty(): Boolean = entries.isEmpty()

    fun paths(): Set<String> = entries.map { it.path }.toHashSet()

    fun snapshot(): List<Entry> = entries

    fun load(): Boolean {
        entries = emptyList()
        dim = 0
        if (!bin.isFile || !idx.isFile) return false
        return try {
            val meta = JSONObject(idx.readText(Charsets.UTF_8))
            if (meta.optInt("version") != VERSION) return false
            val d = meta.optInt("dim")
            if (d <= 0 || d > 4096) return false
            val list = meta.optJSONArray("entries") ?: return false
            val loaded = ArrayList<Entry>(list.length())
            DataInputStream(bin.inputStream().buffered()).use { input ->
                input.readInt()
                input.readInt()
                input.readInt()
                var pos = 12L
                for (i in 0 until list.length()) {
                    val o = list.optJSONObject(i) ?: continue
                    val off = o.optLong("offset")
                    val skip = (off - pos).coerceAtLeast(0L).toInt()
                    if (skip > 0) input.skipBytes(skip)
                    val node = input.readInt()
                    val min = input.readFloat()
                    val max = input.readFloat()
                    val q = ByteArray(d)
                    input.readFully(q)
                    pos = off + 12 + d
                    val v = FloatArray(d)
                    val span = max - min
                    for (j in 0 until d) {
                        v[j] = min + (q[j].toInt() and 0xFF) / 255f * span
                    }
                    loaded.add(Entry(node, o.optString("path"), v))
                }
            }
            entries = loaded
            dim = d
            entries.isNotEmpty()
        } catch (_: Throwable) {
            entries = emptyList()
            false
        }
    }

    fun replace(next: List<Entry>) {
        entries = next
        dim = next.firstOrNull()?.vector?.size ?: 0
    }

    fun save() {
        if (entries.isEmpty() || dim <= 0) return
        bin.parentFile?.mkdirs()
        val tmpBin = File(bin.parentFile, "vectors.bin.tmp")
        val tmpIdx = File(bin.parentFile, "vectors.idx.tmp")
        val meta = JSONObject().put("version", VERSION).put("dim", dim)
        val arr = JSONArray()
        var offset = 12L
        DataOutputStream(tmpBin.outputStream().buffered()).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(VERSION)
            out.writeInt(dim)
            for (e in entries) {
                if (e.vector.size != dim) continue
                var min = Float.MAX_VALUE
                var max = -Float.MAX_VALUE
                for (v in e.vector) {
                    if (v < min) min = v
                    if (v > max) max = v
                }
                if (max - min < 1e-9f) max = min + 1e-9f
                out.writeInt(e.node)
                out.writeFloat(min)
                out.writeFloat(max)
                val span = max - min
                for (v in e.vector) {
                    val q = Math.round((v - min) / span * 255f).coerceIn(0, 255)
                    out.writeByte(q)
                }
                arr.put(JSONObject().put("node", e.node).put("path", e.path).put("offset", offset))
                offset += 4 + 4 + 4 + dim
            }
        }
        meta.put("count", arr.length()).put("entries", arr)
        tmpIdx.writeText(meta.toString(), Charsets.UTF_8)
        move(tmpBin, bin)
        move(tmpIdx, idx)
    }

    fun search(query: FloatArray, k: Int): List<Pair<Entry, Float>> {
        if (entries.isEmpty() || query.size != dim) return emptyList()
        val qn = norm(query)
        if (qn <= 1e-9f) return emptyList()
        val top = ArrayList<Pair<Entry, Float>>(k)
        for (e in entries) {
            var dot = 0f
            for (i in 0 until dim) dot += query[i] * e.vector[i]
            val s = dot / (qn * norm(e.vector) + 1e-9f)
            if (top.size < k) {
                top.add(e to s)
                top.sortByDescending { it.second }
            } else if (s > top.last().second) {
                top[top.size - 1] = e to s
                top.sortByDescending { it.second }
            }
        }
        return top
    }

    private fun norm(v: FloatArray): Float {
        var s = 0f
        for (x in v) s += x * x
        return sqrt(s)
    }

    private fun move(from: File, to: File) {
        runCatching {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.onFailure {
            from.copyTo(to, overwrite = true)
            from.delete()
        }
    }

    companion object {
        private const val MAGIC = 0x464C5631
        const val VERSION = 1
        const val DIM = 256
    }
}
