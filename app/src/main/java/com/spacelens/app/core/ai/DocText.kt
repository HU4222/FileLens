package com.spacelens.app.core.ai

import com.spacelens.app.core.NodeStore
import java.io.File

/** 一条用于语义索引的文本记录：文件名 + 路径分段 + 标签 + 摘要。 */
data class Doc(
        val node: Int,
        val name: String,
        val path: String,
        val relativePath: String,
        val mtime: Long,
        val text: String,
        val truncated: Boolean,
)

/**
 * 混合语义搜索的文本源。
 * 不做 OCR，不做正文抽取；文本只来自四类：文件名、路径、标签、已有摘要。
 */
object DocText {

    const val MAX_CHARS = 512

    private val sensitive = arrayOf(
            "身份证", "证件", "护照", "支付", "付款", "账单", "发票", "验证码",
            "工作", "合同", "简历", "银行卡", "密码", "私密", "医疗", "病历",
            "idcard", "payment", "otp", "passport", "invoice",
    )

    fun isSensitive(name: String, relativePath: String): Boolean {
        val s = (name + " " + relativePath).lowercase()
        return sensitive.any { s.contains(it) }
    }

    fun build(
            store: NodeStore,
            rootPath: String,
            tags: TagStore?,
            summaries: Map<String, String> = emptyMap(),
    ): List<Doc> {
        val out = ArrayList<Doc>()
        store.read {
            for (i in 1 until store.count) {
                if (store.flagsOf(i) and NodeStore.FILE == 0) continue
                val name = store.nameOf(i)
                val rel = store.relativePathOf(i)
                if (isSensitive(name, rel)) continue
                val abs = store.absolutePathOf(rootPath, i)
                val parts = ArrayList<String>(6)
                parts.add(name)
                rel.split('/').filter { it.isNotBlank() }.forEach { parts.add(it) }
                tags?.tagOf(rel, store.sizeOf(i))?.forEach { parts.add(it.name) }
                summaries[abs]?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
                out.add(make(i, name, abs, rel, store.mtimeOf(i), parts.joinToString(" ")))
            }
        }
        return out
    }

    fun one(path: String, summaries: Map<String, String> = emptyMap()): Doc {
        val f = File(path)
        val rel = f.absolutePath
        val parts = ArrayList<String>(5)
        parts.add(f.name)
        f.parentFile?.name?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        summaries[path]?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        return make(0, f.name, path, rel, f.lastModified(), parts.joinToString(" "))
    }

    private fun make(node: Int, name: String, path: String, rel: String, mtime: Long, raw: String): Doc {
        val cleaned = raw.replace(Regex("\\s+"), " ").trim()
        val cut = cleaned.length > MAX_CHARS
        return Doc(node, name, path, rel, mtime,
                if (cut) cleaned.take(MAX_CHARS) else cleaned, cut)
    }
}
