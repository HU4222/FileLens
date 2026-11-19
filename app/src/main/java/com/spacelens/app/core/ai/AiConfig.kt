package com.spacelens.app.core.ai

import android.content.Context

/**
 * AI 配置（不含密钥）。
 *
 * 密钥单独由 [KeyVault] 加密保存，这里只放可明文存在的四项。
 * baseUrl 允许用户填到不同深度，统一在 [normalizeBaseUrl] 里补成以 /chat/completions 为后缀的完整地址。
 */
data class AiConfig(
        val baseUrl: String = DEFAULT_BASE,
        val chatModel: String = DEFAULT_CHAT_MODEL,
        val embedModel: String = DEFAULT_EMBED_MODEL,
        val enabled: Boolean = false,
        /** 仅本地模式：只跑 pHash 与规则分类，任何上传路径都被禁用 */
        val localOnly: Boolean = false,
        /** 月预算（元），0 表示不限制 */
        val monthlyBudget: Float = 0f,
) {
    val isReady: Boolean get() = enabled && baseUrl.isNotBlank() && chatModel.isNotBlank()

    companion object {
        const val DEFAULT_BASE = "https://api.deepseek.com"
        const val DEFAULT_CHAT_MODEL = "deepseek-flash"
        const val DEFAULT_EMBED_MODEL = ""
    }
}

/**
 * 非密钥配置的持久化。
 *
 * 用普通 SharedPreferences：这些值不敏感，加密只会增加解密失败面。
 * 真正的密钥在 [KeyVault]，两者刻意分开存。
 */
object AiSettings {

    private const val PREFS = "ai_settings"
    private const val K_BASE = "base_url"
    private const val K_CHAT = "chat_model"
    private const val K_EMBED = "embed_model"
    private const val K_ENABLED = "enabled"
    private const val K_LOCAL_ONLY = "local_only"
    private const val K_BUDGET = "monthly_budget"
    private const val K_INTRO = "intro_seen"

    fun load(context: Context): AiConfig {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val d = AiConfig()
        return AiConfig(
                baseUrl = p.getString(K_BASE, d.baseUrl) ?: d.baseUrl,
                chatModel = p.getString(K_CHAT, d.chatModel) ?: d.chatModel,
                embedModel = p.getString(K_EMBED, d.embedModel) ?: d.embedModel,
                enabled = p.getBoolean(K_ENABLED, false),
                localOnly = p.getBoolean(K_LOCAL_ONLY, false),
                monthlyBudget = p.getFloat(K_BUDGET, 0f),
        )
    }

    fun save(context: Context, c: AiConfig) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(K_BASE, c.baseUrl)
                .putString(K_CHAT, c.chatModel)
                .putString(K_EMBED, c.embedModel)
                .putBoolean(K_ENABLED, c.enabled)
                .putBoolean(K_LOCAL_ONLY, c.localOnly)
                .putFloat(K_BUDGET, c.monthlyBudget)
                .apply()
    }

    fun introSeen(context: Context): Boolean =
            prefs(context).getBoolean(K_INTRO, false)

    fun markIntroSeen(context: Context) {
        prefs(context).edit().putBoolean(K_INTRO, true).apply()
    }

    private fun prefs(context: Context) =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * 把用户填的地址补全成可直接 POST 的完整 URL。
     *
     * 用户可能填 `https://api.deepseek.com`、`.../v1` 或 `.../v1/chat/completions`，
     * 三种都要能用——否则第一次配置就会失败，而错误信息又看不出是地址问题。
     */
    fun normalizeBaseUrl(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return AiConfig.DEFAULT_BASE
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://$s"
        while (s.endsWith("/")) s = s.dropLast(1)
        return s
    }

    fun chatEndpoint(raw: String): String {
        val s = normalizeBaseUrl(raw)
        return when {
            s.endsWith("/chat/completions") -> s
            s.endsWith("/v1") -> "$s/chat/completions"
            else -> "$s/chat/completions"
        }
    }

    fun embedEndpoint(raw: String): String {
        val s = normalizeBaseUrl(raw)
        return when {
            s.endsWith("/embeddings") -> s
            s.endsWith("/v1") -> "$s/embeddings"
            else -> "$s/embeddings"
        }
    }
}
