package com.aquaflow.voice.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.aquaflow.voice.ai.DictationUiState
import kotlin.math.abs
import kotlin.math.sin

/**
 * Renders the Aqua Voice-style non-focus-stealing floating preview bar (TYPE_ACCESSIBILITY_OVERLAY)
 * plus an optional draggable on-screen Push-to-Talk floating mic button.
 */
class FloatingOverlayController(
    private val context: Context,
    private val onTouchPushToTalkStart: () -> Unit,
    private val onTouchPushToTalkRelease: () -> Unit
) {
    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var previewBarContainer: LinearLayout? = null
    private var waveformView: AquaWaveformView? = null
    private var statusBadgeView: TextView? = null
    private var transcriptTextView: TextView? = null
    private var barBackground: GradientDrawable? = null
    private var isPreviewBarAttached = false

    private var micPillView: TextView? = null
    private var micPillParams: WindowManager.LayoutParams? = null
    private var isMicPillAttached = false

    fun renderState(state: DictationUiState) {
        when (state) {
            is DictationUiState.Idle -> {
                hidePreviewBar()
            }

            is DictationUiState.Listening -> {
                ensurePreviewBarAttached()
                barBackground?.setStroke(dp(1.6f), Color.parseColor("#00E5FF"))
                waveformView?.apply {
                    visibility = View.VISIBLE
                    updateAmplitude(state.amplitude)
                }
                val sec = "%.1fs".format(state.elapsedMs / 1000f)
                statusBadgeView?.apply {
                    text = "REC $sec"
                    setTextColor(Color.parseColor("#00E5FF"))
                }
                transcriptTextView?.apply {
                    if (state.livePreviewText.isBlank()) {
                        text = "話してください…"
                        setTextColor(Color.parseColor("#94A3B8"))
                    } else {
                        text = state.livePreviewText
                        setTextColor(Color.parseColor("#F8FAFC"))
                    }
                }
            }

            is DictationUiState.Refining -> {
                ensurePreviewBarAttached()
                barBackground?.setStroke(dp(1.6f), Color.parseColor("#A855F7"))
                waveformView?.apply {
                    visibility = View.VISIBLE
                    updateAmplitude(0.35f, isRefining = true)
                }
                statusBadgeView?.apply {
                    text = "AI整形中…"
                    setTextColor(Color.parseColor("#C084FC"))
                }
                transcriptTextView?.apply {
                    text = state.previewText.ifBlank { "音声を解析・整形しています…" }
                    setTextColor(Color.parseColor("#E2E8F0"))
                }
            }

            is DictationUiState.Completed -> {
                ensurePreviewBarAttached()
                barBackground?.setStroke(dp(1.6f), Color.parseColor("#10B981"))
                waveformView?.visibility = View.GONE
                val sec = "%.2fs".format(state.latencyMs / 1000f)
                statusBadgeView?.apply {
                    text = if (state.copiedToClipboardOnly) "✓ コピー ($sec)" else "✓ 入力完了 ($sec)"
                    setTextColor(Color.parseColor("#34D399"))
                }
                transcriptTextView?.apply {
                    text = state.insertedText
                    setTextColor(Color.parseColor("#F8FAFC"))
                }
            }

            is DictationUiState.Error -> {
                ensurePreviewBarAttached()
                barBackground?.setStroke(dp(1.6f), Color.parseColor("#EF4444"))
                waveformView?.visibility = View.GONE
                statusBadgeView?.apply {
                    text = "!"
                    setTextColor(Color.parseColor("#F87171"))
                }
                transcriptTextView?.apply {
                    text = state.message
                    setTextColor(Color.parseColor("#FCA5A5"))
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun setFloatingMicPillEnabled(enabled: Boolean) {
        if (enabled) {
            if (isMicPillAttached) return
            val pillBg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E60B132B"))
                setStroke(dp(2f), Color.parseColor("#00E5FF"))
            }
            val pill = TextView(context).apply {
                text = "🎙"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                gravity = Gravity.CENTER
                background = pillBg
                elevation = dp(8f).toFloat()
            }

            val params = WindowManager.LayoutParams(
                dp(52f),
                dp(52f),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                x = dp(12f)
                y = dp(40f)
            }

            var downRawX = 0f
            var downRawY = 0f
            var startX = 0
            var startY = 0
            var isDragging = false
            var pttActive = false

            pill.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        startX = params.x
                        startY = params.y
                        isDragging = false
                        pttActive = true
                        pillBg.setColor(Color.parseColor("#FF0284C7"))
                        onTouchPushToTalkStart()
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (!isDragging && (abs(dx) > dp(14f) || abs(dy) > dp(14f))) {
                            isDragging = true
                        }
                        if (isDragging) {
                            // Gravity.END reverses X direction
                            params.x = (startX - dx.toInt()).coerceAtLeast(0)
                            params.y = startY + dy.toInt()
                            try {
                                windowManager.updateViewLayout(pill, params)
                            } catch (_: Exception) {
                            }
                        }
                        true
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        pillBg.setColor(Color.parseColor("#E60B132B"))
                        if (pttActive) {
                            pttActive = false
                            onTouchPushToTalkRelease()
                        }
                        true
                    }

                    else -> false
                }
            }

            try {
                windowManager.addView(pill, params)
                micPillView = pill
                micPillParams = params
                isMicPillAttached = true
            } catch (_: Exception) {
            }
        } else {
            if (!isMicPillAttached) return
            try {
                micPillView?.let { windowManager.removeView(it) }
            } catch (_: Exception) {
            }
            micPillView = null
            micPillParams = null
            isMicPillAttached = false
        }
    }

    fun destroyAll() {
        hidePreviewBar()
        setFloatingMicPillEnabled(false)
    }

    private fun ensurePreviewBarAttached() {
        if (isPreviewBarAttached && previewBarContainer != null) return

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24f).toFloat()
            setColor(Color.parseColor("#F2091122"))
            setStroke(dp(1.6f), Color.parseColor("#00E5FF"))
        }
        barBackground = bg

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(dp(16f), dp(10f), dp(16f), dp(12f))
            elevation = dp(10f).toFloat()
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val wave = AquaWaveformView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(36f), dp(18f)).apply {
                marginEnd = dp(8f)
            }
        }
        waveformView = wave

        val badge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#00E5FF"))
            text = "REC"
        }
        statusBadgeView = badge

        val brandTag = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            gravity = Gravity.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(Color.parseColor("#64748B"))
            text = "AquaFlow"
        }

        headerRow.addView(wave)
        headerRow.addView(badge)
        headerRow.addView(brandTag)

        val transcript = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4f)
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(Color.parseColor("#F8FAFC"))
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.START
            text = "話してください…"
        }
        transcriptTextView = transcript

        container.addView(headerRow)
        container.addView(transcript)

        val displayMetrics = context.resources.displayMetrics
        val barWidth = (displayMetrics.widthPixels * 0.88f).toInt().coerceAtMost(dp(420f))

        val params = WindowManager.LayoutParams(
            barWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            // Position near top-center so it never collides with bottom soft keyboard!
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(58f)
        }

        try {
            windowManager.addView(container, params)
            previewBarContainer = container
            isPreviewBarAttached = true
        } catch (_: Exception) {
        }
    }

    private fun hidePreviewBar() {
        if (!isPreviewBarAttached) return
        try {
            previewBarContainer?.let { windowManager.removeView(it) }
        } catch (_: Exception) {
        }
        previewBarContainer = null
        waveformView = null
        statusBadgeView = null
        transcriptTextView = null
        isPreviewBarAttached = false
    }

    private fun dp(value: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ).toInt()
    }
}

