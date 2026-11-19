package com.spacelens.app.core.ai

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * OpenAI 兼容协议的对话客户端。
 *
 * 只依赖 JDK 的 HttpURLConnection —— 项目约定不引第三方 HTTP 库。
 * 只做一件事：把 messages 发出去，把 SSE 增量按顺序回调回来。
 * 工具调用循环、成本记账、隐私确认都不在这里（分别在 AgentLoop / CostLedger / 调用方）。
 */
class ApiClient {

    companion object {
        private const val TAG = "ApiClient"

        // 三个超时各不相同：连接失败要快速失败，流式读取不能设短
        private const val CONNECT_TIMEOUT = 20_000
        private const val READ_TIMEOUT = 180_000
    }

    data class ChatMessage(val role: String, val content: String)

    data class StreamResult(val text: String, val reasoning: String, val finishReason: String?)

    interface Cancelable {
        fun cancel()
    }

    /** 错误分类：决定是否重试、给用户看什么话 */
    sealed class AiError(val userMessage: String, val retryable: Boolean) {
        class NotConfigured : AiError("尚未配置 API Key", false)
        class Auth : AiError("Key 无效或已过期，请到服务商控制台确认", false)
        class NotFound : AiError("模型名不存在，请检查模型名称是否正确", false)
        class BadRequest(val detail: String) : AiError("请求格式有误：$detail", false)
        class RateLimited : AiError("请求过于频繁或额度不足，请稍后再试", true)
        class Server(val code: Int) : AiError("服务端异常（$code），请稍后再试", true)
        class Network : AiError("网络不可用，AI 功能暂不可用（其余功能不受影响）", true)
        class Timeout : AiError("请求超时，请检查网络后重试", true)
        class Parse : AiError("响应解析失败，可能是服务端返回了非预期格式", false)
        class Canceled : AiError("已取消", false)
    }

    /**
     * 发起一次流式对话。
     *
     * 回调都在后台线程，调用方需自行切主线程。
     * 返回 [Cancelable]，用户离开页面时调 cancel()。
     */
    fun streamChat(
            config: AiConfig,
            apiKey: String?,
            messages: List<ChatMessage>,
            onDelta: (String) -> Unit,
            onReason: (String) -> Unit = {},
            onDone: (StreamResult) -> Unit,
            onError: (AiError) -> Unit,
    ): Cancelable {
        val key = apiKey
        if (key.isNullOrBlank()) {
            onError(AiError.NotConfigured())
            return object : Cancelable { override fun cancel() {} }
        }

        val body = buildBody(config.chatModel, messages)
        var conn: HttpURLConnection? = null
        var canceled = false

        val t = Thread({
            try {
                conn = open(AiSettings.chatEndpoint(config.baseUrl), key).apply {
                    doOutput = true
                    setRequestProperty("Accept", "text/event-stream")
                }
                val c = conn!!
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

                val code = c.responseCode
                if (code !in 200..299) {
                    val detail = readError(c)
                    Log.w(TAG, "HTTP $code ${AiErrors.snippet(detail)}")
                    onError(AiErrors.classify(code, detail))
                    return@Thread
                }

                val text = StringBuilder()
                val reasoning = StringBuilder()
                var finish: String? = null

                BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { r ->
                    while (true) {
                        if (canceled) { onError(AiError.Canceled()); return@Thread }
                        val line = r.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val payload = line.removePrefix("data:").trim()
                        if (payload.isEmpty()) continue
                        if (payload == "[DONE]") break

                        val chunk = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                        chunk.optJSONObject("error")?.let {
                            val msg = safeString(it, "message")
                            Log.w(TAG, "stream error chunk: ${AiErrors.snippet(msg)}")
                            onError(AiError.BadRequest(AiErrors.snippet(msg)))
                            return@Thread
                        }
                        val choices = chunk.optJSONArray("choices") ?: continue
                        if (choices.length() == 0) continue
                        val choice = choices.optJSONObject(0) ?: continue
                        safeString(choice, "finish_reason").takeIf { it.isNotEmpty() }
                                ?.let { finish = it }
                        val delta = choice.optJSONObject("delta") ?: continue

                        // 必须用 safeString：纯 tool_calls 的 chunk 里 content 是 JSON null，
                        // optString 会返回字面量 "null"，回答前面会糊一串 null
                        val rd = safeString(delta, "reasoning_content")
                        if (rd.isNotEmpty()) { reasoning.append(rd); onReason(rd) }
                        val td = safeString(delta, "content")
                        if (td.isNotEmpty()) { text.append(td); onDelta(td) }
                    }
                }

                if (!canceled) onDone(StreamResult(text.toString(), reasoning.toString(), finish))
            } catch (e: SocketTimeoutException) {
                if (!canceled) onError(AiError.Timeout())
            } catch (e: UnknownHostException) {
                if (!canceled) onError(AiError.Network())
            } catch (e: Exception) {
                Log.w(TAG, "stream failed: ${e.javaClass.simpleName}")
                if (!canceled) onError(AiError.Network())
            } finally {
                runCatching { conn?.disconnect() }
            }
        }, "FileLens-AiChat")

        t.isDaemon = true
        t.start()

        return object : Cancelable {
            override fun cancel() {
                canceled = true
                runCatching { conn?.disconnect() }
            }
        }
    }

