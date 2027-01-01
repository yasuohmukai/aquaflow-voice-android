package com.aquaflow.voice.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.aquaflow.voice.ai.StreamingDictationSession
import com.aquaflow.voice.config.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AquaVoiceAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var holdRunnable: Runnable? = null

    private lateinit var settings: AppSettings
    private lateinit var textInjector: CursorTextInjector
    private lateinit var overlayController: FloatingOverlayController
    private lateinit var dictationSession: StreamingDictationSession
    private lateinit var volumeHoldDetector: VolumeHoldDetector
    private lateinit var audioManager: AudioManager

    override fun onServiceConnected() {
        super.onServiceConnected()
        settings = AppSettings.getInstance(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        textInjector = CursorTextInjector(this)
        dictationSession = StreamingDictationSession(
            scope = serviceScope,
            settings = settings
        )

        overlayController = FloatingOverlayController(
            context = this,
            onTouchPushToTalkStart = { handlePushToTalkStart() },
            onTouchPushToTalkRelease = { handlePushToTalkRelease() }
        )

        volumeHoldDetector = VolumeHoldDetector(
            scheduleHoldTimer = { delayMs, callback ->
                cancelPendingTimer()
                val r = Runnable { callback() }
                holdRunnable = r
                mainHandler.postDelayed(r, delayMs)
            },
            cancelHoldTimer = { cancelPendingTimer() },
            onShortTapReplayVolume = { keyCode -> replayShortTapVolume(keyCode) },
            onHoldStart = { handlePushToTalkStart() },
            onHoldRelease = { handlePushToTalkRelease() }
        )

        serviceScope.launch {
            dictationSession.uiState.collect { state ->
                overlayController.renderState(state)
            }
        }

        overlayController.setFloatingMicPillEnabled(settings.showFloatingMicPill)
        activeInstance = this
        _isRunningFlow.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Sync floating mic pill visibility if changed in settings
        if (::overlayController.isInitialized && ::settings.isInitialized) {
            overlayController.setFloatingMicPillEnabled(settings.showFloatingMicPill)
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (!::volumeHoldDetector.isInitialized) return false
        return volumeHoldDetector.onKeyEvent(
            keyCode = event.keyCode,
            action = event.action,
            triggerMode = settings.triggerKeyMode,
            holdThresholdMs = settings.holdThresholdMs,
            onlyWhenInputFocused = settings.onlyWhenInputFocused,
            isInputFocused = textInjector.hasFocusedEditableNode()
        )
    }

    override fun onInterrupt() {
        if (::dictationSession.isInitialized) {
            dictationSession.cancelPushToTalk()
        }
    }

    override fun onDestroy() {
        cancelPendingTimer()
        if (::dictationSession.isInitialized) {
            dictationSession.cancelPushToTalk()
        }
        if (::overlayController.isInitialized) {
            overlayController.destroyAll()
        }
        serviceScope.cancel()
        if (activeInstance === this) {
            activeInstance = null
        }
        _isRunningFlow.value = false
        super.onDestroy()
    }

    fun refreshFloatingPillSetting() {
        if (::overlayController.isInitialized && ::settings.isInitialized) {
            overlayController.setFloatingMicPillEnabled(settings.showFloatingMicPill)
        }
    }

    private fun handlePushToTalkStart() {
        triggerHapticTick(durationMs = 24L, amplitude = 175)
        val pkg = textInjector.detectActivePackageName()
        dictationSession.startPushToTalk(targetPackageName = pkg)
    }

    private fun handlePushToTalkRelease() {
        triggerHapticTick(durationMs = 16L, amplitude = 120)
        dictationSession.finishPushToTalk { polishedText ->
            textInjector.insertTextAtCursor(polishedText)
        }
    }

    private fun replayShortTapVolume(keyCode: Int) {
        val direction = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            AudioManager.ADJUST_RAISE
        } else {
            AudioManager.ADJUST_LOWER
        }
        try {
            audioManager.adjustSuggestedStreamVolume(
                direction,
                AudioManager.USE_DEFAULT_STREAM_TYPE,
                AudioManager.FLAG_SHOW_UI
            )
        } catch (_: Exception) {
        }
    }

    private fun cancelPendingTimer() {
        holdRunnable?.let { mainHandler.removeCallbacks(it) }
        holdRunnable = null
    }

    private fun triggerHapticTick(durationMs: Long, amplitude: Int) {
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator?.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
        } catch (_: Exception) {
        }
    }

    companion object {
        @Volatile
        var activeInstance: AquaVoiceAccessibilityService? = null
            private set

        private val _isRunningFlow = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()
    }
}
