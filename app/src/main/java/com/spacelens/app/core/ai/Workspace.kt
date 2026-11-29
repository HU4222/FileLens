package com.spacelens.app.core.ai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 两区工作区：
 * - 私有区 filesDir/ai/：索引、记忆、会话、摘要，永远可写；
 * - 外部区由 SAF 选定，写摘要/报告；不可用时回退私有区，不丢数据。
 */
class Workspace(context: Context) {

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("ai_workspace", Context.MODE_PRIVATE)
    val privateRoot: File = File(app.filesDir, "ai").apply { mkdirs() }
    val indexDir: File = dir("index")
    val memoryDir: File = dir("memory")
    val sessionDir: File = dir("sessions")
    val summaryDir: File = dir("summaries")

    fun dir(name: String): File = File(privateRoot, name).apply { mkdirs() }

    fun listPrivate(): List<String> = privateRoot.listFiles()
            ?.sortedBy { it.name }?.map { it.name } ?: emptyList()

    var externalTree: Uri?
        get() = prefs.getString("tree", null)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        set(value) {
            if (value == null) prefs.edit().remove("tree").apply()
            else prefs.edit().putString("tree", value.toString()).apply()
        }

    fun hasExternal(): Boolean = externalTree != null

    fun listExternal(): List<String> {
        val tree = externalTree ?: return emptyList()
        return try {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(
                    tree, DocumentsContract.getTreeDocumentId(tree))
            val out = ArrayList<String>()
            app.contentResolver.query(children,
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                    ?.use { c -> while (c.moveToNext()) c.getString(0)?.let { out.add(it) } }
            out.sorted()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun summaryFile(path: String): File {
        val safe = path.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(80)
        return File(summaryDir, "$safe.txt")
    }

    fun saveSummary(path: String, text: String): Boolean =
            runCatching { summaryFile(path).writeText(text, Charsets.UTF_8) }.isSuccess

    fun summary(path: String): String? =
            summaryFile(path).takeIf { it.isFile }?.readText(Charsets.UTF_8)

    /** 外部区写一份报告；失败返回 false，由调用方回退私有区。 */
    fun saveExternal(name: String, text: String): Boolean {
        val tree = externalTree ?: return false
        return try {
            val parent = DocumentsContract.buildDocumentUriUsingTree(
                    tree, DocumentsContract.getTreeDocumentId(tree))
            val doc = DocumentsContract.createDocument(
                    app.contentResolver, parent, "text/plain",
                    name + "-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".txt")
                    ?: return false
            app.contentResolver.openOutputStream(doc)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun rememberTree(intent: Intent) {
        val uri = intent.data ?: return
        val flags = intent.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        runCatching { app.contentResolver.takePersistableUriPermission(uri, flags) }
        externalTree = uri
    }
}
