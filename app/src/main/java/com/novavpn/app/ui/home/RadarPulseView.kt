package com.novavpn.app.ui.home

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.min

/**
 * Lightweight, GPU-friendly custom radar & sonar pulse animation behind the Home power button.
 * Automatically pauses when detached from window to save battery.
 */
class RadarPulseView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode {
        IDLE,
        CONNECTING,
        CONNECTED,
        ERROR
    }

    private var mode: Mode = Mode.IDLE
    private var phase = 0f
    private var sweepAngle = 0f
    private var sweepShader: SweepGradient? = null
    private var glowShader: RadialGradient? = null
    private var lastW = 0
    private var lastH = 0
    private var lastAccent = 0

    private val matrix = Matrix()

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
    }

    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }

    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
        strokeCap = Paint.Cap.ROUND
    }

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2800L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            val v = it.animatedValue as Float
            phase = v
            sweepAngle = when (mode) {
                Mode.CONNECTING -> (sweepAngle + 3.6f) % 360f
                Mode.CONNECTED -> (sweepAngle + 1.4f) % 360f
                else -> (sweepAngle + 0.35f) % 360f
            }
            invalidate()
        }
    }

    fun setMode(newMode: Mode) {
        if (mode == newMode) return
        mode = newMode
        lastAccent = 0
        rebuildShaders(width, height)
        if (newMode == Mode.CONNECTING) {
            if (isAttachedToWindow && !animator.isRunning) {
                animator.start()
            }
        } else {
            // Stop radar animation completely once Connected / Idle / Error (calm, crisp, saves battery)
            animator.cancel()
        }
        invalidate()
    }

    private fun accentColor(): Int = when (mode) {
        Mode.CONNECTED -> 0xD8FA00
        Mode.CONNECTING -> 0xF59E0B
        Mode.ERROR -> 0xF43F5E
        Mode.IDLE -> 0xD8FA00
    }

    private fun rebuildShaders(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val rgb = accentColor()
        if (w == lastW && h == lastH && rgb == lastAccent) return
        lastW = w
        lastH = h
        lastAccent = rgb

        val cx = w / 2f
        val cy = h / 2f
        val maxR = min(cx, cy)

        val sweepAlpha = when (mode) {
            Mode.CONNECTED -> 0x4D
            Mode.CONNECTING -> 0x55
            else -> 0x00
        }
        sweepShader = SweepGradient(
            cx,
            cy,
            intArrayOf(
                0x00000000,
                0x00000000,
                ((sweepAlpha / 3) shl 24) or rgb,
                (sweepAlpha shl 24) or rgb,
                0x00000000
            ),
            floatArrayOf(0f, 0.72f, 0.88f, 0.99f, 1f)
        )
        sweepPaint.shader = sweepShader

        val glowAlpha = when (mode) {
            Mode.CONNECTED -> 0x40
            Mode.CONNECTING -> 0x2E
            Mode.ERROR -> 0x33
            Mode.IDLE -> 0x1F
        }
        glowShader = RadialGradient(
            cx,
            cy,
            maxR,
            intArrayOf((glowAlpha shl 24) or rgb, 0x00141519),
            floatArrayOf(0.25f, 1f),
            Shader.TileMode.CLAMP
        )
        glowPaint.shader = glowShader
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaders(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(cx, cy) - dp(4f)
        val innerR = maxR * 0.46f
        val rgb = accentColor()

        // Ambient radial glow
        glowPaint.shader?.let { canvas.drawCircle(cx, cy, maxR, glowPaint) }

        // Static subtle concentric guide rings
        ringPaint.color = if (mode == Mode.CONNECTED) rgb or 0x24000000 else 0x1FFFFFFF
        canvas.drawCircle(cx, cy, maxR * 0.64f, ringPaint)
        canvas.drawCircle(cx, cy, maxR * 0.82f, ringPaint)
        canvas.drawCircle(cx, cy, maxR * 0.99f, ringPaint)

        // Subtle radar compass ticks on outer ring
        tickPaint.color = if (mode == Mode.CONNECTED) rgb or 0x40000000 else 0x26FFFFFF
        for (i in 0 until 24) {
            val angle = Math.toRadians((i * 15).toDouble())
            val len = if (i % 6 == 0) dp(6f) else dp(3f)
            val r1 = maxR - len
            val r2 = maxR
            val cos = Math.cos(angle).toFloat()
            val sin = Math.sin(angle).toFloat()
            canvas.drawLine(cx + r1 * cos, cy + r1 * sin, cx + r2 * cos, cy + r2 * sin, tickPaint)
        }

        // Rotating radar sweep cone & expanding waves ONLY while Connecting
        if (mode == Mode.CONNECTING) {
            sweepShader?.let { shader ->
                matrix.setRotate(sweepAngle, cx, cy)
                shader.setLocalMatrix(matrix)
                canvas.drawCircle(cx, cy, maxR, sweepPaint)
            }

            // 2 staggered expanding sonar rings while connecting
            val waveCount = 2
            for (i in 0 until waveCount) {
                val p = (phase + i.toFloat() / waveCount) % 1f
                val r = innerR + (maxR - innerR) * p
                val alpha = ((1f - p) * (1f - p) * 165f).toInt().coerceIn(0, 255)
                pulsePaint.color = (alpha shl 24) or rgb
                pulsePaint.strokeWidth = dp(2.2f - 1.2f * p)
                canvas.drawCircle(cx, cy, r, pulsePaint)
            }
        } else if (mode == Mode.CONNECTED) {
            // Calm static electric-lime halo ring once connected (radar stopped)
            pulsePaint.color = (0x55 shl 24) or rgb
            pulsePaint.strokeWidth = dp(2f)
            canvas.drawCircle(cx, cy, innerR + dp(4f), pulsePaint)
        } else {
            // Subtle static ring when idle/error
            pulsePaint.color = (0x26 shl 24) or rgb
            pulsePaint.strokeWidth = dp(1.4f)
            canvas.drawCircle(cx, cy, innerR + dp(2f), pulsePaint)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (mode == Mode.CONNECTING && !animator.isRunning) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
}
