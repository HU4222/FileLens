package com.spacelens.app.core.ai

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/**
 * OpenAI 兼容 /embeddings 客户端。批量 32 条，批间可中止。
 * 401/404 立即失败；429/5xx 单批重试 2 次。Key 只进 Authorization 头。
 */
class Embedder(private val config: AiConfig, private val apiKey: String?) {

    class Failure(val msg: String, val retryable: Boolean) : Exception(msg)

    fun available(): Boolean =
            config.enabled && !config.localOnly && config.embedModel.isNotBlank() &&
                    !apiKey.isNullOrBlank()

    fun embed(
            texts: List<String>,
            onProgress: (Int, Int) -> Unit = { _, _ -> },
            cancelled: () -> Boolean = { false },
    ): List<FloatArray> {
        if (!available()) throw Failure("语义通道未配置 embedding 模型或 API Key", false)
        val out = ArrayList<FloatArray>(texts.size)
        var start = 0
        while (start < texts.size) {
            if (cancelled()) break
            val end = minOf(texts.size, start + BATCH)
            val batch = texts.subList(start, end)
            out.addAll(withRetry(batch))
            start = end
            onProgress(start, texts.size)
        }
        return out
    }

    fun embedOne(text: String): FloatArray? = try {
        embed(listOf(text)).firstOrNull()
    } catch (_: Throwable) {
        null
    }

    private fun withRetry(batch: List<String>): List<FloatArray> {
        var last: Failure? = null
        for (attempt in 0..RETRIES) {
            if (attempt > 0) Thread.sleep(300L * attempt)
            try {
                return post(batch)
            } catch (f: Failure) {
                last = f
                if (!f.retryable) throw f
            }
        }
        throw last ?: Failure("embedding 请求失败", false)
    }

    private fun post(batch: List<String>): List<FloatArray> {
        val body = JSONObject()
                .put("model", config.embedModel)
                .put("input", JSONArray(batch))
                .toString()
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(AiSettings.embedEndpoint(config.baseUrl)).openConnection()
                    as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 90_000
                doOutput = true
                setFixedLengthStreamingMode(bodyBytes.size)
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Authorization", "Bearer ${apiKey.orEmpty()}")
            }
            conn.outputStream.use { it.write(bodyBytes) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val detail = runCatching {
                    (conn.errorStream ?: conn.inputStream).bufferedReader().readText().take(400)
                }.getOrDefault("")
                Log.w(TAG, "embed HTTP $code ${AiErrors.snippet(detail)}")
                throw when (code) {
                    401, 403, 404 -> Failure("embedding 配置无效（HTTP $code）", false)
                    429 -> Failure("embedding 请求过于频繁", true)
                    in 500..599 -> Failure("embedding 服务端异常（$code）", true)
                    else -> Failure("embedding 请求失败（HTTP $code）", false)
                }
            }
            val text = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
                    .use { it.readText() }
            val data = JSONObject(text).optJSONArray("data")
                    ?: throw Failure("embedding 响应缺少 data", false)
            Log.i(TAG, "resp len=${text.length} data=${data.length()}")
            val out = ArrayList<FloatArray>(batch.size)
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i)
                val arr = item?.optJSONArray("embedding")
                if (arr == null) {
                    Log.w(TAG, "missing vector i=$i item=$item")
                    throw Failure("embedding 响应缺少向量", false)
                }
                val v = FloatArray(arr.length())
                for (j in 0 until arr.length()) v[j] = arr.optDouble(j, 0.0).toFloat()
                out.add(v)
            }
            if (out.size != batch.size) throw Failure("embedding 返回条数不匹配", false)
            return out
        } catch (e: SocketTimeoutException) {
            throw Failure("embedding 请求超时", true)
        } catch (e: Failure) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "embed failed: ${e.javaClass.simpleName} ${e.message}")
            throw Failure("embedding 网络失败", true)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    companion object {
        private const val TAG = "Embedder"
        const val BATCH = 32
        private const val RETRIES = 2
    }
}
