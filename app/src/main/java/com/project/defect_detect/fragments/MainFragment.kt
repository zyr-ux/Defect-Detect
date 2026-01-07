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
import com.project.defect_detect.utils.YOLO11TFLiteDetector
import com.project.defect_detect.utils.Detection
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainFragment : Fragment() {

    private var _binding: FragmentMainBinding? = null
    private val binding get() = _binding!!

    private lateinit var permissionsHandler: PermissionHandler
    private lateinit var tfliteDetector: YOLO11TFLiteDetector
    private lateinit var analysisExecutor: ExecutorService

    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var imageAnalyzer: ImageAnalysis? = null
    private var recording: Recording? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private var isVideoMode = false
    private val mainExecutor by lazy { ContextCompat.getMainExecutor(requireContext()) }

    private var frameCounter = 0
    private val PROCESS_EVERY_N_FRAMES = 2

    private val timerHandler = Handler(Looper.getMainLooper())
    private var elapsedSeconds = 0

    private val timerRunnable = object : Runnable {
        override fun run() {
            elapsedSeconds++
            val m = elapsedSeconds / 60
            val s = elapsedSeconds % 60
            binding.timerText.text = String.format(Locale.US, "%02d:%02d", m, s)
            timerHandler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isVideoMode = requireArguments().getString(ARG_TITLE).equals("Video", true)
        tfliteDetector = YOLO11TFLiteDetector(requireContext())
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

    @androidx.camera.view.TransformExperimental
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        permissionsHandler = PermissionHandler(this, requireActivity())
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

    @androidx.camera.view.TransformExperimental
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(requireContext())
        future.addListener({
            cameraProvider = future.get()
            bindUseCases()
        }, mainExecutor)
    }

    @androidx.camera.view.TransformExperimental
    private fun bindUseCases() {
        val provider = cameraProvider ?: return
        provider.unbindAll()

        val rotation = binding.previewView.display?.rotation ?: android.view.Surface.ROTATION_0

        val preview = Preview.Builder()
            .setTargetRotation(rotation)
            .build().also {
                it.setSurfaceProvider(binding.previewView.surfaceProvider)
            }

        imageAnalyzer = ImageAnalysis.Builder()
            .setTargetRotation(rotation)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888) // REQUIRED
            .build().also {
                it.setAnalyzer(analysisExecutor, ::processImageProxy)
            }

        val group = UseCaseGroup.Builder()
            .addUseCase(preview)
            .addUseCase(imageAnalyzer!!)

        if (!isVideoMode) {
            imageCapture = ImageCapture.Builder()
                .setTargetRotation(rotation)
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()
            group.addUseCase(imageCapture!!)
        } else {
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.FHD))
                .build()
            videoCapture = VideoCapture.withOutput(recorder)
            group.addUseCase(videoCapture!!)
        }

        binding.previewView.viewPort?.let { group.setViewPort(it) }

        provider.bindToLifecycle(
            viewLifecycleOwner,
            CameraSelector.DEFAULT_BACK_CAMERA,
            group.build()
        )
    }

    @androidx.camera.view.TransformExperimental
    private fun processImageProxy(imageProxy: ImageProxy) {

        frameCounter++
        if (frameCounter % PROCESS_EVERY_N_FRAMES != 0) {
            imageProxy.close()
            return
        }

        // 🔥 Direct ImageProxy inference (no Bitmap)
        val detections = tfliteDetector.detect(imageProxy)

        val sourceTransform =
            ImageProxyTransformFactory().getOutputTransform(imageProxy)

        activity?.runOnUiThread {
            val previewTransform =
                binding.previewView.outputTransform ?: return@runOnUiThread

            val transform = CoordinateTransform(sourceTransform, previewTransform)

            val boxes = detections
                .filter { it.classIndex == 67 }
                .map {
                    RectF(it.box).also(transform::mapRect)
                }

            if (boxes.isNotEmpty()) {
                binding.boundingBoxOverlay.updateDetections(
                    boxes.map { rect -> Detection(rect, 1f, 67) }
                )
            } else {
                binding.boundingBoxOverlay.clear()
            }
        }

        imageProxy.close()
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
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

        capture.takePicture(options, mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onError(exception: ImageCaptureException) {
                    Toast.makeText(requireContext(), "Save failed", Toast.LENGTH_SHORT).show()
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    Toast.makeText(requireContext(), "Photo saved", Toast.LENGTH_SHORT).show()
                }
            })
    }

    private fun startRecording() {
        if (recording != null) return
        val video = videoCapture ?: return

        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(System.currentTimeMillis())

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "VID_$name")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Defect-Detect")
        }

        val options = MediaStoreOutputOptions.Builder(
            requireActivity().contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build()

        var pending = video.output.prepareRecording(requireContext(), options)

        if (permissionsHandler.isGranted(Manifest.permission.RECORD_AUDIO)) {
            try {
                pending = pending.withAudioEnabled()
            } catch (e: SecurityException) {
                Log.e("MainFragment", "Audio permission denied", e)
            }
        }

        recording = pending.start(mainExecutor) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    elapsedSeconds = 0
                    binding.timerText.visibility = View.VISIBLE
                    binding.recordButton.visibility = View.GONE
                    binding.stopButton.visibility = View.VISIBLE
                    timerHandler.postDelayed(timerRunnable, 1000)
                }

                is VideoRecordEvent.Finalize -> {
                    stopTimerUI()
                    recording = null
                    updateControlsVisibility()
                }
            }
        }
    }

    private fun stopRecording() {
        recording?.stop()
        recording = null
    }

    private fun updateControlsVisibility() {
        val recordingActive = recording != null
        binding.captureButton.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        binding.recordButton.visibility =
            if (isVideoMode && !recordingActive) View.VISIBLE else View.GONE
        binding.stopButton.visibility = if (recordingActive) View.VISIBLE else View.GONE
        binding.timerText.visibility = if (recordingActive) View.VISIBLE else View.GONE
    }

    private fun stopTimerUI() {
        timerHandler.removeCallbacks(timerRunnable)
        binding.timerText.visibility = View.GONE
    }

    override fun onDestroyView() {
        recording?.close()
        analysisExecutor.shutdown()
        tfliteDetector.close()
        cameraProvider?.unbindAll()
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_TITLE = "arg_title"
        fun newInstance(title: String) =
            MainFragment().apply {
                arguments = Bundle().apply { putString(ARG_TITLE, title) }
            }
    }
}
