package com.spacelens.app.core

import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import java.io.File

/**
 * Android 11+ 系统回收站优先路径。
 * 只处理 MediaStore 能定位到的媒体/文件；定位失败或系统拒绝时返回 false，
 * 调用方回退到自建 Trash。系统回收站由系统管 30 天，还原走 MediaStore 的 IS_TRASHED。
 */
object SystemTrash {

    data class Entry(val uri: Uri, val name: String, val size: Long)

    const val REQUEST = 4411
    private const val TAG = "SpaceLens"

    fun request(activity: Activity, files: List<File>): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        if (files.isEmpty()) return false
        val uris = ArrayList<Uri>(files.size)
        for (f in files) {
            val uri = findUriCompat(activity, f) ?: return false
            uris.add(uri)
        }
        return try {
            val pi = MediaStore.createTrashRequest(activity.contentResolver, uris, true)
            activity.startIntentSenderForResult(pi.intentSender, REQUEST, null, 0, 0, 0)
            Log.i(TAG, "trash path=system count=${uris.size}")
            true
        } catch (e: UnsupportedOperationException) {
            Log.w(TAG, "trash path=app fallback: createTrashRequest unsupported")
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "trash path=app fallback: createTrashRequest denied")
            false
        } catch (e: Throwable) {
            Log.w(TAG, "trash path=app fallback: " + e.javaClass.simpleName)
            false
        }
    }

    fun entries(context: Context): List<Entry> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        val out = ArrayList<Entry>()
        try {
            val collection = MediaStore.Files.getContentUri("external")
            context.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                            MediaStore.MediaColumns.SIZE),
                    MediaStore.MediaColumns.IS_TRASHED + "=?",
                    arrayOf("1"),
                    MediaStore.MediaColumns.DATE_MODIFIED + " DESC"
            )?.use { c ->
                while (c.moveToNext() && out.size < 100) {
                    out.add(Entry(
                            ContentUris.withAppendedId(collection, c.getLong(0)),
                            c.getString(1) ?: "未命名",
                            c.getLong(2),
                    ))
                }
            }
        } catch (_: Throwable) {
            Log.w(TAG, "trash list path=system unavailable")
        }
        return out
    }

    /** 系统回收站条目还原：把 IS_TRASHED 置回 0。需要 MediaStore 可写权限。 */
    fun restore(activity: Activity, uri: Uri): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_TRASHED, 0)
            }
            val n = activity.contentResolver.update(uri, values, null, null)
            Log.i(TAG, "trash restore path=system updated=$n")
            n > 0
        } catch (_: Throwable) {
            Log.w(TAG, "trash restore path=system failed")
            false
        }
    }

    fun findUri(activity: Activity, file: File): Uri? {
        val path = storageAbsolute(file)
        val collections = arrayOf(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Files.getContentUri("external"),
        )
        for (collection in collections) {
            try {
                activity.contentResolver.query(
                        collection,
                        arrayOf(MediaStore.MediaColumns._ID),
                        MediaStore.MediaColumns.DATA + "=?",
                        arrayOf(path),
                        null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val uri = ContentUris.withAppendedId(collection, c.getLong(0))
                        Log.i(TAG, "uri data ok name=${file.name} collection=$collection")
                        return uri
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "uri data failed collection=$collection ${t.javaClass.simpleName}")
            }
        }
        return null
    }

    /** /sdcard 在应用进程里可能拿到的是符号链接路径，MediaStore 的 DATA 是 /storage/emulated/0。 */
    private fun storageAbsolute(file: File): String {
        val p = file.absolutePath.replace('\\', '/')
        return if (p.startsWith("/sdcard/")) "/storage/emulated/0/" + p.removePrefix("/sdcard/") else p
    }

    private fun storageRelative(file: File): String {
        val p = storageAbsolute(file)
        return p.removePrefix("/storage/emulated/0/").trimStart('/')
    }

    /**
     * Android 10+ 的 DATA 列在部分 ROM / 分区上不可用于查询，改用 DISPLAY_NAME + RELATIVE_PATH。
     * 只读查询，不删除；找不到仍返回 null，由调用方跳过计数。
     */
    fun findUriCompat(activity: Activity, file: File): Uri? {
        findUri(activity, file)?.let { return it }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        try {
            val uri = MediaStore.getMediaUri(activity, Uri.fromFile(file))
            if (uri != null) {
                Log.i(TAG, "uri from-file ok name=${file.name} uri=$uri")
                return uri
            }
        } catch (_: Throwable) {
            Log.w(TAG, "uri from-file failed name=${file.name}")
        }
        val rel = storageRelative(file)
        val dir = if (rel.contains('/')) rel.substringBeforeLast('/') + "/" else ""
        val collections = arrayOf(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Files.getContentUri("external"),
        )
        for (collection in collections) {
            try {
                activity.contentResolver.query(
                        collection,
                        arrayOf(MediaStore.MediaColumns._ID),
                        MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                        arrayOf(file.name),
                        null
                )?.use { c ->
                    val n = c.count
                    Log.i(TAG, "uri name count=$n name=${file.name} collection=$collection")
                    if (c.moveToFirst()) {
                        val uri = ContentUris.withAppendedId(collection, c.getLong(0))
                        Log.i(TAG, "uri name ok name=${file.name} collection=$collection")
                        return uri
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "uri name failed collection=$collection ${t.javaClass.simpleName}")
            }
        }
        Log.w(TAG, "uri compat miss name=${file.name} dir=$dir")
        return null
    }
}
