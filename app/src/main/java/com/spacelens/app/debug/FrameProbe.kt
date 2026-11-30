package com.spacelens.app.debug

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.PixelCopy
import android.view.Window

/**
 * P0#1 复测：按帧采样**真实窗口**（PixelCopy），不是自绘到空 Bitmap。
 *
 * 背景：TabBar 胶囊是 0.92 透明，真实屏幕上透出的是下面的页面内容；
 * 自绘到空 Bitmap 时那 8% 是透明的，探针看不到"背景在动"造成的闪。
 *
 * 用法：--ez fp true 开启；隔离实验用 fpOpaque / fpNoShadow / fpNoIndicator / fpNoPress。
 */
object FrameProbe {

    var enabled = false
    var opaqueCapsule = false
    var noShadow = false
    var noIndicator = false
    var noPress = false

    private val handler = Handler(Looper.getMainLooper())
    private var running = false

    fun start(window: Window, rect: Rect, info: () -> String) {
        if (!enabled || running || rect.width() <= 0 || rect.height() <= 0) return
        running = true
        val w = rect.width()
        val h = rect.height()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        var prev: IntArray? = null
        var frame = 0
        val start = SystemClock.uptimeMillis()
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (SystemClock.uptimeMillis() - start > 1600L) {
                    running = false
                    // 不 recycle：PixelCopy 回调可能还在路上，回收后再 getPixels 会崩。
                    return
                }
                val f = frame++
                PixelCopy.request(window, rect, bmp, { result ->
                    if (result == PixelCopy.SUCCESS && !bmp.isRecycled) {
                        val px = IntArray(w * h)
                        bmp.getPixels(px, 0, w, 0, 0, w, h)
                        var diff = 0
                        val p0 = prev
                        if (p0 != null) {
                            var k = 0
                            while (k < px.size) {
                                if (px[k] != p0[k]) diff++
                                k += 4
                            }
                        }
                        prev = px
                        android.util.Log.d("FL-FP", "f=$f diff=$diff ${info()}")
                    } else {
                        android.util.Log.d("FL-FP", "f=$f copy=$result ${info()}")
                    }
                }, handler)
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
        Choreographer.getInstance().postFrameCallback(cb)
    }
}
