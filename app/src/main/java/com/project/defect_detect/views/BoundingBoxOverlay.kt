package com.project.defect_detect.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.project.defect_detect.utils.YOLO11Detector

class BoundingBoxOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val boxPaint = Paint().apply {
        color = Color.GREEN
        style = Paint.Style.STROKE
        strokeWidth = 8f
    }

    private val textPaint = Paint().apply {
        color = Color.GREEN
        textSize = 48f
        style = Paint.Style.FILL
    }

    private val textBackgroundPaint = Paint().apply {
        color = Color.argb(180, 0, 0, 0)
        style = Paint.Style.FILL
    }

    private var detections: List<YOLO11Detector.Detection> = emptyList()

    fun updateDetections(newDetections: List<YOLO11Detector.Detection>) {
        detections = newDetections
        invalidate()
    }

    fun clear() {
        detections = emptyList()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        for (detection in detections) {
            val box = detection.box

            canvas.drawRect(box, boxPaint)

            val label = "Phone ${String.format("%.2f", detection.confidence)}"
            val textWidth = textPaint.measureText(label)
            val textHeight = textPaint.textSize

            val textBackgroundRect = RectF(
                box.left,
                box.top - textHeight - 8f,
                box.left + textWidth + 16f,
                box.top
            )
            canvas.drawRect(textBackgroundRect, textBackgroundPaint)

            canvas.drawText(label, box.left + 8f, box.top - 8f, textPaint)
        }
    }
}

