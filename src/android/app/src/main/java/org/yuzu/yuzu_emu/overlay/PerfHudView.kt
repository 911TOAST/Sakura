// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.google.android.material.color.MaterialColors
import org.yuzu.yuzu_emu.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * In-game frame-health panel: one themed card that carries the numbers a player actually tunes
 * against, and the frame-time trace behind them.
 *
 * Layout is measured, not animated, and every draw path is allocation-free, because this view
 * sits on top of a running game: a HUD that re-lays-out or allocates on every poll costs the
 * frames it is supposed to measure. The only per-frame work is the eased FPS counter, which
 * drives itself with `postInvalidateOnAnimation` and stops the moment it converges.
 *
 * Compact mode (tap to toggle) drops the chart and leaves the header row, so the panel can sit
 * over a game without covering it.
 */
class PerfHudView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    companion object {
        /** Expanded height in dp; the emulation fragment stacks the text row underneath it. */
        const val EXPANDED_HEIGHT_DP = 128

        const val COMPACT_HEIGHT_DP = 58
        private const val WIDTH_DP = 208
        private const val SAMPLES = 180

        private const val BUDGET_60 = 16.667f
        private const val BUDGET_33 = 33.333f

        /** A frame this much slower than the session average is counted as a jank frame. */
        private const val JANK_FACTOR = 1.35f
    }

    private val samples = FloatArray(SAMPLES)
    private var sampleCount = 0
    private var peakMs = BUDGET_60 * 2f
    private var budgetMs = BUDGET_60

    private var fpsTarget = 0f
    private var fpsShown = 0f
    private var frametimeMs = 0f
    private var lowMs = 0f
    private var jankRatio = 0f
    private var meanMs = 0f

    /** Whether the card paints its own scrim. Text over a bright game is unreadable without one. */
    var showPanel: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var isExpanded: Boolean = true
        private set

    /** Called after the user taps the card to toggle compact/expanded mode. */
    var onModeChanged: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    // scaledDensity is deprecated; derive the text scale from the font scale instead so the
    // HUD text tracks the user's accessibility setting without the deprecated accessor.
    private val scaledDensity = density * resources.configuration.fontScale

    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(158, 0, 0, 0)
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.argb(38, 255, 255, 255)
    }
    private val areaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val budgetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        pathEffect = DashPathEffect(floatArrayOf(4f * density, 4f * density), 0f)
    }
    private val jankPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
    }
    private val bigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = 26f * scaledDensity
        color = Color.WHITE
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = 10f * scaledDensity
        color = Color.argb(191, 255, 255, 255)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textSize = 10f * scaledDensity
        color = Color.argb(221, 255, 255, 255)
    }

    private val panelRect = RectF()
    private val chartRect = RectF()
    private val areaPath = Path()
    private val linePath = Path()

    private var accent = Color.WHITE
    private var warn = Color.WHITE
    private var bad = Color.WHITE

    // Cached text for the right-hand column. onDraw runs every vsync while the FPS number eases,
    // so formatting these strings there would allocate on every frame. They only change on update().
    private var frameTextCached = "\u2014"
    private var lowTextCached = "1% \u2014"
    private var jankTextCached = "JANK 0%"

    init {
        isClickable = true
        isFocusable = true
        contentDescription = context.getString(R.string.perf_hud_description, 0, 0.0f, 0)
        areaPaint.color = Color.argb(64, 255, 255, 255)
        linePaint.color = Color.WHITE
        budgetPaint.color = Color.argb(90, 255, 255, 255)
        jankPaint.color = Color.WHITE
        setOnClickListener {
            isExpanded = !isExpanded
            requestLayout()
            invalidate()
            onModeChanged?.invoke()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Theme attrs are only resolvable once the view is attached; every consumer falls back to
        // the monochrome palette above if the attribute is missing from the current theme.
        runCatching {
            accent = MaterialColors.getColor(
                this,
                androidx.appcompat.R.attr.colorPrimary
            )
            warn = MaterialColors.getColor(
                this,
                com.google.android.material.R.attr.colorTertiary
            )
            bad = MaterialColors.getColor(
                this,
                androidx.appcompat.R.attr.colorError
            )
        }
        areaPaint.color = withAlpha(accent, 64)
        linePaint.color = accent
        jankPaint.color = bad
        invalidate()
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    /**
     * Feeds one poll of native frame data. Called from the overlay updater roughly once a second,
     * so this is deliberately linear and allocation-free.
     */
    fun update(
        frametimes: DoubleArray,
        count: Int,
        fps: Double,
        frametimeMs: Double,
        lowFrameMs: Double,
    ) {
        val available = if (count < frametimes.size) count else frametimes.size
        val used = if (available < SAMPLES) available else SAMPLES
        val start = available - used

        var peak = 0f
        var total = 0f
        for (i in 0 until used) {
            val value = frametimes[start + i].toFloat().coerceAtLeast(0f)
            samples[i] = value
            if (value > peak) peak = value
            total += value
        }
        sampleCount = used
        peakMs = max(peak, BUDGET_60 * 2f)

        fpsTarget = if (fps > 0.0) fps.toFloat() else 0f
        this.frametimeMs = if (frametimeMs > 0.0) frametimeMs.toFloat() else 0f
        lowMs = if (lowFrameMs > 0.0) lowFrameMs.toFloat() else 0f
        // The guide line follows the cadence the game is actually running at, so a 30 FPS title
        // does not paint every one of its frames as over budget.
        budgetMs = if (this.frametimeMs > 24f) BUDGET_33 else BUDGET_60

        var janky = 0
        val mean = if (used > 0) total / used else 0f
        meanMs = mean
        if (mean > 0f) {
            val limit = mean * JANK_FACTOR
            for (i in 0 until used) {
                if (samples[i] > limit) janky++
            }
        }
        jankRatio = if (used > 0) janky.toFloat() / used else 0f

        // Cache the formatted strings here; onDraw runs every vsync while the FPS number eases.
        frameTextCached = if (this.frametimeMs > 0f) {
            String.format(Locale.US, "%.1f ms", this.frametimeMs)
        } else {
            "\u2014"
        }
        lowTextCached = if (lowMs > 0f) {
            String.format(Locale.US, "1%% %.1f ms", lowMs)
        } else {
            "1% \u2014"
        }
        jankTextCached = String.format(Locale.US, "JANK %d%%", (jankRatio * 100f).toInt())

        contentDescription = context.getString(
            R.string.perf_hud_description,
            fpsTarget.toInt(),
            this.frametimeMs,
            (jankRatio * 100f).toInt()
        )
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = (WIDTH_DP * density).toInt()
        val dpHeight = if (isExpanded) EXPANDED_HEIGHT_DP else COMPACT_HEIGHT_DP
        val height = (dpHeight * density).toInt()
        setMeasuredDimension(
            View.resolveSize(width, widthMeasureSpec),
            View.resolveSize(height, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        // Ease the headline number so a 60 -> 40 dip reads as a move instead of a jump. The
        // animation is self-driven and stops at convergence, so nothing ticks while idle.
        if (abs(fpsTarget - fpsShown) > 0.2f) {
            fpsShown += (fpsTarget - fpsShown) * 0.28f
            postInvalidateOnAnimation()
        } else {
            fpsShown = fpsTarget
        }

        val d = density
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = 14f * d
        val radius = 18f * d

        if (showPanel) {
            panelRect.set(0f, 0f, w, h)
            canvas.drawRoundRect(panelRect, radius, radius, panelPaint)
            canvas.drawRoundRect(panelRect, radius, radius, borderPaint)
        }

        val baseline = 29f * d
        val fpsText = if (fpsTarget > 0f) Math.round(fpsShown).toString() else "\u2014"
        canvas.drawText(fpsText, inset, baseline, bigPaint)
        canvas.drawText(
            context.getString(R.string.perf_hud_fps),
            inset + bigPaint.measureText(fpsText) + 5f * d,
            baseline,
            labelPaint
        )

        val right = w - inset
        val frameText = frameTextCached
        val lowText = lowTextCached
        val jankText = jankTextCached

        canvas.drawText(frameText, right - valuePaint.measureText(frameText), 17f * d, valuePaint)
        canvas.drawText(lowText, right - valuePaint.measureText(lowText), 30f * d, valuePaint)
        val jankPaintText = if (jankRatio >= 0.05f) {
            bad
        } else if (jankRatio >= 0.01f) {
            warn
        } else {
            valuePaint.color
        }
        val previousColor = valuePaint.color
        valuePaint.color = jankPaintText
        canvas.drawText(jankText, right - valuePaint.measureText(jankText), 43f * d, valuePaint)
        valuePaint.color = previousColor

        val chartTop = 54f * d
        val chartBottom = h - 12f * d
        if (isExpanded && sampleCount >= 2 && chartBottom - chartTop > 8f * d) {
            chartRect.set(inset, chartTop, w - inset, chartBottom)
            drawTrace(canvas, chartRect)
        }
    }

    private fun drawTrace(canvas: Canvas, r: RectF) {
        val span = if (peakMs > 0f) peakMs else 1f
        val stepX = r.width() / (sampleCount - 1).toFloat()

        areaPath.rewind()
        linePath.rewind()

        val firstY = r.bottom - (samples[0] / span) * r.height()
        linePath.moveTo(r.left, firstY)
        areaPath.moveTo(r.left, r.bottom)
        areaPath.lineTo(r.left, firstY)
        for (i in 1 until sampleCount) {
            val x = r.left + i * stepX
            val y = r.bottom - (samples[i] / span) * r.height()
            linePath.lineTo(x, y)
            areaPath.lineTo(x, y)
        }
        areaPath.lineTo(r.right, r.bottom)
        areaPath.close()

        canvas.drawPath(areaPath, areaPaint)
        canvas.drawPath(linePath, linePaint)

        // Frame budget guide: above this line a frame missed its slot.
        val budgetY = r.bottom - (budgetMs / span) * r.height()
        canvas.drawLine(r.left, budgetY, r.right, budgetY, budgetPaint)

        // A tick along the bottom for every frame that landed well past the session average, so
        // stutter is visible even when it is too narrow to read in the trace. Same threshold the
        // JANK number counts, so the marks and the percentage always agree.
        val limit = if (meanMs > 0f) meanMs * JANK_FACTOR else budgetMs * JANK_FACTOR
        for (i in 0 until sampleCount) {
            if (samples[i] > limit) {
                val x = r.left + i * stepX
                canvas.drawLine(x, r.bottom, x, r.bottom - 5f * density, jankPaint)
            }
        }
    }
}
