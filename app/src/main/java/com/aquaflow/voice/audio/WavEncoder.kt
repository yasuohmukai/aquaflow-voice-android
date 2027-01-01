package com.aquaflow.voice.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

data class AudioAnalysis(
    val hasVoice: Boolean,
    val trimmedWavBytes: ByteArray,
    val durationMs: Long,
    val peakRms: Float
)

object WavEncoder {
    const val SAMPLE_RATE = 16000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16

    // Frame size: 20ms = 320 samples at 16kHz
    private const val FRAME_SAMPLES = 320
    private const val VOICE_RMS_THRESHOLD = 0.014f
    private const val MIN_VOICE_FRAMES = 5 // >= 100ms of actual speech

    /**
     * Analyzes 16-bit PCM mono audio, trims leading/trailing dead silence to minimize upload payload
     * and eliminate Whisper silence hallucinations ("ご視聴ありがとうございました" etc.), and wraps in RIFF WAV.
     */
    fun analyzeAndEncodeWav(pcmSamples: ShortArray, sampleRate: Int = SAMPLE_RATE): AudioAnalysis {
        if (pcmSamples.isEmpty()) {
            return AudioAnalysis(
                hasVoice = false,
                trimmedWavBytes = ByteArray(0),
                durationMs = 0L,
                peakRms = 0f
            )
        }

        val totalFrames = pcmSamples.size / FRAME_SAMPLES
        if (totalFrames == 0) {
            val rms = computeNormalizedRms(pcmSamples, 0, pcmSamples.size)
            val hasVoice = rms >= VOICE_RMS_THRESHOLD && pcmSamples.size >= sampleRate / 10
            return AudioAnalysis(
                hasVoice = hasVoice,
                trimmedWavBytes = if (hasVoice) encodePcmToWav(pcmSamples, sampleRate) else ByteArray(0),
                durationMs = (pcmSamples.size * 1000L) / sampleRate,
                peakRms = rms
            )
        }

        var firstVoiceFrame = -1
        var lastVoiceFrame = -1
        var voiceFrameCount = 0
        var peakRms = 0f

        for (frameIdx in 0 until totalFrames) {
            val offset = frameIdx * FRAME_SAMPLES
            val rms = computeNormalizedRms(pcmSamples, offset, FRAME_SAMPLES)
            if (rms > peakRms) peakRms = rms
            if (rms >= VOICE_RMS_THRESHOLD) {
                voiceFrameCount++
                if (firstVoiceFrame == -1) firstVoiceFrame = frameIdx
                lastVoiceFrame = frameIdx
            }
        }

        if (voiceFrameCount < MIN_VOICE_FRAMES || firstVoiceFrame == -1) {
            return AudioAnalysis(
                hasVoice = false,
                trimmedWavBytes = ByteArray(0),
                durationMs = (pcmSamples.size * 1000L) / sampleRate,
                peakRms = peakRms
            )
        }

        // Keep 160ms (8 frames) padding around speech for natural consonant onset/offset
        val padFrames = 8
        val startSample = ((firstVoiceFrame - padFrames).coerceAtLeast(0)) * FRAME_SAMPLES
        val endSample = (((lastVoiceFrame + padFrames + 1) * FRAME_SAMPLES)).coerceAtMost(pcmSamples.size)
        val trimmed = pcmSamples.copyOfRange(startSample, endSample)

        return AudioAnalysis(
            hasVoice = true,
            trimmedWavBytes = encodePcmToWav(trimmed, sampleRate),
            durationMs = (trimmed.size * 1000L) / sampleRate,
            peakRms = peakRms
        )
    }

    fun encodePcmToWav(pcmSamples: ShortArray, sampleRate: Int = SAMPLE_RATE): ByteArray {
        val pcmByteSize = pcmSamples.size * 2
        val totalDataLen = pcmByteSize + 36
        val byteRate = sampleRate * CHANNELS * (BITS_PER_SAMPLE / 8)
        val blockAlign = (CHANNELS * (BITS_PER_SAMPLE / 8)).toShort()

        val buffer = ByteBuffer.allocate(44 + pcmByteSize).order(ByteOrder.LITTLE_ENDIAN)
        // RIFF header
        buffer.put('R'.code.toByte())
        buffer.put('I'.code.toByte())
        buffer.put('F'.code.toByte())
        buffer.put('F'.code.toByte())
        buffer.putInt(totalDataLen)
        buffer.put('W'.code.toByte())
        buffer.put('A'.code.toByte())
        buffer.put('V'.code.toByte())
        buffer.put('E'.code.toByte())
        // fmt subchunk
        buffer.put('f'.code.toByte())
        buffer.put('m'.code.toByte())
        buffer.put('t'.code.toByte())
        buffer.put(' '.code.toByte())
        buffer.putInt(16) // PCM subchunk size
        buffer.putShort(1) // AudioFormat = 1 (PCM)
        buffer.putShort(CHANNELS.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(byteRate)
        buffer.putShort(blockAlign)
        buffer.putShort(BITS_PER_SAMPLE.toShort())
        // data subchunk
        buffer.put('d'.code.toByte())
        buffer.put('a'.code.toByte())
        buffer.put('t'.code.toByte())
        buffer.put('a'.code.toByte())
        buffer.putInt(pcmByteSize)

        for (sample in pcmSamples) {
            buffer.putShort(sample)
        }
        return buffer.array()
    }

    fun computeNormalizedRms(samples: ShortArray, offset: Int, length: Int): Float {
        if (length <= 0 || offset < 0 || offset + length > samples.size) return 0f
        var sumSq = 0.0
        for (i in offset until (offset + length)) {
            val norm = samples[i] / 32768.0
            sumSq += norm * norm
        }
        return sqrt(sumSq / length).toFloat().coerceIn(0f, 1f)
    }
}
