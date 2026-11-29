// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later
package com.matthew.rawlens

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/**
 * Fujifilm-style white-balance shift pad: R ⇄ C on the horizontal axis, B ⇄ Y on the
 * vertical one, dragged inside a circle so both axes share one strength limit.
 *
 * Reports every move ([onChanged]) so the viewfinder can follow the finger, and once on
 * release ([onSettled]) so the caller commits a single value instead of one per pixel.
 */
class WhiteBalanceShiftPad @JvmOverloads constructor(
    context: Context,
    attrs: android.util.AttributeSet? = null,
) : View(context, attrs) {
    /** -1 = cyan, +1 = red. */
    var redCyan: Float = 0f
        set(value) {
            field = value.coerceIn(-1f, 1f)
            invalidate()
        }

    /** -1 = yellow, +1 = blue. */
    var blueYellow: Float = 0f
        set(value) {
            field = value.coerceIn(-1f, 1f)
            invalidate()
        }

    var onChanged: ((Float, Float) -> Unit)? = null
    var onSettled: (() -> Unit)? = null

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.surface_container)
        style = Paint.Style.FILL
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.outline)
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x1AFFFFFF
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.accent)
        style = Paint.Style.FILL
    }
    private val dotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.text_secondary)
        textSize = dp(11f)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val bounds = RectF()

    init {
        isFocusable = true
        isClickable = true
        contentDescription = "白平衡偏移：左右红到青，上下蓝到黄"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat() - dp(18f)
        val cx = width / 2f
        val cy = height / 2f
        val radius = size / 2f
        if (radius <= 0f) return
        bounds.set(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawOval(bounds, fill)
        canvas.drawOval(bounds, stroke)
        for (fraction in floatArrayOf(-0.5f, 0f, 0.5f)) {
            canvas.drawLine(cx - radius, cy + fraction * radius, cx + radius, cy + fraction * radius, grid)
            canvas.drawLine(cx + fraction * radius, cy - radius, cx + fraction * radius, cy + radius, grid)
        }
        // Axis names hug the rim, matching the Fuji grid's four labels.
        canvas.drawText("R", cx + radius + dp(2f), cy + dp(4f), label)
        canvas.drawText("C", cx - radius - dp(2f), cy + dp(4f), label)
        canvas.drawText("B", cx, cy - radius - dp(4f), label)
        canvas.drawText("Y", cx, cy + radius + dp(12f), label)
        val x = cx + redCyan * radius
        val y = cy - blueYellow * radius
        canvas.drawCircle(x, y, dp(9f), dot)
        canvas.drawCircle(x, y, dp(9f), dotRing)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        val size = min(width, height).toFloat() - dp(18f)
        val radius = size / 2f
        if (radius <= 0f) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                var nx = (event.x - width / 2f) / radius
                var ny = (height / 2f - event.y) / radius
                val length = hypot(nx, ny)
                if (length > 1f) {
                    nx /= length
                    ny /= length
                }
                redCyan = nx
                blueYellow = ny
                onChanged?.invoke(redCyan, blueYellow)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_UP -> {
                performClick()
                onSettled?.invoke()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                onSettled?.invoke()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
