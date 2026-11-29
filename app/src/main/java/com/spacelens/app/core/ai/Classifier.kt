package com.spacelens.app.core.ai

/**
 * 规则分类器：只按路径、文件名、后缀、大小、修改时间给建议，不发网络请求。
 *
 * 与 core/Classifier.kt 的区别：那个只回答「这是图片/视频/文档」，
 * 这个回答「它像什么场景」——相机、截图、微信文件、安装包……
 */
object AiClassifier {

    data class Suggestion(
            val tag: String,
            val confidence: Float,
            val reason: String,
    )

    private val docs = hashSetOf(
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md",
            "csv", "epub", "rtf", "odt", "ods", "odp",
    )
    private val images = hashSetOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "gif", "avif")
    private val videos = hashSetOf("mp4", "mkv", "mov", "avi", "wmv", "flv", "webm", "3gp", "m4v", "ts", "mts")
    private val audios = hashSetOf("mp3", "flac", "wav", "aac", "ogg", "m4a", "wma", "opus", "amr")
    private val apks = hashSetOf("apk", "aab", "xapk", "apks")
    private val archives = hashSetOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso", "tgz")

    /**
     * @param relativePath 相对扫描根目录的路径，例如 `DCIM/Camera/IMG_001.jpg`
     */
    fun classify(
            relativePath: String,
            name: String,
            size: Long,
            mtime: Long,
    ): List<Suggestion> {
        val path = relativePath.replace('\\', '/').lowercase()
        val file = name.lowercase()
        val ext = file.substringAfterLast('.', "")
        val out = LinkedHashMap<String, Suggestion>()

        fun add(tag: String, confidence: Float, reason: String) {
            val old = out[tag]
            if (old == null || confidence > old.confidence) {
                out[tag] = Suggestion(tag, confidence, reason)
            }
        }

        if (path.contains("screenshot") || path.contains("screenshots") ||
                file.contains("screenshot") || name.contains("截屏") || name.contains("截图")) {
            add("截图", 0.97f, "路径或文件名含截图标识")
        }

        if (path.contains("dcim/camera") || path.contains("dcim\\camera")) {
            add("相机", 0.95f, "位于 DCIM/Camera")
        } else if (ext in images && (file.startsWith("img_") || file.startsWith("dsc_"))) {
            add("相机", 0.72f, "文件名符合相机命名")
        }

        if (path.contains("weixin") || path.contains("micromsg") || path.contains("tencent")) {
            add("微信文件", 0.92f, "路径属于微信/Tencent 目录")
        }

        if (path.contains("download") && ext in apks) {
            add("安装包", 0.95f, "Download 目录下的安装包")
        }

        if (ext in docs) {
            add("文档", 0.90f, "文档后缀 .$ext")
        }

        if (ext in apks) {
            add("安装包", 0.86f, "安装包后缀 .$ext")
        }

        if (ext in archives) {
            add("压缩包", 0.86f, "压缩包后缀 .$ext")
        }

        if (ext in images) {
            add("图片", 0.66f, "图片后缀 .$ext")
        }
        if (ext in videos) {
            add("视频", 0.66f, "视频后缀 .$ext")
        }
        if (ext in audios) {
            add("音乐", 0.66f, "音频后缀 .$ext")
        }

        if (path.contains("movies") && ext in videos) {
            add("视频", 0.76f, "位于 Movies 目录")
        }
        if (path.contains("music") && ext in audios) {
            add("音乐", 0.76f, "位于 Music 目录")
        }
        if (path.contains("documents") && ext in docs) {
            add("文档", 0.80f, "位于 Documents 目录")
        }
        if ((path.contains("pictures") || path.contains("photos")) && ext in images) {
            add("图片", 0.70f, "位于 Pictures/Photos 目录")
        }

        // size / mtime 目前只作为输入保留：规则分类不靠体积和时间下结论，
        // 但接口先固定，后续加「空文件 / 长期未动」规则时不用改调用方。
        if (size <= 0L) {
            add("空文件", 0.60f, "大小为 0")
        }

        return out.values.sortedByDescending { it.confidence }.take(3)
    }
}
