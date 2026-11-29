package com.spacelens.app.core.ai

import android.content.Context
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * 本地标签库。
 *
 * 独立文件 `files/ai/tags.bin`，不碰 NodeStore、不碰扫描快照。
 * 文件指纹 = SHA-256(相对路径 + 大小)，不用 node 索引（重扫后索引会变）。
 *
 * 磁盘结构：
 *   magic + version + nextTagId
 *   + 标签表（id / 名称 / 颜色）
 *   + 映射表（指纹 / 相对路径 / 大小 / 标签 id 列表）
 *
 * 映射表额外存了相对路径与大小：指纹是单向哈希，只存指纹就无法列出文件、
 * 也无法判断文件是否被移动或删除。这是对任务书「指纹 → 标签 id」的补充，不放宽任何约束。
 *
 * 写入先写 tags.bin.tmp，再用 ATOMIC_MOVE 替换，避免半截文件。
 */
class TagStore(context: Context) {

    companion object {
        private const val TAG = "FileLensTags"
        private const val MAGIC = 0x464C5441 // FLTA
        private const val VERSION = 1
        private const val FILE_NAME = "tags.bin"
    }

    data class Tag(val id: Int, val name: String, val color: Int)

    data class FileRef(
            val fingerprint: String,
            val relativePath: String,
            val size: Long,
            val tagIds: Set<Int>,
    )

    private data class Record(
            val fingerprint: String,
            val relativePath: String,
            val size: Long,
            val tagIds: LinkedHashSet<Int> = LinkedHashSet(),
    )

    private val app = context.applicationContext
    private val file = File(File(app.filesDir, "ai"), FILE_NAME)
    private val tags = LinkedHashMap<Int, Tag>()
    private val records = HashMap<String, Record>()
    private var nextId = 1
    private var loaded = false

    @Synchronized
    fun tags(): List<Tag> {
        ensure()
        return tags.values.toList()
    }

    @Synchronized
    fun tagCount(): Int {
        ensure()
        return tags.size
    }

    @Synchronized
    fun createTag(name: String, color: Int): Tag? {
        ensure()
        val n = name.trim()
        if (n.isEmpty()) return null
        if (tags.values.any { it.name.equals(n, ignoreCase = true) }) return null
        val tag = Tag(nextId++, n, color)
        tags[tag.id] = tag
        save()
        return tag
    }

    @Synchronized
    fun renameTag(id: Int, name: String): Boolean {
        ensure()
        val old = tags[id] ?: return false
        val n = name.trim()
        if (n.isEmpty()) return false
        if (tags.values.any { it.id != id && it.name.equals(n, ignoreCase = true) }) return false
        tags[id] = old.copy(name = n)
        save()
        return true
    }

    @Synchronized
    fun deleteTag(id: Int): Boolean {
        ensure()
        if (tags.remove(id) == null) return false
        val it = records.values.iterator()
        while (it.hasNext()) {
            val r = it.next()
            r.tagIds.remove(id)
            if (r.tagIds.isEmpty()) it.remove()
        }
        save()
        return true
    }

    @Synchronized
    fun tagOf(relativePath: String, size: Long): List<Tag> =
            tagsOf(fingerprint(relativePath, size))

    @Synchronized
    fun tagsOf(fingerprint: String): List<Tag> {
        ensure()
        val r = records[fingerprint] ?: return emptyList()
        return r.tagIds.mapNotNull { tags[it] }
    }

    @Synchronized
    fun tag(relativePath: String, size: Long, tagId: Int): Boolean {
        ensure()
        if (tagId !in tags) return false
        val fp = fingerprint(relativePath, size)
        val r = records.getOrPut(fp) {
            Record(fp, normalize(relativePath), size)
        }
        r.tagIds.add(tagId)
        save()
        return true
    }

    @Synchronized
    fun untag(relativePath: String, size: Long, tagId: Int): Boolean {
        ensure()
        val fp = fingerprint(relativePath, size)
        val r = records[fp] ?: return false
        if (!r.tagIds.remove(tagId)) return false
        if (r.tagIds.isEmpty()) records.remove(fp)
        save()
        return true
    }

    @Synchronized
    fun filesOf(tagId: Int): List<FileRef> {
        ensure()
        return records.values
                .filter { tagId in it.tagIds }
                .map { FileRef(it.fingerprint, it.relativePath, it.size, it.tagIds.toSet()) }
    }

