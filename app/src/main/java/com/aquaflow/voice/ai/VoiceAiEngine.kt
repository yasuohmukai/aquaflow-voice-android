package com.aquaflow.voice.ai

import android.util.Base64
import com.aquaflow.voice.config.EngineMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class DictationResult(
    val rawTranscript: String,
    val finalText: String,
    val sttLatencyMs: Long,
    val polishLatencyMs: Long,
    val totalLatencyMs: Long
)

class VoiceAiException(message: String, cause: Throwable? = null) : IOException(message, cause)

class VoiceAiEngine(
    private val httpClient: OkHttpClient = defaultHttpClient()
) {

    /**
     * Pre-warms DNS + TCP + TLS 1.3 + HTTP/2 sockets as soon as the user presses Push-to-Talk,
     * shaving 150-300ms off button-release latency on mobile networks.
     */
    suspend fun prewarmConnections(mode: EngineMode, hasGroq: Boolean, hasGemini: Boolean) {
        withContext(Dispatchers.IO) {
            try {
                if (hasGroq && (mode == EngineMode.GROQ_TURBO || mode == EngineMode.GROQ_GEMINI_HYBRID)) {
                    val req = Request.Builder()
                        .url("https://api.groq.com/openai/v1/models")
                        .head()
                        .build()
                    httpClient.newCall(req).execute().close()
                }
            } catch (_: Exception) {
            }
            try {
                if (hasGemini && (mode == EngineMode.GEMINI_AUDIO_FUSION || mode == EngineMode.GROQ_GEMINI_HYBRID)) {
                    val req = Request.Builder()
                        .url("https://generativelanguage.googleapis.com/$GEMINI_MODELS_ROOT")
                        .head()
                        .build()
                    httpClient.newCall(req).execute().close()
                }
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Fast live preview transcription while the user is still holding the button.
     */
    suspend fun transcribePreview(
        wavBytes: ByteArray,
        mode: EngineMode,
        groqApiKey: String,
        geminiApiKey: String,
        dictionaryTerms: List<String>
    ): String = withContext(Dispatchers.IO) {
        if (wavBytes.isEmpty()) return@withContext ""
        if (groqApiKey.isNotBlank()) {
            // Groq Whisper v3 Turbo (~120-200ms) is always fastest for live streaming preview
            transcribeWithGroqWhisper(wavBytes, groqApiKey, dictionaryTerms)
        } else if (geminiApiKey.isNotBlank() && mode == EngineMode.GEMINI_AUDIO_FUSION) {
            transcribeAudioWithGemini(
                wavBytes = wavBytes,
                geminiApiKey = geminiApiKey,
                dictionaryTerms = dictionaryTerms,
                appCategory = null,
                customInstructions = "",
                isLivePreview = true
            )
        } else {
            ""
        }
    }

    /**
     * Executes full STT + optional LLM polish pipeline when Push-to-Talk is released.
     * If [cachedRawTranscript] is already available (from a streaming preview that covered all speech),
     * skips redundant STT and jumps straight to 150ms LLM polish!
     */
    suspend fun processFinalDictation(
        wavBytes: ByteArray,
        mode: EngineMode,
        groqApiKey: String,
        geminiApiKey: String,
        enableLlmPolish: Boolean,
        dictionaryTerms: List<String>,
        appCategory: AppCategory?,
        customInstructions: String,
        cachedRawTranscript: String? = null
    ): DictationResult = withContext(Dispatchers.IO) {
        val totalStart = System.currentTimeMillis()

        when (mode) {
            EngineMode.GEMINI_AUDIO_FUSION -> {
                if (geminiApiKey.isBlank()) {
                    throw VoiceAiException("Gemini APIキーが設定されていません")
                }
                val sttStart = System.currentTimeMillis()
                val text = transcribeAudioWithGemini(
                    wavBytes = wavBytes,
                    geminiApiKey = geminiApiKey,
                    dictionaryTerms = dictionaryTerms,
                    appCategory = appCategory,
                    customInstructions = customInstructions,
                    isLivePreview = !enableLlmPolish
                )
                val elapsed = System.currentTimeMillis() - sttStart
                DictationResult(
                    rawTranscript = text,
                    finalText = text,
                    sttLatencyMs = elapsed,
                    polishLatencyMs = 0L,
                    totalLatencyMs = System.currentTimeMillis() - totalStart
                )
            }

            EngineMode.GROQ_TURBO, EngineMode.GROQ_GEMINI_HYBRID -> {
                if (groqApiKey.isBlank()) {
                    throw VoiceAiException("Groq APIキーが設定されていません")
                }
                val sttStart = System.currentTimeMillis()
                val rawText = if (!cachedRawTranscript.isNullOrBlank()) {
                    cachedRawTranscript
                } else {
                    transcribeWithGroqWhisper(wavBytes, groqApiKey, dictionaryTerms)
                }
                val sttLatency = System.currentTimeMillis() - sttStart

                if (rawText.isBlank() || !enableLlmPolish) {
                    return@withContext DictationResult(
                        rawTranscript = rawText,
                        finalText = rawText,
                        sttLatencyMs = sttLatency,
                        polishLatencyMs = 0L,
                        totalLatencyMs = System.currentTimeMillis() - totalStart
                    )
                }

                val polishStart = System.currentTimeMillis()
                val polished = try {
                    if (mode == EngineMode.GROQ_GEMINI_HYBRID && geminiApiKey.isNotBlank()) {
                        polishTextWithGemini(
                            rawTranscript = rawText,
                            geminiApiKey = geminiApiKey,
                            dictionaryTerms = dictionaryTerms,
                            appCategory = appCategory,
                            customInstructions = customInstructions
                        )
                    } else {
                        polishTextWithGroqLlama(
                            rawTranscript = rawText,
                            groqApiKey = groqApiKey,
                            dictionaryTerms = dictionaryTerms,
                            appCategory = appCategory,
                            customInstructions = customInstructions
                        )
                    }
                } catch (_: Exception) {
                    // Fail-safe: never lose user's dictated text if LLM polish hiccups
                    rawText
                }
                val polishLatency = System.currentTimeMillis() - polishStart

                DictationResult(
                    rawTranscript = rawText,
                    finalText = PromptBuilder.sanitizeLlmOutput(polished, rawText),
                    sttLatencyMs = sttLatency,
                    polishLatencyMs = polishLatency,
                    totalLatencyMs = System.currentTimeMillis() - totalStart
                )
            }
        }
    }

    fun transcribeWithGroqWhisper(
        wavBytes: ByteArray,
        groqApiKey: String,
        dictionaryTerms: List<String>
    ): String {
        val wavBody = wavBytes.toRequestBody("audio/wav".toMediaType())
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "speech.wav", wavBody)
            .addFormDataPart("model", GROQ_WHISPER_MODEL)
            .addFormDataPart("language", "ja")
            .addFormDataPart("temperature", "0")
            .addFormDataPart("response_format", "json")
            .addFormDataPart("prompt", PromptBuilder.buildWhisperConditioningPrompt(dictionaryTerms))
            .build()

        val request = Request.Builder()
            .url("https://api.groq.com/openai/v1/audio/transcriptions")
            .header("Authorization", "Bearer $groqApiKey")
            .post(multipart)
            .build()

        httpClient.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw VoiceAiException("Groq STT エラー (${response.code}): ${extractErrorMessage(bodyStr)}")
            }
            val json = JSONObject(bodyStr)
            return json.optString("text", "").trim()
        }
    }

    fun polishTextWithGroqLlama(
        rawTranscript: String,
        groqApiKey: String,
        dictionaryTerms: List<String>,
        appCategory: AppCategory?,
        customInstructions: String
    ): String {
        val systemPrompt = PromptBuilder.buildPolishSystemPrompt(
            dictionaryTerms = dictionaryTerms,
            appCategory = appCategory,
            customInstructions = customInstructions
        )
        val payload = JSONObject().apply {
            put("model", GROQ_LLM_MODEL)
            put("temperature", 0.1)
            put("max_tokens", 1024)
            put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemPrompt))
                    .put(
                        JSONObject()
                            .put("role", "user")
                            .put("content", PromptBuilder.wrapUserTranscript(rawTranscript))
                    )
            )
        }

        val request = Request.Builder()
            .url("https://api.groq.com/openai/v1/chat/completions")
            .header("Authorization", "Bearer $groqApiKey")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw VoiceAiException("Groq LLM エラー (${response.code}): ${extractErrorMessage(bodyStr)}")
            }
            val json = JSONObject(bodyStr)
            val content = json.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content", "")
                .orEmpty()
            return PromptBuilder.sanitizeLlmOutput(content, rawTranscript)
        }
    }

    fun polishTextWithGemini(
        rawTranscript: String,
        geminiApiKey: String,
        dictionaryTerms: List<String>,
        appCategory: AppCategory?,
        customInstructions: String
    ): String {
        val systemPrompt = PromptBuilder.buildPolishSystemPrompt(
            dictionaryTerms = dictionaryTerms,
            appCategory = appCategory,
            customInstructions = customInstructions
        )
        val payload = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemPrompt))
                )
            )
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put("text", PromptBuilder.wrapUserTranscript(rawTranscript))
                        )
                    )
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.1)
                    // Disable internal thinking tokens for sub-400ms latency on Gemini 2.5 Flash
                    put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                }
            )
        }

        return executeGeminiGenerateContent(payload, geminiApiKey)
    }

    fun transcribeAudioWithGemini(
        wavBytes: ByteArray,
        geminiApiKey: String,
        dictionaryTerms: List<String>,
        appCategory: AppCategory?,
        customInstructions: String,
        isLivePreview: Boolean
    ): String {
        val prompt = PromptBuilder.buildGeminiAudioFusionPrompt(
            dictionaryTerms = dictionaryTerms,
            appCategory = appCategory,
            customInstructions = customInstructions,
            isLivePreview = isLivePreview
        )
        val base64Audio = encodeBase64(wavBytes)

        val parts = JSONArray()
            .put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", "audio/wav")
                        .put("data", base64Audio)
                )
            )
            .put(JSONObject().put("text", prompt))

        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.1)
                    put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                }
            )
        }

        return executeGeminiGenerateContent(payload, geminiApiKey)
    }

    private fun executeGeminiGenerateContent(payload: JSONObject, geminiApiKey: String): String {
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/$GEMINI_MODELS_ROOT/$GEMINI_FLASH_MODEL:generateContent")
            .header("x-goog-api-key", geminiApiKey)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw VoiceAiException("Gemini API エラー (${response.code}): ${extractErrorMessage(bodyStr)}")
            }
            return parseGeminiTextResponse(bodyStr)
        }
    }

    internal fun parseGeminiTextResponse(bodyStr: String): String {
        val json = JSONObject(bodyStr)
        val parts = json.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: return ""

        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (!part.optBoolean("thought", false)) {
                sb.append(part.optString("text", ""))
            }
        }
        return sb.toString().trim()
    }

    private fun encodeBase64(bytes: ByteArray): String {
        return try {
            java.util.Base64.getEncoder().encodeToString(bytes)
        } catch (_: Throwable) {
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
    }

    private fun extractErrorMessage(body: String): String {
        return try {
            val json = JSONObject(body)
            json.optJSONObject("error")?.optString("message")
                ?.takeIf { it.isNotBlank() }
                ?: body.take(140)
        } catch (_: Exception) {
            body.take(140)
        }
    }

    companion object {
        const val GROQ_WHISPER_MODEL = "whisper-large-v3-turbo"
        const val GROQ_LLM_MODEL = "llama-3.3-70b-versatile"
        const val GEMINI_FLASH_MODEL = "gemini-2.5-flash"
        private const val GEMINI_MODELS_ROOT = "v1beta/models"

        fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}
