package com.aquaflow.voice.service

import android.view.KeyEvent
import com.aquaflow.voice.config.TriggerKeyMode

/**
 * Pure Kotlin state machine for hardware Volume-key Push-to-Talk.
 * - Short tap (< holdThresholdMs): replays native volume step so normal volume control works 100%.
 * - Hold (>= holdThresholdMs): triggers Push-to-Talk start, and key release triggers dictation finish.
 */
class VolumeHoldDetector(
    private val scheduleHoldTimer: (delayMs: Long, callback: () -> Unit) -> Unit,
    private val cancelHoldTimer: () -> Unit,
    private val onShortTapReplayVolume: (keyCode: Int) -> Unit,
    private val onHoldStart: () -> Unit,
    private val onHoldRelease: () -> Unit
) {
    private var activeKeyCode: Int = KeyEvent.KEYCODE_UNKNOWN
    private var isKeyDown: Boolean = false
    private var holdTriggered: Boolean = false

    fun onKeyEvent(
        keyCode: Int,
        action: Int,
        triggerMode: TriggerKeyMode,
        holdThresholdMs: Long,
        onlyWhenInputFocused: Boolean,
        isInputFocused: Boolean
    ): Boolean {
        val targetKey = when (triggerMode) {
            TriggerKeyMode.VOLUME_DOWN_HOLD -> KeyEvent.KEYCODE_VOLUME_DOWN
            TriggerKeyMode.VOLUME_UP_HOLD -> KeyEvent.KEYCODE_VOLUME_UP
        }
        if (keyCode != targetKey) return false

        when (action) {
            KeyEvent.ACTION_DOWN -> {
                if (isKeyDown) {
                    // Consume repeated ACTION_DOWN while holding
                    return true
                }
                if (onlyWhenInputFocused && !isInputFocused) {
                    // Let Android handle volume natively when no editable input is focused
                    return false
                }

                isKeyDown = true
                activeKeyCode = keyCode
                holdTriggered = false

                scheduleHoldTimer(holdThresholdMs) {
                    if (isKeyDown && !holdTriggered) {
                        holdTriggered = true
                        onHoldStart()
                    }
                }
                return true
            }

            KeyEvent.ACTION_UP -> {
                if (!isKeyDown || keyCode != activeKeyCode) {
                    return false
                }
                isKeyDown = false
                activeKeyCode = KeyEvent.KEYCODE_UNKNOWN
                cancelHoldTimer()

                if (holdTriggered) {
                    holdTriggered = false
                    onHoldRelease()
                } else {
                    // User tapped briefly -> adjust volume normally!
                    onShortTapReplayVolume(keyCode)
                }
                return true
            }

            else -> return false
        }
    }

    fun reset() {
        cancelHoldTimer()
        isKeyDown = false
        holdTriggered = false
        activeKeyCode = KeyEvent.KEYCODE_UNKNOWN
    }
}
