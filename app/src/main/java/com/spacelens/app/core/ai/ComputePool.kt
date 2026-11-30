package com.spacelens.app.core.ai

import android.os.Process
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 计算线程池统一入口：只降优先级，不做亲和性。
 *
 * TODO(affinity): 绑核需 JNI 调 sched_setaffinity；API 34 无公开方法，
 * 反射被 hidden-api 拦。等编排层配好 CMake 再上，勿用反射。
 */
object ComputePool {

    /** 一键回退：false 时恢复为不设优先级的普通线程池。 */
    const val USE_BACKGROUND_PRIORITY = true

    private const val PIN_COMPUTE_TO_LITTLE = false

    fun threadCount(): Int =
            minOf(6, maxOf(1, Runtime.getRuntime().availableProcessors() - 2))

    fun newPool(name: String = "FL-Compute"): ExecutorService {
        val seq = AtomicInteger(0)
        return Executors.newFixedThreadPool(threadCount()) { r ->
            Thread(r, "$name-${seq.incrementAndGet()}").apply {
                if (USE_BACKGROUND_PRIORITY) {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                }
                isDaemon = true
            }
        }
    }
}
