package com.aquaflow.voice.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Arrays

/**
 * Low-latency 16kHz 16-bit mono PCM recorder with in-memory growable buffer.
 * Supports non-blocking mid-recording snapshots for live streaming transcription preview.
 */
class LowLatencyAudioRecorder(
    private val scope: CoroutineScope
) {
    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null

    private val bufferLock = Any()
    private var pcmBuffer = ShortArray(WavEncoder.SAMPLE_RATE * 15) // Initial 15s capacity
    private var pcmSize = 0

    private val _amplitudeFlow = MutableStateFlow(0f)
    val amplitudeFlow: StateFlow<Float> = _amplitudeFlow.asStateFlow()

    @Volatile
    var isRecording: Boolean = false
        private set

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (isRecording) return true

        val minBufBytes = AudioRecord.getMinBufferSize(
            WavEncoder.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufBytes <= 0) return false

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                WavEncoder.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBufBytes * 2, 6400)
            )
        } catch (_: Exception) {
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }

        attachHardwareDsp(record.audioSessionId)

        synchronized(bufferLock) {
            pcmSize = 0
        }

        return try {
            record.startRecording()
            audioRecord = record
            isRecording = true

            recordingJob = scope.launch(Dispatchers.IO) {
                // 32ms chunk (512 samples @ 16kHz) -> ~31fps UI waveform updates
                val readChunk = ShortArray(512)
                while (isActive && isRecording) {
                    val readCount = record.read(readChunk, 0, readChunk.size)
                    if (readCount > 0) {
                        val rms = WavEncoder.computeNormalizedRms(readChunk, 0, readCount)
                        // Visual boost for responsive waveform display
                        _amplitudeFlow.value = (rms * 5.5f).coerceIn(0f, 1f)

                        synchronized(bufferLock) {
                            ensureCapacityLocked(pcmSize + readCount)
                            System.arraycopy(readChunk, 0, pcmBuffer, pcmSize, readCount)
                            pcmSize += readCount
                        }
                    }
                }
            }
            true
        } catch (_: Exception) {
            releaseInternal()
            false
        }
    }

    /**
     * Takes a thread-safe snapshot of recorded samples from [fromSampleIndex] to current head.
     * Used by the real-time floating preview loop while the user is still holding the button.
     */
    fun snapshotSamples(fromSampleIndex: Int = 0): Pair<ShortArray, Int> {
        synchronized(bufferLock) {
            val safeStart = fromSampleIndex.coerceIn(0, pcmSize)
            val copy = if (pcmSize > safeStart) {
                pcmBuffer.copyOfRange(safeStart, pcmSize)
            } else {
                ShortArray(0)
            }
            return copy to pcmSize
        }
    }

    fun currentSampleCount(): Int {
        synchronized(bufferLock) {
            return pcmSize
        }
    }

    /**
     * Stops recording immediately and returns all captured PCM samples.
     */
    suspend fun stopAndCollectSamples(): ShortArray {
        isRecording = false
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        recordingJob?.join()
        releaseInternal()
        _amplitudeFlow.value = 0f

        synchronized(bufferLock) {
            return if (pcmSize > 0) pcmBuffer.copyOfRange(0, pcmSize) else ShortArray(0)
        }
    }

    fun cancel() {
        isRecording = false
        recordingJob?.cancel()
        releaseInternal()
        _amplitudeFlow.value = 0f
        synchronized(bufferLock) {
            pcmSize = 0
        }
    }

    private fun ensureCapacityLocked(required: Int) {
        if (required <= pcmBuffer.size) return
        val newCap = maxOf(required, pcmBuffer.size * 2)
        pcmBuffer = Arrays.copyOf(pcmBuffer, newCap)
    }

    private fun attachHardwareDsp(sessionId: Int) {
        try {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {
        }
        try {
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseInternal() {
        try {
            noiseSuppressor?.release()
        } catch (_: Exception) {
        }
        noiseSuppressor = null

        try {
            agc?.release()
        } catch (_: Exception) {
        }
        agc = null

        try {
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
    }
}
