package com.spacelens.app.core.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * API Key 的安全存储。
 *
 * 密钥由 Android Keystore 生成并由 TEE 保管，应用只拿到"加解密能力"，拿不到密钥本身；
 * 因此反编译 APK 也剥离不出 Key。落盘内容只有 `base64(IV):base64(密文)`。
 *
 * 三条铁律（评审时逐条核）：
 * 1. 任何日志、异常信息里不得出现 Key 或其片段；需要标识时用 [maskKey]
 * 2. Authorization 头一律以 `Bearer <redacted>` 打印
 * 3. 该 prefs 文件排除出 auto backup（见 backup_rules.xml）
 *
 * 移植自 PocketAgent 的 SecurePrefs（已在真机验证）。改动只有两处：
 * - KEY_ALIAS 带 filelens 前缀：同机装了 PocketAgent 时，Keystore 同名条目会互相覆盖导致解密失败
 * - 解密失败一律返回 null，业务层把"解不出来"与"没配过"当同一状态，引导重新填写
 */
class KeyVault(context: Context) {

    companion object {
        private const val TAG = "KeyVault"
        private const val PREFS = "ai_secure"
        private const val KEY_ALIAS = "filelens_master"
        private const val K_API = "api_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128

        /** 只露头尾：sk-abc…wxyz → sk-****wxyz */
        fun maskKey(k: String?): String {
            if (k.isNullOrEmpty()) return "（未配置）"
            if (k.length <= 8) return "****"
            return k.take(3) + "****" + k.takeLast(4)
        }
    }

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
                KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        // IV 每次由 init 随机生成，绝不复用：同密钥同 IV 会把 GCM 直接打穿
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(body, Base64.NO_WRAP)
    } catch (e: Exception) {
        // 只记异常类型，不记明文
        Log.w(TAG, "encrypt failed: ${e.javaClass.simpleName}")
        null
    }

    private fun decrypt(stored: String): String? = try {
        val parts = stored.split(":")
        if (parts.size != 2) null else {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val body = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(body), Charsets.UTF_8)
        }
    } catch (e: Exception) {
        // 换机 / 重装 / 密文被改都会走到这里，返回 null 而不是抛
        Log.w(TAG, "decrypt failed: ${e.javaClass.simpleName}")
        null
    }

    var apiKey: String?
        get() = prefs.getString(K_API, null)?.let { decrypt(it) }
        set(value) {
            if (value.isNullOrBlank()) {
                prefs.edit().remove(K_API).apply()
            } else {
                val enc = encrypt(value.trim()) ?: return
                prefs.edit().putString(K_API, enc).apply()
            }
        }

    fun hasKey(): Boolean = !apiKey.isNullOrBlank()

    /** 当前 Key 的脱敏展示，供设置页显示 */
    fun masked(): String = maskKey(apiKey)

    /**
     * 清空配置：删密文 + 删 Keystore 条目。
     * 只删 prefs 不删 Keystore 的话，条目会一直留在系统里直到卸载。
     */
    fun clear() {
        prefs.edit().remove(K_API).apply()
        runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
        }.onFailure { Log.w(TAG, "deleteEntry failed: ${it.javaClass.simpleName}") }
    }
}