    /**
     * 连通性测试：发一条最短的消息，只关心能不能通。
     * 设置页的「测试连通」按钮用这个，不要用真实业务请求替代——那会白花钱。
     */
    fun testConnection(
            config: AiConfig,
            apiKey: String?,
            onResult: (ok: Boolean, message: String) -> Unit,
    ) {
        val began = System.currentTimeMillis()
        streamChat(
                config = config,
                apiKey = apiKey,
                messages = listOf(ChatMessage("user", "ping")),
                onDelta = {},
                onDone = {
                    val ms = System.currentTimeMillis() - began
                    onResult(true, "连通正常，模型 ${config.chatModel}，耗时 ${ms}ms")
                },
                onError = { onResult(false, it.userMessage) },
        )
    }

    // ------------------------------------------------------------ 内部

    private fun open(url: String, key: String): HttpURLConnection =
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                // 规则 2：日志与异常里一律不出现原始 Key
                setRequestProperty("Authorization", "Bearer $key")
            }

    private fun buildBody(model: String, messages: List<ChatMessage>): String {
        val arr = JSONArray()
        messages.forEach { m ->
            arr.put(JSONObject().put("role", m.role).put("content", m.content))
        }
        return JSONObject()
                .put("model", model)
                .put("stream", true)
                .put("temperature", 0.7)
                .put("messages", arr)
                .toString()
    }

    /** 非 2xx 时读 errorStream（读 inputStream 会抛异常） */
    private fun readError(c: HttpURLConnection): String = runCatching {
        val s = c.errorStream ?: c.inputStream
        s.bufferedReader().readText().take(400)
    }.getOrDefault("")

    /**
     * org.json 的 optString 会把 JSONObject.NULL 转成字符串 "null"，
     * 流式响应里必须绕开这个行为。
     */
    private fun safeString(o: JSONObject, key: String): String {
        val v = o.opt(key)
        return if (v == null || v == JSONObject.NULL) "" else v.toString()
    }
}

/** 错误码到错误类型的映射，独立出来便于单测 */
internal object AiErrors {

    fun classify(code: Int, detail: String): ApiClient.AiError = when (code) {
        401, 403 -> ApiClient.AiError.Auth()
        404 -> ApiClient.AiError.NotFound()
        400, 422 -> ApiClient.AiError.BadRequest(snippet(detail))
        429 -> ApiClient.AiError.RateLimited()
        in 500..599 -> ApiClient.AiError.Server(code)
        else -> ApiClient.AiError.BadRequest("HTTP $code")
    }

    /** 错误体截断：只留前后各 80 字，避免把整段响应灌进日志 */
    fun snippet(s: String): String {
        // 服务端偶尔会把请求头或 Key 回显在错误体里，落日志前先抹掉
        val t = s.replace(Regex("\\s+"), " ")
                .replace(Regex("(?i)sk-[A-Za-z0-9_-]{8,}"), "sk-***")
                .replace(Regex("(?i)bearer\\s+[A-Za-z0-9._-]{8,}"), "Bearer <redacted>")
                .trim()
        if (t.length <= 160) return t
        return t.take(80) + "…" + t.takeLast(80)
    }
}
