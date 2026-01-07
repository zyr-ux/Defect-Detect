package com.project.defect_detect.fragments

import android.Manifest
import android.content.ContentValues
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.video.VideoCapture
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.project.defect_detect.databinding.FragmentMainBinding
import com.project.defect_detect.utils.PermissionHandler
import com.project.defect_detect.utils.YOLO11Detector
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainFragment : Fragment() {
    private var _binding: FragmentMainBinding? = null
    private val binding get() = _binding!!

    private lateinit var permissionsHandler: PermissionHandler
    private lateinit var detector: YOLO11Detector
    private lateinit var analysisExecutor: ExecutorService

    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var imageAnalyzer: ImageAnalysis? = null
    private var recording: Recording? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private var isVideoMode = false

    private val mainExecutor by lazy { ContextCompat.getMainExecutor(requireContext()) }

    private val timerHandler = Handler(Looper.getMainLooper())
    private var elapsedSeconds = 0
    private val timerRunnable = object : Runnable {
        override fun run() {
            elapsedSeconds += 1
            val m = elapsedSeconds / 60
            val s = elapsedSeconds % 60
            binding.timerText.text = String.format(Locale.US, "%02d:%02d", m, s)
            timerHandler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = requireArguments().getString(ARG_TITLE).orEmpty()
        isVideoMode = mode.equals("Video", ignoreCase = true)

        // Initialize detector and background executor
        detector = YOLO11Detector(requireContext())
        analysisExecutor = Executors.newSingleThreadExecutor()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentMainBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        permissionsHandler = PermissionHandler(caller = this, context = requireActivity())
        setupButtons()
        updateControlsVisibility()

        permissionsHandler.request(Manifest.permission.CAMERA) {
            granted { startCamera() }
        }

        if (isVideoMode && !permissionsHandler.isGranted(Manifest.permission.RECORD_AUDIO)) {
            permissionsHandler.request(Manifest.permission.RECORD_AUDIO) {}
        }
    }

    private fun setupButtons() {
        binding.captureButton.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            takePhoto()
        }
        binding.recordButton.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            startRecording()
        }
        binding.stopButton.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            stopRecording()
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(requireContext())
        cameraProviderFuture.addListener({
            cameraProvider = cameraProviderFuture.get()
            bindUseCases()
        }, mainExecutor)
    }

    private fun bindUseCases() {
        val provider = cameraProvider ?: return
        provider.unbindAll()

        val rotation = binding.previewView.display?.rotation ?: android.view.Surface.ROTATION_0
        val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

        // 1. Preview
        val preview = Preview.Builder()
            .setTargetRotation(rotation)
            .build().also {
                it.setSurfaceProvider(binding.previewView.surfaceProvider)
            }

        // 2. Image Analysis
        imageAnalyzer = ImageAnalysis.Builder()
            .setTargetRotation(rotation)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
            .also {
                it.setAnalyzer(analysisExecutor) { imageProxy ->
                    processImageProxy(imageProxy)
                }
            }

        // 3. Setup UseCaseGroup with ViewPort for alignment
        val useCaseGroupBuilder = UseCaseGroup.Builder()
            .addUseCase(preview)
            .addUseCase(imageAnalyzer!!)

        if (!isVideoMode) {
            imageCapture = ImageCapture.Builder()
                .setTargetRotation(rotation)
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()
            useCaseGroupBuilder.addUseCase(imageCapture!!)
        } else {
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.higherQualityOrLowerThan(Quality.HD)))
                .build()
            videoCapture = VideoCapture.withOutput(recorder)
            useCaseGroupBuilder.addUseCase(videoCapture!!)
        }

        // Apply ViewPort from PreviewView (handles center-crop logic)
        binding.previewView.viewPort?.let {
            useCaseGroupBuilder.setViewPort(it)
        }

        try {
            provider.bindToLifecycle(viewLifecycleOwner, cameraSelector, useCaseGroupBuilder.build())
        } catch (exc: Exception) {
            Log.e("MainFragment", "Use case binding failed", exc)
        }

        updateControlsVisibility()
    }

    private fun processImageProxy(imageProxy: ImageProxy) {
        // --- BACKGROUND THREAD ---
        val bitmap = imageProxy.toBitmap()
        val rawDetections = detector.detect(bitmap)

        // Capture metadata needed for coordinate transformation while Proxy is still valid
        val proxyWidth = imageProxy.width
        val proxyHeight = imageProxy.height
        val sourceTransform = ImageProxyTransformFactory().getOutputTransform(imageProxy)

        // --- SWITCH TO MAIN THREAD FOR UI ---
        activity?.runOnUiThread {
            val previewView = _binding?.previewView ?: return@runOnUiThread
            val targetTransform = previewView.outputTransform

            if (targetTransform != null) {
                val coordinateTransform = CoordinateTransform(sourceTransform, targetTransform)

                val phoneDetections = rawDetections.filter { it.label == 67 }.map { detection ->
                    // Map from 640x640 model space to ImageProxy space
                    val scaleX = proxyWidth / 640f
                    val scaleY = proxyHeight / 640f

                    val mappedBox = RectF(
                        detection.box.left * scaleX,
                        detection.box.top * scaleY,
                        detection.box.right * scaleX,
                        detection.box.bottom * scaleY
                    )

                    // Transform from ImageProxy space to Screen/PreviewView space
                    coordinateTransform.mapRect(mappedBox)

                    YOLO11Detector.Detection(mappedBox, detection.confidence, detection.label)
                }

                // Update UI Overlay
                if (phoneDetections.isNotEmpty()) {
                    binding.boundingBoxOverlay.updateDetections(phoneDetections)
                } else {
                    binding.boundingBoxOverlay.clear()
                }
            }
        }

        // Important: Close the proxy on the background thread
        imageProxy.close()
    }

    private fun takePhoto() {
        val imageCapture = imageCapture ?: return
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_$name")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Defect-Detect")
        }
        val outputOptions = ImageCapture.OutputFileOptions.Builder(
            requireActivity().contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues
        ).build()

        imageCapture.takePicture(outputOptions, mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onError(exception: ImageCaptureException) {
                Toast.makeText(requireContext(), "Error saving photo", Toast.LENGTH_SHORT).show()
            }
            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                Toast.makeText(requireContext(), "Photo saved to Gallery", Toast.LENGTH_SHORT).show()
            }
        })
    }

    private fun startRecording() {
        if (recording != null) return
        val videoCapture = videoCapture ?: return
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "VID_$name")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Defect-Detect")
        }
        val mediaStoreOutput = MediaStoreOutputOptions
            .Builder(requireActivity().contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(contentValues)
            .build()

        var pending: PendingRecording = videoCapture.output.prepareRecording(requireContext(), mediaStoreOutput)
        if (permissionsHandler.isGranted(Manifest.permission.RECORD_AUDIO)) {
            pending = pending.withAudioEnabled()
        }

        recording = pending.start(mainExecutor) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    elapsedSeconds = 0
                    binding.timerText.text = "00:00"
                    binding.timerText.visibility = View.VISIBLE
                    binding.stopButton.visibility = View.VISIBLE
                    binding.recordButton.visibility = View.GONE
                    timerHandler.postDelayed(timerRunnable, 1000)
                }
                is VideoRecordEvent.Finalize -> {
                    stopTimerUI()
                    recording = null
                    updateControlsVisibility()
                    if (!event.hasError()) {
                        Toast.makeText(requireContext(), "Video saved", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun stopRecording() {
        recording?.stop()
        recording = null
    }

    private fun updateControlsVisibility() {
        if (_binding == null) return
        val isRecording = recording != null

        binding.captureButton.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        binding.recordButton.visibility = if (isVideoMode && !isRecording) View.VISIBLE else View.GONE
        binding.stopButton.visibility = if (isRecording) View.VISIBLE else View.GONE
        binding.timerText.visibility = if (isRecording) View.VISIBLE else View.GONE
    }

    private fun stopTimerUI() {
        timerHandler.removeCallbacks(timerRunnable)
        if (_binding != null) {
            binding.timerText.visibility = View.GONE
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        recording?.close()
        recording = null
        analysisExecutor.shutdown()
        cameraProvider?.unbindAll()
        _binding = null
    }

    companion object {
        private const val ARG_TITLE = "arg_title"
        fun newInstance(title: String): MainFragment {
            val fragment = MainFragment()
            fragment.arguments = Bundle().apply { putString(ARG_TITLE, title) }
            return fragment
        }
    }
}