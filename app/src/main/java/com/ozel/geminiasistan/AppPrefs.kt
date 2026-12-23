package com.ozel.geminiasistan

import android.content.Context
import java.util.Locale

enum class WakeMode { API_CHAT, LAUNCH_GEMINI }

data class AssistantConfig(
    val apiKey: String,
    val modelName: String,
    val systemPrompt: String,
    val wakeWordsRaw: String,
    val exitWordsRaw: String,
    val useBeep: Boolean,
    val vibrateOnWake: Boolean,
    val speechRate: Float,
    val cmdStartTimeoutSec: Int,
    val wakeMode: WakeMode
) {
    val wakeWords: List<String> get() = AppPrefs.parseWordList(wakeWordsRaw)
    val exitWords: List<String> get() = AppPrefs.parseWordList(exitWordsRaw)
}

object AppPrefs {
    private const val PREFS_NAME = "ozel_gemini_v2_prefs"
    private const val KEY_API_KEY = "api_key"
    private const val KEY_MODEL_NAME = "model_name"
    private const val KEY_SYSTEM_PROMPT = "system_prompt"
    private const val KEY_WAKE_WORDS = "wake_words"
    private const val KEY_EXIT_WORDS = "exit_words"
    private const val KEY_USE_BEEP = "use_beep"
    private const val KEY_VIBRATE = "vibrate"
    private const val KEY_SPEECH_RATE = "speech_rate"
    private const val KEY_CMD_TIMEOUT = "cmd_timeout_sec"
    private const val KEY_WAKE_MODE = "wake_mode"

    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
    const val DEFAULT_SYSTEM_PROMPT =
        "Sen Android telefonda çalışan sesli bir yapay zeka asistanısın. Kısa, doğal ve sesli okumaya uygun düz Türkçe cevap ver. Markdown, yıldız veya diyez işareti kullanma."
    const val DEFAULT_WAKE_WORDS = "uyan dostum, hey kanka, selam asistan, merhaba yapay zeka"
    const val DEFAULT_EXIT_WORDS = "dinlemeyi durdur, hoşça kal"

    val TR_LOCALE: Locale = Locale.forLanguageTag("tr-TR")

    fun load(context: Context): AssistantConfig {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val modeName = sp.getString(KEY_WAKE_MODE, WakeMode.API_CHAT.name)
        val mode = if (modeName == WakeMode.LAUNCH_GEMINI.name) WakeMode.LAUNCH_GEMINI else WakeMode.API_CHAT

        return AssistantConfig(
            apiKey = sp.getString(KEY_API_KEY, "") ?: "",
            modelName = sp.getString(KEY_MODEL_NAME, DEFAULT_MODEL)?.ifBlank { DEFAULT_MODEL } ?: DEFAULT_MODEL,
            systemPrompt = sp.getString(KEY_SYSTEM_PROMPT, DEFAULT_SYSTEM_PROMPT)?.ifBlank { DEFAULT_SYSTEM_PROMPT } ?: DEFAULT_SYSTEM_PROMPT,
            wakeWordsRaw = sp.getString(KEY_WAKE_WORDS, DEFAULT_WAKE_WORDS)?.ifBlank { DEFAULT_WAKE_WORDS } ?: DEFAULT_WAKE_WORDS,
            exitWordsRaw = sp.getString(KEY_EXIT_WORDS, DEFAULT_EXIT_WORDS)?.ifBlank { DEFAULT_EXIT_WORDS } ?: DEFAULT_EXIT_WORDS,
            useBeep = sp.getBoolean(KEY_USE_BEEP, false),
            vibrateOnWake = sp.getBoolean(KEY_VIBRATE, true),
            speechRate = sp.getFloat(KEY_SPEECH_RATE, 1.0f).coerceIn(0.7f, 1.6f),
            cmdStartTimeoutSec = sp.getInt(KEY_CMD_TIMEOUT, 7).coerceIn(4, 12),
            wakeMode = mode
        )
    }

    fun save(context: Context, cfg: AssistantConfig) {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .putString(KEY_API_KEY, cfg.apiKey.trim())
            .putString(KEY_MODEL_NAME, cfg.modelName.trim().ifBlank { DEFAULT_MODEL })
            .putString(KEY_SYSTEM_PROMPT, cfg.systemPrompt.trim().ifBlank { DEFAULT_SYSTEM_PROMPT })
            .putString(KEY_WAKE_WORDS, cfg.wakeWordsRaw.trim().ifBlank { DEFAULT_WAKE_WORDS })
            .putString(KEY_EXIT_WORDS, cfg.exitWordsRaw.trim().ifBlank { DEFAULT_EXIT_WORDS })
            .putBoolean(KEY_USE_BEEP, cfg.useBeep)
            .putBoolean(KEY_VIBRATE, cfg.vibrateOnWake)
            .putFloat(KEY_SPEECH_RATE, cfg.speechRate.coerceIn(0.7f, 1.6f))
            .putInt(KEY_CMD_TIMEOUT, cfg.cmdStartTimeoutSec.coerceIn(4, 12))
            .putString(KEY_WAKE_MODE, cfg.wakeMode.name)
            .apply()
    }

    fun normalizeTr(text: String): String =
        text.replace("İ", "i")
            .replace("I", "ı")
            .lowercase(TR_LOCALE)
            .replace(Regex("\\s+"), " ")
            .trim()

    fun parseWordList(raw: String): List<String> =
        raw.split(",", "\n", ";")
            .map { normalizeTr(it) }
            .filter { it.isNotBlank() }
            .distinct()
}
