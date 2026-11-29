package com.example.controlfree.ai

import android.content.Context
import android.content.SharedPreferences

/** 非敏感的 AI 宠物开关；API Key 由 AiApiKeyStore 单独加密保存。 */
internal class AiCompanionPreferences internal constructor(
    context: Context,
    preferencesName: String = PREFERENCES_NAME
) {
    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    fun isCompanionEnabled(): Boolean = try {
        preferences.getBoolean(KEY_COMPANION_ENABLED, true)
    } catch (_: RuntimeException) {
        true
    }

    // 以下 setter 均为设置页开关，用 apply() 异步落盘避免 UI 线程同步 fsync。
    fun setCompanionEnabled(enabled: Boolean): Boolean = try {
        preferences.edit().putBoolean(KEY_COMPANION_ENABLED, enabled).apply()
        true
    } catch (_: RuntimeException) {
        false
    }

    fun isLockChatEnabled(): Boolean = try {
        preferences.getBoolean(KEY_LOCK_CHAT_ENABLED, true)
    } catch (_: RuntimeException) {
        true
    }

    fun setLockChatEnabled(enabled: Boolean): Boolean = try {
        preferences.edit().putBoolean(KEY_LOCK_CHAT_ENABLED, enabled).apply()
        true
    } catch (_: RuntimeException) {
        false
    }

    fun getPetPersonality(): AiPersonality = try {
        val key = preferences.getString(KEY_PET_PERSONALITY, AiPersonality.GENTLE.key).orEmpty()
        AiPersonality.fromKey(key)
    } catch (_: RuntimeException) {
        AiPersonality.GENTLE
    }

    fun setPetPersonality(personality: AiPersonality): Boolean = try {
        preferences.edit().putString(KEY_PET_PERSONALITY, personality.key).apply()
        true
    } catch (_: RuntimeException) {
        false
    }

    fun getAiBaseUrl(): String = try {
        preferences.getString(KEY_AI_BASE_URL, AiServiceConfig.DEFAULT_BASE_URL)
            ?: AiServiceConfig.DEFAULT_BASE_URL
    } catch (_: RuntimeException) {
        AiServiceConfig.DEFAULT_BASE_URL
    }

    fun getAiModel(): String = try {
        preferences.getString(KEY_AI_MODEL, AiServiceConfig.DEFAULT_MODEL)
            ?: AiServiceConfig.DEFAULT_MODEL
    } catch (_: RuntimeException) {
        AiServiceConfig.DEFAULT_MODEL
    }

    fun saveAiService(baseUrl: String, model: String): Boolean = try {
        preferences.edit()
            .putString(KEY_AI_BASE_URL, baseUrl)
            .putString(KEY_AI_MODEL, model)
            .apply()
        true
    } catch (_: RuntimeException) {
        false
    }

    companion object {
        internal const val PREFERENCES_NAME = "control_free_ai_companion"
        private const val KEY_COMPANION_ENABLED = "companion_enabled"
        private const val KEY_LOCK_CHAT_ENABLED = "lock_chat_enabled"
        private const val KEY_PET_PERSONALITY = "pet_personality"
        private const val KEY_AI_BASE_URL = "ai_base_url"
        private const val KEY_AI_MODEL = "ai_model"

        @Volatile
        private var instance: AiCompanionPreferences? = null

        fun getInstance(context: Context): AiCompanionPreferences =
            instance ?: synchronized(this) {
                instance ?: AiCompanionPreferences(context.applicationContext).also {
                    instance = it
                }
            }
    }
}
