package com.visiblelightcommu.vlc

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

class OscilloscopeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val dataPoints = mutableListOf<Float>()
    private val maxPoints = 1000 // Maximum number of points to display
    private val paint = Paint().apply {
        color = Color.GREEN
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }
    private val backgroundPaint = Paint().apply {
        color = Color.argb(128, 0, 0, 0) // Semi-transparent black
    }

    fun addDataPoint(value: Float) {
        // Normalize value to range [0, 1]
        val normalizedValue = (value / 255f).coerceIn(0f, 1f)
        dataPoints.add(normalizedValue)

        // Keep only the most recent maxPoints
        if (dataPoints.size > maxPoints) {
            dataPoints.removeAt(0)
        }

        invalidate() // Request redraw
    }

    fun clear() {
        dataPoints.clear()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // Draw background
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)

        if (dataPoints.size < 2) return

        // Create path for waveform
        val path = Path()
        val stepX = width.toFloat() / (dataPoints.size - 1)

        // Start from first point
        val firstY = height - (dataPoints[0] * height)
        path.moveTo(0f, firstY)

        // Draw line to each subsequent point
        for (i in 1 until dataPoints.size) {
            val x = i * stepX
            val y = height - (dataPoints[i] * height)
            path.lineTo(x, y)
        }

        // Draw waveform
        canvas.drawPath(path, paint)
    }
}
