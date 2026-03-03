package com.visiblelightcommu.vlc

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.max
import kotlin.math.min

class VlcWaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val waveformPaint: Paint = Paint().apply {
        color = Color.WHITE
        strokeWidth = 2f
        style = Paint.Style.STROKE
        isAntiAlias = true
    }

    private val thresholdPaint: Paint = Paint().apply {
        color = Color.RED
        strokeWidth = 2f
        style = Paint.Style.STROKE
        isAntiAlias = true
    }

    private val backgroundPaint: Paint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }

    private var brightnessData: FloatArray? = null
    private var dynamicThreshold: Float = 0f

    private val waveformPath = Path()
    private val thresholdPath = Path()
    private val textPaint: Paint = Paint().apply {
        color = Color.GREEN
        textSize = 14f
        isAntiAlias = true
    }
    private var dominantFrequency: Float = 0f // Dominant frequency in Hz

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // Draw background
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)

        val data = brightnessData
        if (data == null || data.isEmpty()) return

        // Draw waveform
        drawWaveform(canvas, data)

        // Draw threshold line
        drawThresholdLine(canvas)
    }

    private fun drawWaveform(canvas: Canvas, data: FloatArray) {
        waveformPath.reset()

        val width = width.toFloat()
        val height = height.toFloat()
        val dataCount = data.size

        if (dataCount == 0) return

        // Find min and max values for scaling
        var minValue = Float.MAX_VALUE
        var maxValue = Float.MIN_VALUE
        for (value in data) {
            if (value < minValue) minValue = value
            if (value > maxValue) maxValue = value
        }

        // Add some padding to the range
        val range = maxValue - minValue
        val padding = range * 0.1f
        val scaledMin = minValue - padding
        val scaledMax = maxValue + padding
        val scaledRange = scaledMax - scaledMin

        if (scaledRange <= 0f) return

        // Create waveform path
        for (i in data.indices) {
            val x = (i.toFloat() / (dataCount - 1)) * width
            val normalizedValue = (data[i] - scaledMin) / scaledRange
            val y = height - (normalizedValue * height)

            if (i == 0) {
                waveformPath.moveTo(x, y)
            } else {
                waveformPath.lineTo(x, y)
            }
        }

        canvas.drawPath(waveformPath, waveformPaint)
    }

    private fun drawThresholdLine(canvas: Canvas) {
        thresholdPath.reset()

        val height = height.toFloat()
        val width = width.toFloat()

        // Normalize threshold to display range
        val data = brightnessData ?: return
        if (data.isEmpty()) return

        var minValue = Float.MAX_VALUE
        var maxValue = Float.MIN_VALUE
        for (value in data) {
            if (value < minValue) minValue = value
            if (value > maxValue) maxValue = value
        }

        val range = maxValue - minValue
        val padding = range * 0.1f
        val scaledMin = minValue - padding
        val scaledMax = maxValue + padding
        val scaledRange = scaledMax - scaledMin

        if (scaledRange <= 0f) return

        val normalizedThreshold = (dynamicThreshold - scaledMin) / scaledRange
        val y = height - (normalizedThreshold * height)

        thresholdPath.moveTo(0f, y)
        thresholdPath.lineTo(width, y)

        canvas.drawPath(thresholdPath, thresholdPaint)

        // Draw dominant frequency text
        if (dominantFrequency > 0) {
            val frequencyText = String.format("Dominant Freq: %.1f Hz", dominantFrequency)
            canvas.drawText(frequencyText, 10f, 20f, textPaint)
        }
    }

    fun updateData(data: FloatArray, threshold: Float) {
        this.brightnessData = data
        this.dynamicThreshold = threshold
        invalidate()
    }

    fun updateData(data: FloatArray, threshold: Float, dominantFreq: Float) {
        this.brightnessData = data
        this.dynamicThreshold = threshold
        this.dominantFrequency = dominantFreq
        invalidate()
    }

    fun clearData() {
        this.brightnessData = null
        this.dynamicThreshold = 0f
        invalidate()
    }
}