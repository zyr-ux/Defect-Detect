package com.project.defect_detect.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OrtSession.SessionOptions
import java.nio.FloatBuffer
import android.util.Log

class YOLO11Detector(context: Context) {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    private val imgSize = 640
    private val numElements = 8400

    private val inputBuffer: FloatBuffer = FloatBuffer.allocate(1 * 3 * imgSize * imgSize)
    private val pixels = IntArray(imgSize * imgSize)

    private var detections: List<YOLO11Detector.Detection> = emptyList()


    init {
        val modelBytes = context.assets.open("yolo11n.onnx").readBytes()
        val options = SessionOptions()
        options.setOptimizationLevel(SessionOptions.OptLevel.ALL_OPT)
        var nnapiEnabled = false
        try {
            val m = options.javaClass.getMethod("addNnapi")
            m.invoke(options)
            nnapiEnabled = true
        } catch (_: Exception) {
            try {
                val m = options.javaClass.getMethod("setUseNnapi", Boolean::class.javaPrimitiveType)
                m.invoke(options, true)
                nnapiEnabled = true
            } catch (_: Exception) {
                nnapiEnabled = false
            }
        }
        if (!nnapiEnabled) {
            try {
                val m = options.javaClass.getMethod("addXNNPACK")
                m.invoke(options)
            } catch (_: Exception) {
                try {
                    val m2 = options.javaClass.getMethod("addXnnpack")
                    m2.invoke(options)
                } catch (_: Exception) {
                    try {
                        val m3 = options.javaClass.getMethod("addXnnpack", Map::class.java)
                        m3.invoke(options, mapOf("intra_op_num_threads" to "4"))
                    } catch (_: Exception) {}
                }
            }
        }
        session = env.createSession(modelBytes, options)
        Log.i("Executor", if (nnapiEnabled) "Execution provider: NNAPI (may use GPU/DSP/CPU)" else "Execution provider: XNNPACK (CPU)")
    }

    data class Detection(val box: RectF, val confidence: Float, val label: Int)

    fun detect(bitmap: Bitmap): List<Detection> {
        val scaledBitmap = if (bitmap.width != imgSize || bitmap.height != imgSize) {
            Bitmap.createScaledBitmap(bitmap, imgSize, imgSize, true)
        } else {
            bitmap
        }
        inputBuffer.clear()
        scaledBitmap.getPixels(pixels, 0, imgSize, 0, 0, imgSize, imgSize)
        val area = imgSize * imgSize
        for (i in 0 until area) {
            val p = pixels[i]
            inputBuffer.put(i, ((p shr 16) and 0xFF) / 255.0f)
            inputBuffer.put(i + area, ((p shr 8) and 0xFF) / 255.0f)
            inputBuffer.put(i + 2 * area, (p and 0xFF) / 255.0f)
        }
        inputBuffer.rewind()
        val inputName = session.inputNames.iterator().next()
        val shape = longArrayOf(1, 3, imgSize.toLong(), imgSize.toLong())
        val inputTensor = OnnxTensor.createTensor(env, inputBuffer, shape)
        val detections = mutableListOf<Detection>()
        inputTensor.use { tensor ->
            val results = session.run(mapOf(inputName to tensor))
            results.use {
                val rawOutput = it[0].value as Array<Array<FloatArray>>
                val data = rawOutput[0]
                detections.addAll(postProcess(data, bitmap.width, bitmap.height))
            }
        }
        return applyNMS(detections)
    }

    private fun postProcess(data: Array<FloatArray>, imgW: Int, imgH: Int): List<Detection> {
        val result = mutableListOf<Detection>()
        val classIndex = 67
        val scoreOffset = 4 + classIndex
        for (i in 0 until numElements) {
            val confidence = data[scoreOffset][i]
            if (confidence > 0.45f) {
                val cx = data[0][i]
                val cy = data[1][i]
                val w = data[2][i]
                val h = data[3][i]
                val l = (cx - w / 2f) * imgW / imgSize
                val t = (cy - h / 2f) * imgH / imgSize
                val r = (cx + w / 2f) * imgW / imgSize
                val b = (cy + h / 2f) * imgH / imgSize
                Log.d("coords", "Detection $i left=$l top=$t right=$r bottom=$b conf=$confidence")
                result.add(Detection(RectF(l, t, r, b), confidence, classIndex))
            }
        }
        return result
    }

    private fun applyNMS(detections: List<Detection>): List<Detection> {
        val sortedDetections = detections.sortedByDescending { it.confidence }.toMutableList()
        val selected = mutableListOf<Detection>()
        while (sortedDetections.isNotEmpty()) {
            val first = sortedDetections.removeAt(0)
            selected.add(first)
            val iterator = sortedDetections.iterator()
            while (iterator.hasNext()) {
                val next = iterator.next()
                if (calculateIoU(first.box, next.box) > 0.45f) iterator.remove()
            }
        }
        return selected
    }

    private fun calculateIoU(box1: RectF, box2: RectF): Float {
        val intersection = RectF()
        if (!intersection.setIntersect(box1, box2)) return 0f
        val intersectionArea = intersection.width() * intersection.height()
        val unionArea = (box1.width() * box1.height()) + (box2.width() * box2.height()) - intersectionArea
        return if (unionArea > 0) intersectionArea / unionArea else 0f
    }

    fun close() {
        session.close()
        env.close()
    }
}