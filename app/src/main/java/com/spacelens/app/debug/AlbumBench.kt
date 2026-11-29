package com.spacelens.app.debug

import android.util.Log
import com.spacelens.app.core.ai.AlbumImages
import com.spacelens.app.core.ai.AlbumSession
import com.spacelens.app.core.ai.CandidateGrouper
import com.spacelens.app.core.ai.PreferenceScorer
import java.io.File

/**
 * 仅 Debug 的相册打分基准。
 * 目录约定：root/pos 10 张、root/neg 10 张、root/cand/{keep,junk,sensitive}。
 * 只读文件，不删除、不上传。
 */
object AlbumBench {

    private const val TAG = "FileLensAlbumBench"

    fun buildSession(rootPath: String): AlbumSession? {
        return try {
            val root = File(rootPath)
            val pos = AlbumImages.enrich(AlbumImages.listFiles(File(root, "pos")))
            val neg = AlbumImages.enrich(AlbumImages.listFiles(File(root, "neg")))
            val cand = AlbumImages.enrich(AlbumImages.listFiles(File(root, "cand")))
            val scorer = PreferenceScorer(pos, neg, "")
            val scored = scorer.scoreAll(cand)
            val groups = CandidateGrouper().group(
                    scored.map { CandidateGrouper.Entry(it.first, it.second) })
            if (groups.isEmpty()) null else AlbumSession(groups, scorer)
        } catch (t: Throwable) {
            Log.w(TAG, "buildSession failed: ${t.javaClass.simpleName}")
            null
        }
    }

    fun run(rootPath: String) {
        Thread({
            try {
                val root = File(rootPath)
                val pos = AlbumImages.enrich(AlbumImages.listFiles(File(root, "pos")))
                val neg = AlbumImages.enrich(AlbumImages.listFiles(File(root, "neg")))
                val cand = AlbumImages.enrich(AlbumImages.listFiles(File(root, "cand")))
                val scorer = PreferenceScorer(pos, neg, "")
                val scored = scorer.scoreAll(cand)
                var pending = 0
                var sensitive = 0
                for ((img, s) in scored) {
                    val p = !s.sensitive && s.score >= CandidateGrouper.DEFAULT_MIN_SCORE
                    if (p) pending++
                    if (s.sensitive) sensitive++
                    Log.i(TAG, "ALBUM\t${img.relativePath}\t%.3f\t%s\t%s\t%s".format(
                            s.score, s.sensitive, p, s.reason.replace('\t', ' ')))
                }
                val groups = CandidateGrouper().group(
                        scored.map { CandidateGrouper.Entry(it.first, it.second) })
                for (g in groups) {
                    Log.i(TAG, "ALBUM_GROUP\t${g.date}\t${g.size}\t${g.reclaim}\t" +
                            g.entries.joinToString(",") { it.image.relativePath })
                }
                Log.i(TAG, "ALBUM_BENCH\ttotal=${cand.size}\tpending=$pending\t" +
                        "sensitive=$sensitive\tgroups=${groups.size}")
            } catch (t: Throwable) {
                Log.w(TAG, "ALBUM_BENCH failed: ${t.javaClass.simpleName}")
            }
        }, "FileLens-AlbumBench").start()
    }
}