    /**
     * 失效检测：文件不存在或大小变了（被移动、删除、替换）就丢掉记录。
     * @return 清掉的条数
     */
    @Synchronized
    fun pruneMissing(rootPath: String): Int {
        ensure()
        var removed = 0
        val root = File(rootPath)
        val it = records.values.iterator()
        while (it.hasNext()) {
            val r = it.next()
            val f = File(root, r.relativePath)
            if (!f.isFile || f.length() != r.size) {
                it.remove()
                removed++
            }
        }
        if (removed > 0) {
            save()
            Log.i(TAG, "pruneMissing removed=$removed")
        }
        return removed
    }

    @Synchronized
    fun reset() {
        tags.clear()
        records.clear()
        nextId = 1
        loaded = true
        save()
    }

    // ------------------------------------------------------------ 持久化

    private fun ensure() {
        if (loaded) return
        loaded = true
        if (!file.isFile) return
        try {
            DataInputStream(BufferedInputStream(FileInputStream(file), 1 shl 14)).use { inp ->
                if (inp.readInt() != MAGIC) return
                if (inp.readInt() != VERSION) return
                nextId = inp.readInt().coerceAtLeast(1)
                val tagCount = inp.readInt().coerceIn(0, 10_000)
                repeat(tagCount) {
                    val id = inp.readInt()
                    val name = inp.readUTF()
                    val color = inp.readInt()
                    if (id > 0 && name.isNotEmpty()) tags[id] = Tag(id, name, color)
                }
                val mapCount = inp.readInt().coerceIn(0, 1_000_000)
                repeat(mapCount) {
                    val fp = inp.readUTF()
                    val rel = inp.readUTF()
                    val size = inp.readLong()
                    val n = inp.readInt().coerceIn(0, 10_000)
                    val set = LinkedHashSet<Int>(n)
                    repeat(n) {
                        val id = inp.readInt()
                        if (id in tags) set.add(id)
                    }
                    if (fp.isNotEmpty() && rel.isNotEmpty() && set.isNotEmpty()) {
                        records[fp] = Record(fp, rel, size, set)
                    }
                }
            }
            nextId = maxOf(nextId, (tags.keys.maxOrNull() ?: 0) + 1)
        } catch (t: Throwable) {
            // 损坏的标签库按空库处理；不删用户文件
            Log.w(TAG, "load failed: ${t.javaClass.simpleName}")
            tags.clear()
            records.clear()
            nextId = 1
        }
    }

    private fun save() {
        try {
            val dir = file.parentFile ?: return
            if (!dir.exists() && !dir.mkdirs()) return
            val tmp = File(dir, "$FILE_NAME.tmp")
            FileOutputStream(tmp).use { fos ->
                val out = DataOutputStream(BufferedOutputStream(fos, 1 shl 14))
                out.writeInt(MAGIC)
                out.writeInt(VERSION)
                out.writeInt(nextId)
                out.writeInt(tags.size)
                for (tag in tags.values) {
                    out.writeInt(tag.id)
                    out.writeUTF(tag.name)
                    out.writeInt(tag.color)
                }
                out.writeInt(records.size)
                for (r in records.values) {
                    out.writeUTF(r.fingerprint)
                    out.writeUTF(r.relativePath)
                    out.writeLong(r.size)
                    out.writeInt(r.tagIds.size)
                    for (id in r.tagIds) out.writeInt(id)
                }
                out.flush()
                fos.fd.sync()
            }
            moveAtomic(tmp, file)
        } catch (t: Throwable) {
            Log.w(TAG, "save failed: ${t.javaClass.simpleName}")
        }
    }

    private fun moveAtomic(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Throwable) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun normalize(path: String): String {
        var p = path.replace('\\', '/').trim().trimStart('/')
        // 调用方可能把 /sdcard 或 /storage/emulated/0 也带进来；统一成相对路径
        if (p.startsWith("sdcard/")) p = p.removePrefix("sdcard/")
        if (p.startsWith("storage/emulated/0/")) p = p.removePrefix("storage/emulated/0/")
        return p
    }

    private fun fingerprint(relativePath: String, size: Long): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(normalize(relativePath).toByteArray(Charsets.UTF_8))
        md.update(0.toByte())
        md.update(size.toString().toByteArray(Charsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
