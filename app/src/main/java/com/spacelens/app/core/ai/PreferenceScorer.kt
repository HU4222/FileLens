package com.spacelens.app.core.ai

import kotlin.math.abs

/**
 * 本地偏好打分：只根据用户给的样本、图片元数据和文字规则打分，不调任何 API。
 *
 * 四项信号：
 * 1) pHash 到正/反样本的最近距离；
 * 2) 宽高比是否接近正样本（截图通常是竖屏长图）；
 * 3) 目录与修改时间是否和正样本连续；
 * 4) 文字规则命中。
 *
 * 敏感类别优先于一切：命中即 0 分并标记 sensitive，调用方不得放进候选。
 */
class PreferenceScorer(
        positives: List<AlbumImage>,
        negatives: List<AlbumImage>,
        private val rules: String,
) {

    data class Score(
            val score: Float,
            val reason: String,
            val sensitive: Boolean = false,
            val sensitiveWord: String? = null,
    )

    private val positives = ArrayList<AlbumImage>(positives)
    private val negatives = ArrayList<AlbumImage>(negatives)
    private val ruleText = rules.lowercase()

    @Synchronized
    fun addNegative(image: AlbumImage) {
        if (negatives.none { it.node == image.node && it.path == image.path }) {
            negatives.add(image)
        }
    }

    @Synchronized
    fun positiveCount(): Int = positives.size

    @Synchronized
    fun negativeCount(): Int = negatives.size

    @Synchronized
    fun score(image: AlbumImage): Score {
        val sensitive = sensitiveWord(image)
        if (sensitive != null) {
            return Score(0f, "敏感类别：命中「$sensitive」，不进入候选", true, sensitive)
        }

        val posBest = nearest(image, positives)
        val negBest = nearest(image, negatives)
        val posD = posBest?.second ?: 64
        val negD = negBest?.second ?: 64

        var s = 0.5f + (negD - posD) / 48f
        if (posD <= 8) s += 0.15f
        if (negD <= 8) s -= 0.25f

        val reasons = ArrayList<String>(4)
        if (posBest != null) {
            reasons.add("与正样本 #${posBest.first + 1} 距离 $posD")
        } else {
            reasons.add("没有正样本可比")
        }
        if (negBest != null && negD <= 16) {
            reasons.add("离反样本 #${negBest.first + 1} 距离 $negD")
        }

        val avgAspect = if (positives.isEmpty()) 1f
        else positives.sumOf { it.aspect.toDouble() }.toFloat() / positives.size
        val aspectDiff = abs(image.aspect - avgAspect)
        if (aspectDiff < 0.20f) {
            s += 0.05f
            reasons.add("宽高比接近正样本")
        } else if (aspectDiff > 0.65f) {
            s -= 0.03f
        }
        if (avgAspect > 1.4f && image.aspect > 1.4f) s += 0.04f

        val samePosDir = positives.firstOrNull { it.dir == image.dir }
        val sameNegDir = negatives.firstOrNull { it.dir == image.dir }
        if (samePosDir != null) {
            s += 0.03f
            reasons.add("同属 ${if (image.dir.isEmpty()) "根目录" else image.dir}")
            if (abs(image.mtime - samePosDir.mtime) <= 3 * 3600_000L) {
                s += 0.05f
                reasons.add("与正样本时间接近")
            }
        }
        if (sameNegDir != null) {
            s -= 0.05f
            if (abs(image.mtime - sameNegDir.mtime) <= 3 * 3600_000L) s -= 0.06f
            reasons.add("与反样本同目录")
        }

        if (ruleText.contains("截图") && image.isScreenshotLike) {
            s += 0.08f
            reasons.add("规则命中：截图")
        }
        if (ruleText.contains("聊天") && isChat(image)) {
            s += 0.08f
            reasons.add("规则命中：聊天")
        }
        if (ruleText.contains("下载") && image.dir.contains("download", ignoreCase = true)) {
            s += 0.04f
            reasons.add("规则命中：下载目录")
        }

        val finalScore = s.coerceIn(0f, 1f)
        val reason = if (reasons.isEmpty()) {
            "与正样本最近距离 $posD，未命中其他信号"
        } else {
            reasons.joinToString("，")
        }
        return Score(finalScore, reason)
    }

    @Synchronized
    fun scoreAll(
            images: List<AlbumImage>,
            onProgress: (Int, Int) -> Unit = { _, _ -> },
            cancelled: () -> Boolean = { false },
    ): List<Pair<AlbumImage, Score>> {
        val out = ArrayList<Pair<AlbumImage, Score>>(images.size)
        for ((i, img) in images.withIndex()) {
            if (cancelled()) break
            out.add(img to score(img))
            val done = i + 1
            if (done == images.size || done % 16 == 0) onProgress(done, images.size)
        }
        return out
    }

    private fun nearest(image: AlbumImage, samples: List<AlbumImage>): Pair<Int, Int>? {
        var best: Pair<Int, Int>? = null
        for ((i, s) in samples.withIndex()) {
            val d = Phash.distance(image.hash, s.hash)
            val b = best
            if (b == null || d < b.second) best = i to d
        }
        return best
    }

    private fun isChat(image: AlbumImage): Boolean {
        val p = image.relativePath.lowercase()
        return p.contains("weixin") || p.contains("micromsg") || p.contains("tencent") ||
                p.contains("qq") || p.contains("chat") || p.contains("聊天")
    }

    private fun sensitiveWord(image: AlbumImage): String? {
        val hay = (image.relativePath + "/" + image.name).lowercase()
        for (w in WORDS) {
            if (hay.contains(w)) return w
        }
        return null
    }

    companion object {
        private val WORDS = arrayOf(
                "身份证", "证件", "护照", "户口", "支付", "付款", "账单", "发票", "收据",
                "验证码", "工作", "合同", "简历", "银行卡", "密码", "私密", "医疗", "病历",
                "工资", "社保", "公积金", "idcard", "passport", "payment", "invoice", "otp",
                "verification", "contract", "resume", "bankcard", "password",
        )
    }
}
