package com.project.defect_detect.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Log
import org.tensorflow.lite.Delegate
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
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
    private val gpuDelegate: Delegate?

    private val inputBuffer =
        ByteBuffer.allocateDirect(1 * INPUT_SIZE * INPUT_SIZE * 3 * 4)
            .order(ByteOrder.nativeOrder())

    private val outputBuffer =
        ByteBuffer.allocateDirect(MAX_DETECTIONS * 6 * 4)
            .order(ByteOrder.nativeOrder())

    init {
        val modelBytes = context.assets.open("yolo11n_int8.tflite").use { it.readBytes() }
        val modelBuffer = ByteBuffer.allocateDirect(modelBytes.size)
            .order(ByteOrder.nativeOrder())
            .put(modelBytes)
        modelBuffer.rewind()

        val options = Interpreter.Options()

        // ---------- GPU (SAFE) ----------
        gpuDelegate = try {
            val delegate = GpuDelegate()
            options.addDelegate(delegate)
            Log.i(TAG, "GPU delegate enabled")
            delegate
        } catch (t: Throwable) {
            Log.w(TAG, "GPU not available, using CPU", t)
            null
        }

        options.setNumThreads(4)
        interpreter = Interpreter(modelBuffer, options)
    }

    // ---------------- LETTERBOX ----------------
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

        val canvas = android.graphics.Canvas(output)
        canvas.drawRGB(114, 114, 114)
        canvas.drawBitmap(resized, padX.toFloat(), padY.toFloat(), null)

        return LetterboxResult(output, scale, padX, padY)
    }

    // ---------------- PREPROCESS ----------------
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

    // ---------------- DETECT ----------------
    fun detect(bitmap: Bitmap): List<Detection> {
        val lb = letterbox(bitmap)
        preprocess(lb.bitmap)

        interpreter.run(inputBuffer, outputBuffer)
        outputBuffer.rewind()

        return parseOutput(
            outputBuffer,
            bitmap.width,
            bitmap.height,
            lb.scale,
            lb.padX,
            lb.padY
        )
    }

    // ---------------- PARSE OUTPUT ----------------
    private fun parseOutput(
        buffer: ByteBuffer,
        imgW: Int,
        imgH: Int,
        scale: Float,
        padX: Int,
        padY: Int
    ): List<Detection> {

        val detections = mutableListOf<Detection>()

        repeat(MAX_DETECTIONS) {
            val x1 = buffer.getFloat()
            val y1 = buffer.getFloat()
            val x2 = buffer.getFloat()
            val y2 = buffer.getFloat()
            val conf = buffer.getFloat()
            val cls = buffer.getFloat().toInt()

            if (conf < CONF_THRESHOLD || cls != PHONE_CLASS_ID) return@repeat

            var l = (x1 * INPUT_SIZE - padX) / scale
            var t = (y1 * INPUT_SIZE - padY) / scale
            var r = (x2 * INPUT_SIZE - padX) / scale
            var b = (y2 * INPUT_SIZE - padY) / scale

            l = l.coerceIn(0f, imgW.toFloat())
            t = t.coerceIn(0f, imgH.toFloat())
            r = r.coerceIn(0f, imgW.toFloat())
            b = b.coerceIn(0f, imgH.toFloat())

            detections.add(Detection(RectF(l, t, r, b), conf, cls))
        }

        return detections
    }

    fun close() {
        interpreter.close()
        gpuDelegate?.close()
    }
}