package com.aquaflow.voice.config

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class EngineMode(val title: String, val subtitle: String) {
    GROQ_TURBO(
        "Groq 超高速モード (推奨)",
        "Whisper v3 Turbo + Llama 3.3 70B — 反応速度 0.3〜0.5秒"
    ),
    GROQ_GEMINI_HYBRID(
        "Groq + Gemini ハイブリッド",
        "Groqでリアルタイム文字起こし ＋ Gemini 2.5 Flashで高精度な日本語整形"
    ),
    GEMINI_AUDIO_FUSION(
        "Gemini Audio+LLM 一発処理",
        "Gemini 2.5 Flashが音声から直接「意図」を汲み取りフィラー除去・言い直し修正"
    )
}

enum class TriggerKeyMode(val title: String) {
    VOLUME_DOWN_HOLD("音量ダウンキー長押し (推奨)"),
    VOLUME_UP_HOLD("音量アップキー長押し")
}

data class DictationHistoryItem(
    val id: Long,
    val rawText: String,
    val polishedText: String,
    val latencyMs: Long,
    val targetPackage: String,
    val timestampMs: Long
)

class AppSettings private constructor(context: Context) {

    private val prefs: SharedPreferences = createSecurePrefs(context.applicationContext)

    private val _historyFlow = MutableStateFlow(loadHistory())
    val historyFlow: StateFlow<List<DictationHistoryItem>> = _historyFlow.asStateFlow()

    var groqApiKey: String
        get() = prefs.getString(KEY_GROQ_API, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_GROQ_API, value.trim()).apply()

    var geminiApiKey: String
        get() = prefs.getString(KEY_GEMINI_API, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_GEMINI_API, value.trim()).apply()

    var engineMode: EngineMode
        get() {
            val raw = prefs.getString(KEY_ENGINE_MODE, EngineMode.GROQ_TURBO.name)
            return EngineMode.entries.firstOrNull { it.name == raw } ?: EngineMode.GROQ_TURBO
        }
        set(value) = prefs.edit().putString(KEY_ENGINE_MODE, value.name).apply()

    var triggerKeyMode: TriggerKeyMode
        get() {
            val raw = prefs.getString(KEY_TRIGGER_MODE, TriggerKeyMode.VOLUME_DOWN_HOLD.name)
            return TriggerKeyMode.entries.firstOrNull { it.name == raw }
                ?: TriggerKeyMode.VOLUME_DOWN_HOLD
        }
        set(value) = prefs.edit().putString(KEY_TRIGGER_MODE, value.name).apply()

    var holdThresholdMs: Long
        get() = prefs.getLong(KEY_HOLD_THRESHOLD_MS, 220L).coerceIn(140L, 600L)
        set(value) = prefs.edit().putLong(KEY_HOLD_THRESHOLD_MS, value.coerceIn(140L, 600L)).apply()

    var onlyWhenInputFocused: Boolean
        get() = prefs.getBoolean(KEY_ONLY_INPUT_FOCUSED, false)
        set(value) = prefs.edit().putBoolean(KEY_ONLY_INPUT_FOCUSED, value).apply()

    var showFloatingMicPill: Boolean
        get() = prefs.getBoolean(KEY_FLOATING_MIC_PILL, false)
        set(value) = prefs.edit().putBoolean(KEY_FLOATING_MIC_PILL, value).apply()

    var enableStreamingPreview: Boolean
        get() = prefs.getBoolean(KEY_STREAMING_PREVIEW, true)
        set(value) = prefs.edit().putBoolean(KEY_STREAMING_PREVIEW, value).apply()

    var enableLlmPolish: Boolean
        get() = prefs.getBoolean(KEY_LLM_POLISH, true)
        set(value) = prefs.edit().putBoolean(KEY_LLM_POLISH, value).apply()

    var enableContextAwareness: Boolean
        get() = prefs.getBoolean(KEY_CONTEXT_AWARENESS, true)
        set(value) = prefs.edit().putBoolean(KEY_CONTEXT_AWARENESS, value).apply()

