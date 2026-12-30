package com.parsiptv.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

class RadioBeatVisualizerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val barCount = 28
    private val heights = FloatArray(barCount) { 0.1f }
    private val barRect = RectF()
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rng = Random(System.currentTimeMillis())

    private var phase = 0.0
    private var playing = false
    private var running = false
    private var boostLevel = 0
    private var lastFrameMs = 0L

    var onBeatPulse: ((Float) -> Unit)? = null

    fun setPlayingState(isPlaying: Boolean) {
        playing = isPlaying
        if (isPlaying && !running) {
            start()
        }
    }

    fun setBoostLevel(level: Int) {
        boostLevel = level.coerceIn(0, 3)
    }

    fun start() {
        if (running) return
        running = true
        lastFrameMs = System.currentTimeMillis()
        postInvalidateOnAnimation()
    }

    fun stop() {
        running = false
        playing = false
        heights.fill(0.1f)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h > 0) {
            barPaint.shader = LinearGradient(
                0f, h.toFloat(), 0f, 0f,
                intArrayOf(
                    Color.parseColor("#38BDF8"), // Sky Cyan
                    Color.parseColor("#8B5CF6"), // Violet
                    Color.parseColor("#EC4899")  // Pink Peak
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = System.currentTimeMillis()
        val dt = ((now - lastFrameMs).coerceIn(16L, 80L)) / 1000.0
        lastFrameMs = now

        var kickPulse = 0.0
        if (playing) {
            phase += dt * 5.8
            val boostEnergy = 1.0 + boostLevel * 0.09
            kickPulse = ((sin(phase * 1.45) + 1.0) * 0.5).pow(2.2)
            val mid = (barCount - 1) / 2.0

            for (i in 0 until barCount) {
                val distNorm = abs(i - mid) / mid
                val bellEnvelope = 1.0 - 0.58 * distNorm * distNorm
                val wave1 = (sin(phase * 1.3 + i * 0.42) + 1.0) * 0.5
                val wave2 = (cos(phase * 2.1 - i * 0.65) + 1.0) * 0.5
                val jitter = rng.nextDouble() * 0.34

                val level = (0.38 * wave1 + 0.27 * wave2 + 0.35 * kickPulse * (1.0 - 0.4 * distNorm) + jitter) *
                    bellEnvelope * boostEnergy
                val target = level.coerceIn(0.10, 0.98).toFloat()
                val alpha = if (target > heights[i]) 0.52f else 0.24f
                heights[i] += (target - heights[i]) * alpha
            }
            onBeatPulse?.invoke((0.78 + 0.22 * kickPulse).toFloat())
        } else {
            for (i in 0 until barCount) {
                heights[i] += (0.10f - heights[i]) * 0.22f
            }
            onBeatPulse?.invoke(0.75f)
        }

        val gap = w / (barCount * 2.35f)
        val barWidth = (w - gap * (barCount + 1)) / barCount
        val radius = barWidth * 0.5f

        for (i in 0 until barCount) {
            val left = gap + i * (barWidth + gap)
            val barH = (heights[i] * h).coerceAtLeast(barWidth)
            barRect.set(left, h - barH, left + barWidth, h)
            canvas.drawRoundRect(barRect, radius, radius, barPaint)
        }

        if (running) {
            postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }
}
