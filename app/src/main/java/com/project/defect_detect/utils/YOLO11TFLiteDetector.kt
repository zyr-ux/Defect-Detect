package com.project.defect_detect.utils

import android.content.Context
import android.graphics.*
import android.util.Log
import androidx.camera.core.ImageProxy
import org.tensorflow.lite.Delegate
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.gpu.GpuDelegateFactory
import org.tensorflow.lite.nnapi.NnApiDelegate
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.min

data class Detection(
    val box: RectF,
    val confidence: Float,
    val classIndex: Int
)

class YOLO11TFLiteDetector(context: Context) {

    companion object {
        private const val TAG = "YOLO11"
        const val INPUT_SIZE = 640
        private const val CONF_THRESHOLD = 0.15f
        private const val PHONE_CLASS_ID = 67
        private const val MAX_DETECTIONS = 300
        private const val INV_255 = 0.003921569f
    }

    private val interpreter: Interpreter
    private var gpuDelegate: Delegate? = null
    private var nnapiDelegate: Delegate? = null

    private val inferenceExecutor = Executors.newSingleThreadExecutor()

    // Buffers
    private val inputBuffer =
        ByteBuffer.allocateDirect(INPUT_SIZE * INPUT_SIZE * 3 * 4)
            .order(ByteOrder.nativeOrder())

    private val outputBuffer =
        ByteBuffer.allocateDirect(MAX_DETECTIONS * 6 * 4)
            .order(ByteOrder.nativeOrder())

    private val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)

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

        val options = Interpreter.Options().apply {
            setUseXNNPACK(false)
            setNumThreads(1)
        }

        // ---------- GPU ----------
        try {
            val gpuOptions = GpuDelegateFactory.Options().apply {
                setInferencePreference(
                    GpuDelegateFactory.Options.INFERENCE_PREFERENCE_FAST_SINGLE_ANSWER
                )
                setPrecisionLossAllowed(true)
            }
            gpuDelegate = GpuDelegate(gpuOptions)
            options.addDelegate(gpuDelegate!!)
            Log.i(TAG, "GPU delegate attached")
        } catch (t: Throwable) {
            Log.w(TAG, "GPU unavailable")
        }

        // ---------- NNAPI ----------
        if (gpuDelegate == null) {
            try {
                nnapiDelegate = NnApiDelegate()
                options.addDelegate(nnapiDelegate!!)
                Log.i(TAG, "NNAPI delegate attached")
            } catch (t: Throwable) {
                Log.w(TAG, "NNAPI unavailable")
            }
        }

        interpreter = Interpreter(modelBuffer, options)
    }

    // ============================================================
    // BITMAP PATH (UNCHANGED)
    // ============================================================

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

        val output = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawRGB(114, 114, 114)

        val padX = (INPUT_SIZE - nw) / 2
        val padY = (INPUT_SIZE - nh) / 2

        val dst = Rect(padX, padY, padX + nw, padY + nh)
        canvas.drawBitmap(src, null, dst, null)

        return LetterboxResult(output, scale, padX, padY)
    }

    private fun preprocess(bitmap: Bitmap) {
        inputBuffer.rewind()
        bitmap.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)

        for (p in pixels) {
            inputBuffer.putFloat(((p shr 16) and 0xFF) * INV_255)
            inputBuffer.putFloat(((p shr 8) and 0xFF) * INV_255)
            inputBuffer.putFloat((p and 0xFF) * INV_255)
        }

        inputBuffer.rewind()
    }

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

    // ============================================================
    // YUV PATH (NEW)
    // ============================================================

    fun detectFromYUV(
        image: ImageProxy,
        scale: Float,
        padX: Int,
        padY: Int
    ): List<Detection> {

        preprocessFromYUV(image, scale, padX, padY)

        outputBuffer.rewind()
        interpreter.run(inputBuffer, outputBuffer)
        outputBuffer.rewind()

        return parseOutput(
            image.width,
            image.height,
            scale,
            padX,
            padY
        )
    }

    private fun preprocessFromYUV(
        image: ImageProxy,
        scale: Float,
        padX: Int,
        padY: Int
    ) {
        inputBuffer.rewind()

        val yPlane = image.planes[0]
        val yBuffer = yPlane.buffer
        val rowStride = yPlane.rowStride

        val srcW = image.width
        val srcH = image.height

        for (y in 0 until INPUT_SIZE) {
            val srcY = ((y - padY) / scale).toInt()

            for (x in 0 until INPUT_SIZE) {
                val srcX = ((x - padX) / scale).toInt()

                val lum =
                    if (srcX in 0 until srcW && srcY in 0 until srcH) {
                        yBuffer.get(srcY * rowStride + srcX).toInt() and 0xFF
                    } else 0

                val v = lum * INV_255
                inputBuffer.putFloat(v)
                inputBuffer.putFloat(v)
                inputBuffer.putFloat(v)
            }
        }

        inputBuffer.rewind()
    }

    // ============================================================
    // OUTPUT PARSE (UNCHANGED)
    // ============================================================

    private fun parseOutput(
        imgW: Int,
        imgH: Int,
        scale: Float,
        padX: Int,
        padY: Int
    ): List<Detection> {

        val detections = ArrayList<Detection>(8)

        repeat(MAX_DETECTIONS) {
            val x1 = outputBuffer.getFloat()
            val y1 = outputBuffer.getFloat()
            val x2 = outputBuffer.getFloat()
            val y2 = outputBuffer.getFloat()
            val conf = outputBuffer.getFloat()
            val cls = outputBuffer.getFloat().toInt()

            if (conf < CONF_THRESHOLD || cls != PHONE_CLASS_ID) return@repeat

            var left = x1 * INPUT_SIZE - padX
            var top = y1 * INPUT_SIZE - padY
            var right = x2 * INPUT_SIZE - padX
            var bottom = y2 * INPUT_SIZE - padY

            left /= scale
            right /= scale
            top /= scale
            bottom /= scale

            detections.add(
                Detection(
                    RectF(
                        left.coerceIn(0f, imgW.toFloat()),
                        top.coerceIn(0f, imgH.toFloat()),
                        right.coerceIn(0f, imgW.toFloat()),
                        bottom.coerceIn(0f, imgH.toFloat())
                    ),
                    conf,
                    cls
                )
            )
        }

        return detections
    }

    fun close() {
        inferenceExecutor.shutdown()
        interpreter.close()
        gpuDelegate?.close()
        nnapiDelegate?.close()
    }
}