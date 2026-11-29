package com.spacelens.app.core.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * 感知哈希（pHash）。
 *
 * 口径：ARGB 位图 → 32×32 灰度（面积平均）→ 32×32 二维 DCT → 取左上 8×8
 * （跳过 [0][0] 直流分量）→ 与其余 63 个系数的均值比较 → 64 bit Long。
 *
 * 约束：
 * - 只用 android.graphics 的 Bitmap / BitmapFactory，不引第三方库；
 * - 解码时先读 bounds，用 inSampleSize 把长边压到 ≤256，绝不整张原图进内存；
 * - DCT 自己写，余弦表静态预计算；不做归一化（只比较相对大小）。
 */
object Phash {

    /** DCT 边长。取 32 是为了保留足够低频细节，再截 8×8。 */
    private const val N = 32

    /** 解码后长边上限。相册里的 4000×3000 原图不能整张进内存。 */
    private const val MAX_EDGE = 96

    private val COS = FloatArray(N * N) { i ->
        val u = i / N
        val x = i % N
        cos(((2.0 * x + 1.0) * u * Math.PI) / (2.0 * N)).toFloat()
    }

    data class Info(val hash: Long, val width: Int, val height: Int)

    /** 单张文件；解码失败返回 null（HEIC 在部分机型/模拟器上没有解码器）。 */
    fun fromFile(path: String): Long? = fromFileInfo(path)?.hash

    /** 一次解码同时拿 pHash 与原图宽高，供相册打分复用。 */
    fun fromFileInfo(path: String): Info? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeFile(path, bounds)
        } catch (_: Throwable) {
            return null
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_EDGE) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = try {
            BitmapFactory.decodeFile(path, opts)
        } catch (_: Throwable) {
            null
        } ?: return null
        return try {
            Info(fromBitmap(bitmap), bounds.outWidth, bounds.outHeight)
        } catch (_: Throwable) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    fun fromBitmap(bitmap: Bitmap): Long {
        val gray = gray32(bitmap)
        val dct = dct2d(gray)
        return bitsOf(dct)
    }

    /** 汉明距离：不同的 bit 数。 */
    fun distance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    /** 32×32 灰度，每个目标像素取源图对应矩形的面积平均，而不是最近邻。 */
    private fun gray32(bitmap: Bitmap): FloatArray {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return FloatArray(N * N)
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        val out = FloatArray(N * N)
        for (ty in 0 until N) {
            val y0 = min(h - 1, ty * h / N)
            val y1 = max(y0 + 1, min(h, (ty + 1) * h / N))
            for (tx in 0 until N) {
                val x0 = min(w - 1, tx * w / N)
                val x1 = max(x0 + 1, min(w, (tx + 1) * w / N))
                var sum = 0L
                var count = 0
                for (y in y0 until y1) {
                    val row = y * w
                    for (x in x0 until x1) {
                        val c = px[row + x]
                        val r = (c ushr 16) and 0xFF
                        val g = (c ushr 8) and 0xFF
                        val b = c and 0xFF
                        // ITU-R BT.601 整数灰度
                        sum += (r * 299 + g * 587 + b * 114) / 1000
                        count++
                    }
                }
                out[ty * N + tx] = if (count > 0) sum.toFloat() / count else 0f
            }
        }
        return out
    }

    /** 可分离二维 DCT-II，不做归一化。 */
    private fun dct2d(gray: FloatArray): FloatArray {
        val tmp = FloatArray(N * N)
        for (y in 0 until N) {
            val row = y * N
            for (u in 0 until N) {
                val base = u * N
                var s = 0f
                for (x in 0 until N) {
                    s += gray[row + x] * COS[base + x]
                }
                tmp[base + y] = s
            }
        }
        val out = FloatArray(N * N)
        for (u in 0 until N) {
            val col = u * N
            for (v in 0 until N) {
                val base = v * N
                var s = 0f
                for (y in 0 until N) {
                    s += tmp[col + y] * COS[base + y]
                }
                out[base + u] = s
            }
        }
        return out
    }

    private fun bitsOf(dct: FloatArray): Long {
        var sum = 0.0
        for (v in 0 until 8) {
            for (u in 0 until 8) {
                if (v == 0 && u == 0) continue
                sum += dct[v * N + u]
            }
        }
        val mean = (sum / 63.0).toFloat()
        var hash = 0L
        var bit = 0
        for (v in 0 until 8) {
            for (u in 0 until 8) {
                if (v == 0 && u == 0) {
                    // 直流分量只反映整体亮度，不参与比较；bit 0 固定为 0
                    bit++
                    continue
                }
                if (dct[v * N + u] > mean) {
                    hash = hash or (1L shl bit)
                }
                bit++
            }
        }
        return hash
    }
}
