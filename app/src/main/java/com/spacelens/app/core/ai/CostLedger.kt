package com.spacelens.app.core.ai

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 本地成本账本。
 *
 * 目的只有一个：**让用户在花钱之前知道大概要花多少，花完之后知道已经花了多少**。
 * 服务商账单是月结的，应用里如果不记账，用户对"这次操作花了多少"完全没有感知。
 *
 * 口径说明：这里记的是**估算值**，不是账单。差异来自分词方式与服务商的计价规则，
 * 所以对外一律写"约"。
 */
object CostLedger {

    private const val PREFS = "ai_cost"
    private const val K_MONTH = "month"
    private const val K_IN = "tokens_in"
    private const val K_OUT = "tokens_out"
    private const val K_CALLS = "calls"
    private const val K_PRICE_IN = "price_in"
    private const val K_PRICE_OUT = "price_out"

    data class Usage(val month: String, val tokensIn: Long, val tokensOut: Long, val calls: Int) {
        fun cost(priceIn: Float, priceOut: Float): Float =
                (tokensIn / 1_000_000f) * priceIn + (tokensOut / 1_000_000f) * priceOut
    }

    /**
     * 估算 token 数。
     *
     * 中文约 1 字 ≈ 1.8 token，英文约 1 词 ≈ 1.3 token。
     * 不需要精确——用途是"超阈值前拦一下"，±20% 的误差不影响判断。
     */
    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var cjk = 0
        var other = 0
        for (ch in text) {
            if (ch.code in 0x4E00..0x9FFF || ch.code in 0x3000..0x303F) cjk++ else other++
        }
        // 非中文按每 4 个字符约一个词估算
        return max(1, (cjk * 1.8f + (other / 4f) * 1.3f).roundToInt())
    }

    fun estimateMessages(messages: List<ApiClient.ChatMessage>): Int =
            messages.sumOf { estimateTokens(it.content) + 4 }

    /** 记一次调用。失败与取消不应调用本方法，否则账本会虚高。 */
    fun record(context: Context, tokensIn: Int, tokensOut: Int) {
        val p = prefs(context)
        val month = currentMonth()
        val sameMonth = p.getString(K_MONTH, month) == month
        val inSum = (if (sameMonth) p.getLong(K_IN, 0) else 0) + tokensIn
        val outSum = (if (sameMonth) p.getLong(K_OUT, 0) else 0) + tokensOut
        val calls = (if (sameMonth) p.getInt(K_CALLS, 0) else 0) + 1
        p.edit()
                .putString(K_MONTH, month)
                .putLong(K_IN, inSum)
                .putLong(K_OUT, outSum)
                .putInt(K_CALLS, calls)
                .apply()
    }

    fun usage(context: Context): Usage {
        val p = prefs(context)
        val month = currentMonth()
        val same = p.getString(K_MONTH, month) == month
        return Usage(
                month = month,
                tokensIn = if (same) p.getLong(K_IN, 0) else 0,
                tokensOut = if (same) p.getLong(K_OUT, 0) else 0,
                calls = if (same) p.getInt(K_CALLS, 0) else 0,
        )
    }

    /** 单价（元 / 百万 token）。各家不同，让用户自己填；默认 0 表示不估算费用。 */
    fun priceIn(context: Context): Float = prefs(context).getFloat(K_PRICE_IN, 0f)
    fun priceOut(context: Context): Float = prefs(context).getFloat(K_PRICE_OUT, 0f)

    fun setPrice(context: Context, inYuan: Float, outYuan: Float) {
        prefs(context).edit().putFloat(K_PRICE_IN, inYuan).putFloat(K_PRICE_OUT, outYuan).apply()
    }

    /** 超预算则返回 true。预算为 0 视为不限制。 */
    fun overBudget(context: Context, config: AiConfig): Boolean {
        if (config.monthlyBudget <= 0f) return false
        val pIn = priceIn(context)
        val pOut = priceOut(context)
        if (pIn <= 0f && pOut <= 0f) return false    // 没填单价就无法判断，不拦
        return usage(context).cost(pIn, pOut) >= config.monthlyBudget
    }

    /** 单次预估费用，用于"这次大概要花 X 元"的确认弹窗 */
    fun estimateCost(context: Context, tokensIn: Int, estTokensOut: Int): Float {
        val pIn = priceIn(context)
        val pOut = priceOut(context)
        return (tokensIn / 1_000_000f) * pIn + (estTokensOut / 1_000_000f) * pOut
    }

    fun reset(context: Context) {
        prefs(context).edit().clear().apply()
    }

    private fun prefs(context: Context) =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun currentMonth(): String =
            SimpleDateFormat("yyyy-MM", Locale.US).format(Date())
}