/**
 * Lightweight 60fps 5-bar animated voice equalizer pill view.
 */
private class AquaWaveformView(context: Context) : View(context) {
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private var targetAmp = 0.1f
    private var phase = 0f
    private var refiningMode = false

    fun updateAmplitude(amplitude: Float, isRefining: Boolean = false) {
        targetAmp = amplitude.coerceIn(0.08f, 1f)
        refiningMode = isRefining
        barPaint.color = if (isRefining) {
            Color.parseColor("#C084FC")
        } else {
            Color.parseColor("#00E5FF")
        }
        phase += 0.55f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val barCount = 5
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val spacing = w / (barCount * 2f)
        val barWidth = spacing * 1.15f
        val corner = barWidth / 2f

        for (i in 0 until barCount) {
            val waveOffset = (sin(phase + i * 1.1).toFloat() * 0.5f + 0.5f)
            val centerWeight = if (i == 2) 1.0f else if (i == 1 || i == 3) 0.8f else 0.55f
            val ratio = (0.22f + targetAmp * centerWeight * (0.45f + 0.55f * waveOffset))
                .coerceIn(0.2f, 1f)

            val barHeight = h * ratio
            val left = i * (barWidth + spacing * 0.8f) + spacing * 0.3f
            val top = (h - barHeight) / 2f
            rect.set(left, top, left + barWidth, top + barHeight)
            canvas.drawRoundRect(rect, corner, corner, barPaint)
        }

        if (refiningMode) {
            phase += 0.25f
            postInvalidateDelayed(32L)
        }
    }
}
