package com.aquaflow.voice.ai

import com.aquaflow.voice.audio.LowLatencyAudioRecorder
import com.aquaflow.voice.audio.WavEncoder
import com.aquaflow.voice.config.AppSettings
import com.aquaflow.voice.config.DictationHistoryItem
import com.aquaflow.voice.config.EngineMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed class DictationUiState {
    data object Idle : DictationUiState()
    data class Listening(
        val livePreviewText: String,
        val amplitude: Float,
        val elapsedMs: Long
    ) : DictationUiState()

    data class Refining(val previewText: String) : DictationUiState()
    data class Completed(
        val insertedText: String,
        val latencyMs: Long,
        val copiedToClipboardOnly: Boolean
    ) : DictationUiState()

    data class Error(val message: String) : DictationUiState()
}

/**
 * Coordinates Push-to-Talk lifecycle:
 * 1. Immediate connection pre-warming + 16kHz PCM capture
 * 2. Periodic (~1.1s) sliding-window live streaming preview for the floating overlay bar
 * 3. Smart delta reuse + LLM polish on button release
 */
class StreamingDictationSession(
    private val scope: CoroutineScope,
    private val settings: AppSettings,
    private val aiEngine: VoiceAiEngine = VoiceAiEngine()
) {
    private val recorder = LowLatencyAudioRecorder(scope)

    private val _uiState = MutableStateFlow<DictationUiState>(DictationUiState.Idle)
    val uiState: StateFlow<DictationUiState> = _uiState.asStateFlow()

    val amplitudeFlow: StateFlow<Float> = recorder.amplitudeFlow

    private var previewJob: Job? = null
    private var amplitudeBridgeJob: Job? = null
    private var autoDismissJob: Job? = null

    @Volatile
    private var activeTargetPackage: String? = null

    @Volatile
    private var sessionStartMs: Long = 0L

    @Volatile
    private var latestPreviewText: String = ""

    @Volatile
    private var latestPreviewSampleEnd: Int = 0

    val isRecording: Boolean
        get() = recorder.isRecording

    fun startPushToTalk(targetPackageName: String?): Boolean {
        autoDismissJob?.cancel()
        val groqKey = settings.groqApiKey
        val geminiKey = settings.geminiApiKey
        if (groqKey.isBlank() && geminiKey.isBlank()) {
            _uiState.value = DictationUiState.Error("APIキーを設定してください（Groq または Gemini）")
            scheduleIdleReset(2800L)
            return false
        }

        if (!recorder.start()) {
            _uiState.value = DictationUiState.Error("マイクを開始できません（録音権限を確認してください）")
            scheduleIdleReset(2800L)
            return false
        }

        activeTargetPackage = targetPackageName
        sessionStartMs = System.currentTimeMillis()
        latestPreviewText = ""
        latestPreviewSampleEnd = 0

        _uiState.value = DictationUiState.Listening(
            livePreviewText = "",
            amplitude = 0f,
            elapsedMs = 0L
        )

        val effectiveMode = settings.resolveEffectiveEngine()

        // Pre-warm TLS/HTTP2 socket immediately while user begins speaking
        scope.launch(Dispatchers.IO) {
            aiEngine.prewarmConnections(
                mode = effectiveMode,
                hasGroq = groqKey.isNotBlank(),
                hasGemini = geminiKey.isNotBlank()
            )
        }

        // Bridge 30fps amplitude + timer into UI state
        amplitudeBridgeJob?.cancel()
        amplitudeBridgeJob = scope.launch(Dispatchers.Main.immediate) {
            recorder.amplitudeFlow.collect { amp ->
                if (recorder.isRecording) {
                    _uiState.value = DictationUiState.Listening(
                        livePreviewText = latestPreviewText,
                        amplitude = amp,
                        elapsedMs = System.currentTimeMillis() - sessionStartMs
                    )
                }
            }
        }

        // Start real-time streaming preview loop if enabled
        previewJob?.cancel()
        if (settings.enableStreamingPreview) {
            previewJob = startStreamingPreviewLoop(effectiveMode, groqKey, geminiKey)
        }

        return true
    }

    /**
     * Called immediately when the user releases the Push-to-Talk button.
     * Invokes [onInsertText] with the final polished text on the Main thread.
     */
    fun finishPushToTalk(onInsertText: suspend (String) -> Boolean) {
        if (!recorder.isRecording) return

        previewJob?.cancel()
        amplitudeBridgeJob?.cancel()

        val previewSnapshot = latestPreviewText
        val previewEndSample = latestPreviewSampleEnd
        _uiState.value = DictationUiState.Refining(previewSnapshot)

        scope.launch(Dispatchers.Main) {
            val allSamples = recorder.stopAndCollectSamples()
            val analysis = WavEncoder.analyzeAndEncodeWav(allSamples)

            if (!analysis.hasVoice) {
                _uiState.value = DictationUiState.Error("音声が検出されませんでした")
                scheduleIdleReset(1400L)
                return@launch
            }

            val effectiveMode = settings.resolveEffectiveEngine()
            val dictTerms = settings.parsedDictionaryTerms()
            val appCategory = if (settings.enableContextAwareness) {
                PromptBuilder.detectAppCategory(activeTargetPackage)
            } else {
                null
            }

            // Check if live preview already transcribed up to the end of actual speech!
            val canReusePreviewStt = canReuseCachedPreview(
                allSamples = allSamples,
                previewEndSample = previewEndSample,
                previewText = previewSnapshot,
                effectiveMode = effectiveMode
            )

            try {
                val result = aiEngine.processFinalDictation(
                    wavBytes = analysis.trimmedWavBytes,
                    mode = effectiveMode,
                    groqApiKey = settings.groqApiKey,
                    geminiApiKey = settings.geminiApiKey,
                    enableLlmPolish = settings.enableLlmPolish,
                    dictionaryTerms = dictTerms,
                    appCategory = appCategory,
                    customInstructions = settings.customInstructions,
                    cachedRawTranscript = if (canReusePreviewStt) previewSnapshot else null
                )

                if (PromptBuilder.isLikelyHallucination(
                        result.rawTranscript,
                        analysis.durationMs,
                        analysis.peakRms
                    )
                ) {
                    _uiState.value = DictationUiState.Error("音声が検出されませんでした")
                    scheduleIdleReset(1400L)
                    return@launch
                }

                val finalText = result.finalText.trim()
                if (finalText.isEmpty()) {
                    _uiState.value = DictationUiState.Error("音声が検出されませんでした")
                    scheduleIdleReset(1400L)
                    return@launch
                }

                val pastedDirectly = onInsertText(finalText)

                settings.addHistoryItem(
                    DictationHistoryItem(
                        id = System.currentTimeMillis(),
                        rawText = result.rawTranscript,
                        polishedText = finalText,
                        latencyMs = result.totalLatencyMs,
                        targetPackage = activeTargetPackage.orEmpty(),
                        timestampMs = System.currentTimeMillis()
                    )
                )

                _uiState.value = DictationUiState.Completed(
                    insertedText = finalText,
                    latencyMs = result.totalLatencyMs,
                    copiedToClipboardOnly = !pastedDirectly
                )
                scheduleIdleReset(1600L)
            } catch (e: Exception) {
                _uiState.value = DictationUiState.Error(e.message ?: "音声認識エラーが発生しました")
                scheduleIdleReset(2800L)
            }
        }
    }

    fun cancelPushToTalk() {
        previewJob?.cancel()
        amplitudeBridgeJob?.cancel()
        recorder.cancel()
        _uiState.value = DictationUiState.Idle
    }

    private fun startStreamingPreviewLoop(
        effectiveMode: EngineMode,
        groqKey: String,
        geminiKey: String
    ): Job {
        return scope.launch(Dispatchers.IO) {
            delay(750L) // Wait for initial phrase onset
            val dictTerms = settings.parsedDictionaryTerms()

            // Segment locking for long (>12s) continuous speech so preview chunks stay fast
            var lockedPrefix = ""
            var segmentOffsetSamples = 0
            var lastTranscribedHead = 0

            while (isActive && recorder.isRecording) {
                val totalHead = recorder.currentSampleCount()
                // Only fire preview if at least ~0.45s (7200 samples) of new audio arrived
                if (totalHead - lastTranscribedHead >= 7200) {
                    val (segmentSamples, capturedHead) = recorder.snapshotSamples(segmentOffsetSamples)
                    val analysis = WavEncoder.analyzeAndEncodeWav(segmentSamples)

                    if (analysis.hasVoice) {
                        try {
                            val partial = aiEngine.transcribePreview(
                                wavBytes = analysis.trimmedWavBytes,
                                mode = effectiveMode,
                                groqApiKey = groqKey,
                                geminiApiKey = geminiKey,
                                dictionaryTerms = dictTerms
                            )
                            if (partial.isNotBlank() &&
                                !PromptBuilder.isLikelyHallucination(
                                    partial,
                                    analysis.durationMs,
                                    analysis.peakRms
                                )
                            ) {
                                val combined = if (lockedPrefix.isBlank()) {
                                    partial
                                } else {
                                    "$lockedPrefix $partial"
                                }
                                latestPreviewText = combined
                                latestPreviewSampleEnd = capturedHead
                                lastTranscribedHead = capturedHead

                                if (recorder.isRecording) {
                                    _uiState.value = DictationUiState.Listening(
                                        livePreviewText = combined,
                                        amplitude = recorder.amplitudeFlow.value,
                                        elapsedMs = System.currentTimeMillis() - sessionStartMs
                                    )
                                }

                                // If active segment exceeds 12 seconds and tails with brief silence,
                                // lock in the segment prefix so subsequent previews remain <200ms
                                if (segmentSamples.size > WavEncoder.SAMPLE_RATE * 12) {
                                    val tailRms = WavEncoder.computeNormalizedRms(
                                        segmentSamples,
                                        segmentSamples.size - 3200,
                                        3200
                                    )
                                    if (tailRms < 0.012f) {
                                        lockedPrefix = combined
                                        segmentOffsetSamples = capturedHead
                                    }
                                }
                            }
                        } catch (_: Exception) {
                            // Ignore transient preview errors while continuing recording
                        }
                    }
                }
                // Groq Whisper Turbo handles ~1.05s intervals easily; Gemini uses slightly wider cadence
                val intervalMs = if (groqKey.isNotBlank()) 1050L else 1600L
                delay(intervalMs)
            }
        }
    }

    private fun canReuseCachedPreview(
        allSamples: ShortArray,
        previewEndSample: Int,
        previewText: String,
        effectiveMode: EngineMode
    ): Boolean {
        if (previewText.isBlank() || previewEndSample <= 0) return false
        if (effectiveMode == EngineMode.GEMINI_AUDIO_FUSION) return false

        // Only reuse if no voice frames occurred after previewEndSample
        val remaining = allSamples.size - previewEndSample
        if (remaining <= 0) return true
        if (remaining > WavEncoder.SAMPLE_RATE) return false // >1s un-transcribed tail -> run fresh STT

        val tailSlice = allSamples.copyOfRange(previewEndSample, allSamples.size)
        val tailAnalysis = WavEncoder.analyzeAndEncodeWav(tailSlice)
        return !tailAnalysis.hasVoice
    }

    private fun scheduleIdleReset(delayMs: Long) {
        autoDismissJob?.cancel()
        autoDismissJob = scope.launch(Dispatchers.Main) {
            delay(delayMs)
            if (!recorder.isRecording) {
                _uiState.value = DictationUiState.Idle
            }
        }
    }
}
