package com.aquaflow.voice

import android.view.KeyEvent
import com.aquaflow.voice.ai.AppCategory
import com.aquaflow.voice.ai.PromptBuilder
import com.aquaflow.voice.ai.VoiceAiEngine
import com.aquaflow.voice.audio.WavEncoder
import com.aquaflow.voice.config.TriggerKeyMode
import com.aquaflow.voice.service.VolumeHoldDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

class AquaFlowCoreTest {

    @Test
    fun wavEncoder_rejectsSilence_andTrimsSurroundingDeadAir() {
        // 1. Pure silence (1 second @ 16kHz) -> hasVoice must be false
        val silent = ShortArray(16000) { 0 }
        val silentResult = WavEncoder.analyzeAndEncodeWav(silent)
        assertFalse(silentResult.hasVoice)
        assertEquals(0, silentResult.trimmedWavBytes.size)

        // 2. 1s silence + 0.5s 440Hz tone + 1s silence (2.5s total = 40,000 samples)
        val mixed = ShortArray(40000)
        for (i in 16000 until 24000) {
            val t = i.toDouble() / WavEncoder.SAMPLE_RATE
            mixed[i] = (sin(2.0 * Math.PI * 440.0 * t) * 12000).toInt().toShort()
        }
        val speechResult = WavEncoder.analyzeAndEncodeWav(mixed)
        assertTrue(speechResult.hasVoice)

        // Trimmed duration should be ~0.5s + 2*0.16s padding (~0.82s), much shorter than 2.5s!
        assertTrue("Expected trimmed duration < 1100ms but got ${speechResult.durationMs}", speechResult.durationMs in 500L..1100L)

        // Verify RIFF WAVE header
        val wav = speechResult.trimmedWavBytes
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals("fmt ", String(wav, 12, 4))
        assertEquals("data", String(wav, 36, 4))

        val headerBuf = ByteBuffer.wrap(wav, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(16000, headerBuf.getInt(24)) // Sample rate
        assertEquals(wav.size - 44, headerBuf.getInt(40)) // PCM payload byte length
    }

    @Test
    fun volumeHoldDetector_distinguishesShortTapFromPushToTalkHold() {
        var scheduledCallback: (() -> Unit)? = null
        var replayedKey: Int? = null
        var holdStarted = 0
        var holdReleased = 0

        val detector = VolumeHoldDetector(
            scheduleHoldTimer = { _, cb -> scheduledCallback = cb },
            cancelHoldTimer = { scheduledCallback = null },
            onShortTapReplayVolume = { key -> replayedKey = key },
            onHoldStart = { holdStarted++ },
            onHoldRelease = { holdReleased++ }
        )

        // Case 1: Short tap (ACTION_DOWN followed by ACTION_UP before timer fires)
        assertTrue(
            detector.onKeyEvent(
                keyCode = KeyEvent.KEYCODE_VOLUME_DOWN,
                action = KeyEvent.ACTION_DOWN,
                triggerMode = TriggerKeyMode.VOLUME_DOWN_HOLD,
                holdThresholdMs = 220L,
                onlyWhenInputFocused = false,
                isInputFocused = false
            )
        )
        assertTrue(
            detector.onKeyEvent(
                keyCode = KeyEvent.KEYCODE_VOLUME_DOWN,
                action = KeyEvent.ACTION_UP,
                triggerMode = TriggerKeyMode.VOLUME_DOWN_HOLD,
                holdThresholdMs = 220L,
                onlyWhenInputFocused = false,
                isInputFocused = false
            )
        )
        assertEquals(KeyEvent.KEYCODE_VOLUME_DOWN, replayedKey)
        assertEquals(0, holdStarted)
        assertEquals(0, holdReleased)

        // Case 2: Long hold (Timer elapses -> Push-to-Talk starts -> ACTION_UP finishes)
        replayedKey = null
        detector.onKeyEvent(
            keyCode = KeyEvent.KEYCODE_VOLUME_DOWN,
            action = KeyEvent.ACTION_DOWN,
            triggerMode = TriggerKeyMode.VOLUME_DOWN_HOLD,
            holdThresholdMs = 220L,
            onlyWhenInputFocused = false,
            isInputFocused = true
        )
        scheduledCallback?.invoke()
        assertEquals(1, holdStarted)

        detector.onKeyEvent(
            keyCode = KeyEvent.KEYCODE_VOLUME_DOWN,
            action = KeyEvent.ACTION_UP,
            triggerMode = TriggerKeyMode.VOLUME_DOWN_HOLD,
            holdThresholdMs = 220L,
            onlyWhenInputFocused = false,
            isInputFocused = true
        )
        assertEquals(1, holdReleased)
        assertEquals(null, replayedKey)

        // Case 3: onlyWhenInputFocused = true when no input focused -> passes through to OS (returns false)
        assertFalse(
            detector.onKeyEvent(
                keyCode = KeyEvent.KEYCODE_VOLUME_DOWN,
                action = KeyEvent.ACTION_DOWN,
                triggerMode = TriggerKeyMode.VOLUME_DOWN_HOLD,
                holdThresholdMs = 220L,
                onlyWhenInputFocused = true,
                isInputFocused = false
            )
        )
    }

    @Test
    fun promptBuilder_detectsContext_filtersHallucinations_andParsesGemini() {
        assertEquals(AppCategory.CHAT, PromptBuilder.detectAppCategory("com.Slack"))
        assertEquals(AppCategory.CHAT, PromptBuilder.detectAppCategory("jp.naver.line.android"))
        assertEquals(AppCategory.EMAIL, PromptBuilder.detectAppCategory("com.google.android.gm"))
        assertEquals(AppCategory.NOTES_DOCS, PromptBuilder.detectAppCategory("notion.id"))
        assertEquals(AppCategory.CODE_AI, PromptBuilder.detectAppCategory("com.github.android"))

        // Whisper YouTube subtitle hallucination on brief audio is caught
        assertTrue(
            PromptBuilder.isLikelyHallucination(
                transcript = "ご視聴ありがとうございました。",
                durationMs = 1200L,
                peakRms = 0.02f
            )
        )
        // Normal speech is kept
        assertFalse(
            PromptBuilder.isLikelyHallucination(
                transcript = "明日の15時にミーティングをお願いします。",
                durationMs = 2100L,
                peakRms = 0.14f
            )
        )

        // Gemini response parser skips thought parts and concatenates text parts
        val engine = VoiceAiEngine()
        val geminiJson = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {"text": "internal reasoning", "thought": true},
                      {"text": "明日の15時からミーティングをお願いします。"}
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        assertEquals(
            "明日の15時からミーティングをお願いします。",
            engine.parseGeminiTextResponse(geminiJson)
        )
    }
}
