package com.project.defect_detect.fragments

import android.Manifest
import android.content.ContentValues
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.PendingRecording
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.project.defect_detect.databinding.FragmentMainBinding
import com.project.defect_detect.utils.PermissionHandler
import java.text.SimpleDateFormat
import java.util.Locale

class MainFragment : Fragment() {
    private var _binding: FragmentMainBinding? = null
    private val binding get() = _binding!!

    private lateinit var permissionsHandler: PermissionHandler

    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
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

    override fun onPause() {
        super.onPause()
        if (recording != null) {
            stopRecording()
        }
    }

    private fun setupButtons() {
        binding.captureButton.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            Toast.makeText(requireActivity(),"Pic saved to Photos/Defect-Detect", Toast.LENGTH_SHORT).show()
            takePhoto()
        }
        binding.recordButton.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            startRecording()
        }
        binding.stopButton.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            Toast.makeText(requireActivity(),"Vid saved to Photos/Defect-Detect", Toast.LENGTH_SHORT).show()
            stopRecording()
        }
    }

    private fun updateControlsVisibility() {
        if (_binding == null) return
        binding.captureButton.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        val isRecording = recording != null
        binding.recordButton.visibility = if (isVideoMode && !isRecording) View.VISIBLE else View.GONE
        binding.stopButton.visibility = if (isVideoMode && isRecording) View.VISIBLE else View.GONE
        binding.timerText.visibility = if (isVideoMode && isRecording) View.VISIBLE else View.GONE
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

        val preview = Preview.Builder()
            .setTargetRotation(rotation)
            .build().also {
                it.setSurfaceProvider(binding.previewView.surfaceProvider)
            }

        val cameraSelector = androidx.camera.core.CameraSelector.DEFAULT_BACK_CAMERA

        if (!isVideoMode) {
            imageCapture = ImageCapture.Builder()
                .setTargetRotation(rotation)
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()
            videoCapture = null
            provider.bindToLifecycle(viewLifecycleOwner, cameraSelector, preview, imageCapture)
        } else {
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.higherQualityOrLowerThan(Quality.HD)))
                .build()
            videoCapture = VideoCapture.withOutput(recorder)
            imageCapture = null
            provider.bindToLifecycle(viewLifecycleOwner, cameraSelector, preview, videoCapture)
        }
        updateControlsVisibility()
    }

    private fun takePhoto() {
        val imageCapture = imageCapture ?: return
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_" + name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Defect-Detect")
        }
        val outputOptions = ImageCapture.OutputFileOptions.Builder(
            requireActivity().contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues
        ).build()
        imageCapture.takePicture(outputOptions, mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onError(exception: ImageCaptureException) {}
            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {}
        })
    }

    private fun startRecording() {
        if (recording != null) return
        val videoCapture = videoCapture ?: return
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "VID_" + name)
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
                is androidx.camera.video.VideoRecordEvent.Start -> {
                    elapsedSeconds = 0
                    binding.timerText.text = "00:00"
                    binding.timerText.visibility = View.VISIBLE
                    binding.stopButton.visibility = View.VISIBLE
                    timerHandler.postDelayed(timerRunnable, 1000)
                }
                is androidx.camera.video.VideoRecordEvent.Finalize -> {
                    stopTimerUI()
                    recording = null
                    updateControlsVisibility()
                }
                else -> {}
            }
        }
        updateControlsVisibility()
    }

    private fun stopRecording() {
        val currentRecording = recording ?: return
        currentRecording.stop()
        recording = null
        stopTimerUI()
        updateControlsVisibility()
    }

    private fun stopTimerUI() {
        timerHandler.removeCallbacks(timerRunnable)
        if (_binding != null) {
            binding.timerText.visibility = View.GONE
            binding.stopButton.visibility = View.GONE
        }
    }

    override fun onDestroyView() {
        recording?.close()
        recording = null
        cameraProvider?.unbindAll()
        _binding = null
        super.onDestroyView()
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
