package com.project.defect_detect.fragments

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.project.defect_detect.databinding.FragmentMainBinding
import com.project.defect_detect.utils.Detection
import com.project.defect_detect.utils.PermissionHandler
import com.project.defect_detect.utils.YOLO11TFLiteDetector
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class MainFragment : Fragment() {

    private var _binding: FragmentMainBinding? = null
    private val binding get() = _binding!!

    private lateinit var permissionsHandler: PermissionHandler
    private lateinit var detector: YOLO11TFLiteDetector
    private lateinit var analysisExecutor: ExecutorService

    private var cameraProvider: ProcessCameraProvider? = null
    private var imageAnalyzer: ImageAnalysis? = null
    private var imageCapture: ImageCapture? = null

    private val mainExecutor by lazy {
        ContextCompat.getMainExecutor(requireContext())
    }

    private var frameCounter = 0
    private val PROCESS_EVERY_N_FRAMES = 2

    private val latestFrame = AtomicReference<Bitmap?>(null)
    private val latestDetections = AtomicReference<List<Detection>>(emptyList())

    // ----------------------------------------------------------------
    // Fragment lifetime (heavy resources)
    // ----------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        detector = YOLO11TFLiteDetector(requireContext())
        analysisExecutor = Executors.newSingleThreadExecutor()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMainBinding.inflate(inflater, container, false)
        return binding.root
    }

    // ----------------------------------------------------------------
    // View lifetime
    // ----------------------------------------------------------------

    @androidx.camera.view.TransformExperimental
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // COMPATIBLE = SurfaceView on most devices
        // We manually clear the surface, so this is fine.
        binding.previewView.implementationMode =
            PreviewView.ImplementationMode.COMPATIBLE

        permissionsHandler = PermissionHandler(this, requireActivity())

        val mode = arguments?.getString(ARG_TITLE, "Photo") ?: "Photo"
        val isPhotoMode = mode == "Photo"

        if (isPhotoMode) {
            binding.captureButton.visibility = View.VISIBLE
            binding.captureButton.setOnClickListener {
                it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                takePhoto()
            }
        } else {
            binding.captureButton.visibility = View.GONE
        }
    }

    // ----------------------------------------------------------------
    // Lifecycle-driven camera control
    // ----------------------------------------------------------------

    @androidx.camera.view.TransformExperimental
    override fun onResume() {
        super.onResume()
        if (!isHidden) {
            if (permissionsHandler.isGranted(Manifest.permission.CAMERA)) {
                startCameraWithFade()
            } else {
                permissionsHandler.request(Manifest.permission.CAMERA) {
                    granted { startCameraWithFade() }
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        stopCameraAndClearPreview()
    }

    @androidx.camera.view.TransformExperimental
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (_binding == null) return

        if (hidden) {
            stopCameraAndClearPreview()
            binding.boundingBoxOverlay.clear()
        } else {
            if (permissionsHandler.isGranted(Manifest.permission.CAMERA)) {
                startCameraWithFade()
            } else {
                permissionsHandler.request(Manifest.permission.CAMERA) {
                    granted { startCameraWithFade() }
                }
            }
        }
    }

    // ----------------------------------------------------------------
    // Camera start / stop
    // ----------------------------------------------------------------

    @androidx.camera.view.TransformExperimental
    private fun startCameraWithFade() {
        val previewView = binding.previewView

        // Prepare view: surface exists, but invisible
        previewView.alpha = 0f
        previewView.visibility = View.VISIBLE

        // IMPORTANT: avoid multiple observers
        previewView.previewStreamState.removeObservers(viewLifecycleOwner)

        val future = ProcessCameraProvider.getInstance(requireContext())
        future.addListener({
            cameraProvider = future.get()

            previewView.post {
                if (!isHidden && _binding != null) {
                    bindUseCases()

                    // Fade in only once frames are actually streaming
                    previewView.previewStreamState.observe(viewLifecycleOwner) { state ->
                        if (state == PreviewView.StreamState.STREAMING) {
                            previewView.animate()
                                .alpha(1f)
                                .setDuration(200)
                                .start()
                        }
                    }
                }
            }
        }, mainExecutor)
    }

    private fun stopCameraAndClearPreview() {
        binding.previewView.previewStreamState.removeObservers(viewLifecycleOwner)
        cameraProvider?.unbindAll()

        // Destroy surface -> clears last cached frame
        _binding?.previewView?.apply {
            visibility = View.INVISIBLE
            alpha = 0f
        }
    }

    // ----------------------------------------------------------------
    // Use cases
    // ----------------------------------------------------------------

    @androidx.camera.view.TransformExperimental
    private fun bindUseCases() {
        val provider = cameraProvider ?: return
        provider.unbindAll()

        val rotation =
            binding.previewView.display?.rotation ?: android.view.Surface.ROTATION_0

        val preview = Preview.Builder()
            .setTargetRotation(rotation)
            .build()
            .also { it.setSurfaceProvider(binding.previewView.surfaceProvider) }

        imageAnalyzer = ImageAnalysis.Builder()
            .setTargetRotation(rotation)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
            .also { it.setAnalyzer(analysisExecutor, ::processImageProxy) }

        imageCapture = ImageCapture.Builder()
            .setTargetRotation(rotation)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()

        val group = UseCaseGroup.Builder()
            .addUseCase(preview)
            .addUseCase(imageAnalyzer!!)
            .addUseCase(imageCapture!!)

        binding.previewView.viewPort?.let { group.setViewPort(it) }

        provider.bindToLifecycle(
            viewLifecycleOwner,
            CameraSelector.DEFAULT_BACK_CAMERA,
            group.build()
        )
    }

    // ----------------------------------------------------------------
    // Image analysis
    // ----------------------------------------------------------------

    @androidx.camera.view.TransformExperimental
    private fun processImageProxy(imageProxy: ImageProxy) {
        val localBinding = _binding ?: run {
            imageProxy.close()
            return
        }

        frameCounter++
        if (frameCounter % PROCESS_EVERY_N_FRAMES != 0) {
            imageProxy.close()
            return
        }

        val detections = detector.detect(imageProxy)
        val sourceTransform =
            ImageProxyTransformFactory().getOutputTransform(imageProxy)

        val frameBitmap = imageProxy.toBitmap()
        latestFrame.set(frameBitmap)
        latestDetections.set(detections)

        activity?.runOnUiThread {
            val previewTransform =
                localBinding.previewView.outputTransform ?: return@runOnUiThread

            val transform = CoordinateTransform(sourceTransform, previewTransform)

            val boxes = detections
                .filter { it.classIndex == 67 }
                .map { RectF(it.box).also(transform::mapRect) }

            if (boxes.isNotEmpty()) {
                localBinding.boundingBoxOverlay.updateDetections(
                    boxes.map { Detection(it, 1f, 67) }
                )
            } else {
                localBinding.boundingBoxOverlay.clear()
            }
        }

        imageProxy.close()
    }

    // ----------------------------------------------------------------
    // Image capture
    // ----------------------------------------------------------------

    private fun rotateClockwise(bitmap: Bitmap): Bitmap {
        val matrix = android.graphics.Matrix()
        matrix.postRotate(90f)
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun drawDetectionsOnBitmap(bitmap: Bitmap, detections: List<Detection>): Bitmap {
        val result = bitmap.copy(bitmap.config ?: Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)
        val paint = Paint().apply {
            color = Color.GREEN
            style = Paint.Style.STROKE
            strokeWidth = 3f
            isAntiAlias = true
        }

        for (detection in detections) {
            if (detection.classIndex == 67) {
                canvas.drawRect(detection.box, paint)
            }
        }

        return result
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return

        val name =
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(System.currentTimeMillis())

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_$name")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Defect-Detect")
        }

        val options = ImageCapture.OutputFileOptions.Builder(
            requireActivity().contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values
        ).build()

        capture.takePicture(
            options,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onError(exc: ImageCaptureException) {
                    Toast.makeText(requireContext(), "Save failed", Toast.LENGTH_SHORT).show()
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    val frameBitmap = latestFrame.get()
                    val detections = latestDetections.get()

                    if (frameBitmap != null && detections.isNotEmpty()) {
                        val annotatedBitmap = drawDetectionsOnBitmap(frameBitmap, detections)
                        val rotatedBitmap = rotateClockwise(annotatedBitmap)

                        try {
                            val contentResolver = requireActivity().contentResolver
                            val uri = output.savedUri ?: return

                            val os = contentResolver.openOutputStream(uri)
                            if (os != null) {
                                rotatedBitmap.compress(Bitmap.CompressFormat.JPEG, 95, os)
                                os.close()
                            }
                        } catch (_: Exception) {
                            Toast.makeText(requireContext(), "Failed to add detections", Toast.LENGTH_SHORT).show()
                            return
                        }
                    }

                    Toast.makeText(requireContext(), "Photo saved", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    // ----------------------------------------------------------------
    // Cleanup
    // ----------------------------------------------------------------

    override fun onDestroyView() {
        cameraProvider?.unbindAll()
        _binding = null
        super.onDestroyView()
    }

    override fun onDestroy() {
        analysisExecutor.shutdown()
        detector.close()
        super.onDestroy()
    }

    companion object {
        private const val ARG_TITLE = "arg_title"
        fun newInstance(title: String) =
            MainFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_TITLE, title)
                }
            }
    }
}