    var customDictionary: String
        get() = prefs.getString(
            KEY_CUSTOM_DICTIONARY,
            "Aqua Voice, Groq, Gemini, Kotlin, GitHub, TypeScript, Slack"
        ).orEmpty()
        set(value) = prefs.edit().putString(KEY_CUSTOM_DICTIONARY, value).apply()

    var customInstructions: String
        get() = prefs.getString(KEY_CUSTOM_INSTRUCTIONS, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_CUSTOM_INSTRUCTIONS, value).apply()

    fun parsedDictionaryTerms(): List<String> {
        return customDictionary
            .split(',', '、', '\n', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun resolveEffectiveEngine(): EngineMode {
        val hasGroq = groqApiKey.isNotBlank()
        val hasGemini = geminiApiKey.isNotBlank()
        return when (engineMode) {
            EngineMode.GROQ_TURBO -> {
                if (hasGroq) EngineMode.GROQ_TURBO
                else if (hasGemini) EngineMode.GEMINI_AUDIO_FUSION
                else EngineMode.GROQ_TURBO
            }
            EngineMode.GROQ_GEMINI_HYBRID -> {
                if (hasGroq && hasGemini) EngineMode.GROQ_GEMINI_HYBRID
                else if (hasGroq) EngineMode.GROQ_TURBO
                else if (hasGemini) EngineMode.GEMINI_AUDIO_FUSION
                else EngineMode.GROQ_GEMINI_HYBRID
            }
            EngineMode.GEMINI_AUDIO_FUSION -> {
                if (hasGemini) EngineMode.GEMINI_AUDIO_FUSION
                else if (hasGroq) EngineMode.GROQ_TURBO
                else EngineMode.GEMINI_AUDIO_FUSION
            }
        }
    }

    fun addHistoryItem(item: DictationHistoryItem) {
        val updated = (listOf(item) + _historyFlow.value).take(25)
        _historyFlow.value = updated
        saveHistory(updated)
    }

    fun clearHistory() {
        _historyFlow.value = emptyList()
        prefs.edit().remove(KEY_HISTORY_JSON).apply()
    }

    private fun loadHistory(): List<DictationHistoryItem> {
        val raw = prefs.getString(KEY_HISTORY_JSON, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        DictationHistoryItem(
                            id = obj.optLong("id"),
                            rawText = obj.optString("rawText"),
                            polishedText = obj.optString("polishedText"),
                            latencyMs = obj.optLong("latencyMs"),
                            targetPackage = obj.optString("targetPackage"),
                            timestampMs = obj.optLong("timestampMs")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveHistory(items: List<DictationHistoryItem>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("rawText", item.rawText)
                    put("polishedText", item.polishedText)
                    put("latencyMs", item.latencyMs)
                    put("targetPackage", item.targetPackage)
                    put("timestampMs", item.timestampMs)
                }
            )
        }
        prefs.edit().putString(KEY_HISTORY_JSON, arr.toString()).apply()
    }

    private fun createSecurePrefs(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                "aquaflow_secure_prefs",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Exception) {
            context.getSharedPreferences("aquaflow_fallback_prefs", Context.MODE_PRIVATE)
        }
    }

    companion object {
        private const val KEY_GROQ_API = "groq_api_key"
        private const val KEY_GEMINI_API = "gemini_api_key"
        private const val KEY_ENGINE_MODE = "engine_mode"
        private const val KEY_TRIGGER_MODE = "trigger_mode"
        private const val KEY_HOLD_THRESHOLD_MS = "hold_threshold_ms"
        private const val KEY_ONLY_INPUT_FOCUSED = "only_input_focused"
        private const val KEY_FLOATING_MIC_PILL = "floating_mic_pill"
        private const val KEY_STREAMING_PREVIEW = "streaming_preview"
        private const val KEY_LLM_POLISH = "llm_polish"
        private const val KEY_CONTEXT_AWARENESS = "context_awareness"
        private const val KEY_CUSTOM_DICTIONARY = "custom_dictionary"
        private const val KEY_CUSTOM_INSTRUCTIONS = "custom_instructions"
        private const val KEY_HISTORY_JSON = "history_json"

        @Volatile
        private var INSTANCE: AppSettings? = null

        fun getInstance(context: Context): AppSettings {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AppSettings(context).also { INSTANCE = it }
            }
        }
    }
}
