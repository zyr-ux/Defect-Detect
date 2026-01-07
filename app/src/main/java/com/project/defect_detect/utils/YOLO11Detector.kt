package com.project.defect_detect.utils

import android.content.Context
import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.RectF
import java.nio.FloatBuffer

class YOLO11Detector(context: Context) {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    init {
        val modelBytes = context.assets.open("yolo11n.onnx").readBytes()
        session = env.createSession(modelBytes)
    }

    data class Detection(val box: RectF, val confidence: Float, val label: Int)

    fun detect(bitmap: Bitmap): List<Detection> {
        val imgSize = 640
        val resizedBitmap = Bitmap.createScaledBitmap(bitmap, imgSize, imgSize, true)

        // Pre-process: Convert Bitmap to FloatBuffer (1 * 3 * 640 * 640)
        val floatBuffer = FloatBuffer.allocate(1 * 3 * imgSize * imgSize)
        val pixels = IntArray(imgSize * imgSize)
        resizedBitmap.getPixels(pixels, 0, imgSize, 0, 0, imgSize, imgSize)

        for (channel in 0..2) {
            for (pixel in pixels) {
                val value = when (channel) {
                    0 -> (pixel shr 16 and 0xFF) / 255.0f // R
                    1 -> (pixel shr 8 and 0xFF) / 255.0f  // G
                    else -> (pixel and 0xFF) / 255.0f     // B
                }
                floatBuffer.put(value)
            }
        }
        floatBuffer.rewind()

        val inputName = session.inputNames.iterator().next()
        val shape = longArrayOf(1, 3, imgSize.toLong(), imgSize.toLong())
        val inputTensor = OnnxTensor.createTensor(env, floatBuffer, shape)

        val results = session.run(mapOf(inputName to inputTensor))
        val output = results[0].value as Array<Array<FloatArray>> // [1][84][8400]

        return postProcess(output[0], bitmap.width, bitmap.height)
    }

    private fun postProcess(data: Array<FloatArray>, imgW: Int, imgH: Int): List<Detection> {
        val detections = mutableListOf<Detection>()
        val rows = data[0].size // 8400

        for (i in 0 until rows) {
            val phoneScore = data[67 + 4][i] // Index 67 (phone) + 4 offset for boxes
            if (phoneScore > 0.5f) {
                val x = data[0][i]
                val y = data[1][i]
                val w = data[2][i]
                val h = data[3][i]

                // Convert to screen coordinates
                val left = (x - w/2) * imgW / 640
                val top = (y - h/2) * imgH / 640
                val right = (x + w/2) * imgW / 640
                val bottom = (y + h/2) * imgH / 640

                detections.add(Detection(RectF(left, top, right, bottom), phoneScore, 67))
            }
        }
        // Simplified: Return detections (In production, apply Non-Maximum Suppression here)
        return detections
    }
}