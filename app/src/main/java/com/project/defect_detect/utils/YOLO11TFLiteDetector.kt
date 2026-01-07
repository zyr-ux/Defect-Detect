package com.project.defect_detect.utils

import android.content.Context
import android.graphics.*
import android.util.Log
import org.tensorflow.lite.Delegate
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.gpu.GpuDelegateFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

data class Detection(
    val box: RectF,
    val confidence: Float,
    val classIndex: Int
)

class YOLO11TFLiteDetector(context: Context) {

    companion object {
        private const val TAG = "YOLO11"
        private const val INPUT_SIZE = 640
        private const val CONF_THRESHOLD = 0.15f
        private const val PHONE_CLASS_ID = 67
        private const val MAX_DETECTIONS = 300
    }

    private val interpreter: Interpreter
    private var gpuDelegate: Delegate? = null

    // FLOAT32 input
    private val inputBuffer =
        ByteBuffer.allocateDirect(1 * INPUT_SIZE * INPUT_SIZE * 3 * 4)
            .order(ByteOrder.nativeOrder())

    // FLOAT32 output: (300, 6)
    private val outputBuffer =
        ByteBuffer.allocateDirect(MAX_DETECTIONS * 6 * 4)
            .order(ByteOrder.nativeOrder())

    init {
        val modelBytes = context.assets
            .open("yolo11n_float16.tflite")
            .use { it.readBytes() }

        val modelBuffer = ByteBuffer
            .allocateDirect(modelBytes.size)
            .order(ByteOrder.nativeOrder())
            .apply {
                put(modelBytes)
                rewind()
            }

        val options = Interpreter.Options()

        // ❗ REQUIRED: disable XNNPACK or GPU will be ignored
        options.setUseXNNPACK(false)
        options.setNumThreads(1) // GPU does not use CPU threads

        try {
            val gpuOptions = GpuDelegateFactory.Options().apply {
                setInferencePreference(
                    GpuDelegateFactory.Options.INFERENCE_PREFERENCE_FAST_SINGLE_ANSWER
                )
                setPrecisionLossAllowed(true)
            }

            gpuDelegate = GpuDelegate(gpuOptions)
            options.addDelegate(gpuDelegate)

            Log.i(TAG, "GPU delegate ATTACHED")
        } catch (t: Throwable) {
            Log.e(TAG, "GPU delegate FAILED, CPU fallback", t)
        }

        interpreter = Interpreter(modelBuffer, options)
    }


    // ---------- ROTATION FIX ----------
    fun rotateBitmap(bitmap: Bitmap, rotation: Int): Bitmap {
        if (rotation == 0) return bitmap
        val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    // ---------- LETTERBOX ----------
    private data class LetterboxResult(
        val bitmap: Bitmap,
        val scale: Float,
        val padX: Int,
        val padY: Int
    )

    private fun letterbox(src: Bitmap): LetterboxResult {
        val scale = min(
            INPUT_SIZE.toFloat() / src.width,
            INPUT_SIZE.toFloat() / src.height
        )

        val nw = (src.width * scale).toInt()
        val nh = (src.height * scale).toInt()

        val resized = Bitmap.createScaledBitmap(src, nw, nh, true)
        val output = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)

        val padX = (INPUT_SIZE - nw) / 2
        val padY = (INPUT_SIZE - nh) / 2

        val canvas = Canvas(output)
        canvas.drawRGB(114, 114, 114)
        canvas.drawBitmap(resized, padX.toFloat(), padY.toFloat(), null)

        return LetterboxResult(output, scale, padX, padY)
    }

    // ---------- PREPROCESS ----------
    private fun preprocess(bitmap: Bitmap) {
        inputBuffer.rewind()

        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        bitmap.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)

        for (p in pixels) {
            inputBuffer.putFloat(((p shr 16) and 0xFF) / 255f)
            inputBuffer.putFloat(((p shr 8) and 0xFF) / 255f)
            inputBuffer.putFloat((p and 0xFF) / 255f)
        }

        inputBuffer.rewind()
    }

    // ---------- DETECT ----------
    fun detect(bitmap: Bitmap): List<Detection> {
        val lb = letterbox(bitmap)
        preprocess(lb.bitmap)

        outputBuffer.rewind()
        interpreter.run(inputBuffer, outputBuffer)
        outputBuffer.rewind()

        return parseOutput(
            bitmap.width,
            bitmap.height,
            lb.scale,
            lb.padX,
            lb.padY
        )
    }

    // ---------- PARSE OUTPUT (MATCHES PYTHON EXACTLY) ----------
    private fun parseOutput(
        imgW: Int,
        imgH: Int,
        scale: Float,
        padX: Int,
        padY: Int
    ): List<Detection> {

        val detections = mutableListOf<Detection>()

        repeat(MAX_DETECTIONS) {
            val x1 = outputBuffer.getFloat()
            val y1 = outputBuffer.getFloat()
            val x2 = outputBuffer.getFloat()
            val y2 = outputBuffer.getFloat()
            val conf = outputBuffer.getFloat()
            val cls = outputBuffer.getFloat().toInt()

            if (conf < CONF_THRESHOLD || cls != PHONE_CLASS_ID) return@repeat

            // --- EXACT PYTHON ORDER ---
            var left = x1 * INPUT_SIZE
            var top = y1 * INPUT_SIZE
            var right = x2 * INPUT_SIZE
            var bottom = y2 * INPUT_SIZE

            left -= padX
            right -= padX
            top -= padY
            bottom -= padY

            left /= scale
            right /= scale
            top /= scale
            bottom /= scale

            left = left.coerceIn(0f, imgW.toFloat())
            top = top.coerceIn(0f, imgH.toFloat())
            right = right.coerceIn(0f, imgW.toFloat())
            bottom = bottom.coerceIn(0f, imgH.toFloat())

            detections.add(
                Detection(
                    RectF(left, top, right, bottom),
                    conf,
                    cls
                )
            )
        }

        return detections
    }

    fun close() {
        interpreter.close()
        gpuDelegate?.close()
    }
}
