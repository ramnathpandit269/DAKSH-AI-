package com.daksh.assistant.vision

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.daksh.assistant.brain.DakshAction
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.data.SecurePrefsManager
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.voice.FillerVoiceEngine
import com.example.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

object CameraVisionHelper {

    const val EXTRA_LENS = "lens"
    const val EXTRA_PROMPT = "prompt"
    const val LENS_FRONT = "FRONT"
    const val LENS_BACK = "BACK"
    const val MAX_IMAGE_WIDTH_PX = 768
    const val JPEG_QUALITY = 70

    private val FRONT_KEYWORDS = listOf(
        "front",
        "selfie",
        "चेहरा",
        "मैं कैसा",
        "मेरा चेहरा",
        "सेल्फी",
        "फ्रंट",
    )

    private val _latestResult = MutableStateFlow<DakshAction?>(null)
    val latestResult: StateFlow<DakshAction?> = _latestResult.asStateFlow()

    fun publishResult(action: DakshAction) {
        _latestResult.value = action
    }

    fun resolveLens(target: String, prompt: String = ""): String {
        val combined = "$target $prompt".lowercase()
        return if (FRONT_KEYWORDS.any { combined.contains(it) }) {
            LENS_FRONT
        } else {
            LENS_BACK
        }
    }

    fun launchCapture(context: Context, lens: String, prompt: String) {
        val safeLens = if (lens.equals(LENS_FRONT, ignoreCase = true)) LENS_FRONT else LENS_BACK
        val intent = Intent(context, CameraCaptureActivity::class.java).apply {
            putExtra(EXTRA_LENS, safeLens)
            putExtra(EXTRA_PROMPT, prompt)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        context.startActivity(intent)
    }

    fun decodeRotateAndCompress(
        file: File,
        rotationDegrees: Int,
        maxWidth: Int = MAX_IMAGE_WIDTH_PX,
        quality: Int = JPEG_QUALITY,
    ): ByteArray {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)

        var sampleSize = 1
        while (boundsOpts.outWidth / sampleSize > maxWidth * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            ?: return ByteArray(0)

        val rotated = rotateBitmapIfNeeded(decoded, rotationDegrees)
        if (rotated !== decoded) {
            decoded.recycle()
        }

        val scaled = if (rotated.width > maxWidth) {
            val ratio = maxWidth.toFloat() / rotated.width.toFloat()
            val targetHeight = (rotated.height * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(rotated, maxWidth, targetHeight, true)
        } else {
            rotated
        }

        return ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (scaled !== rotated) scaled.recycle()
            rotated.recycle()
            out.toByteArray()
        }
    }

    private fun rotateBitmapIfNeeded(bitmap: Bitmap, rotationDegrees: Int): Bitmap {
        val normalized = ((rotationDegrees % 360) + 360) % 360
        if (normalized == 0) return bitmap
        val matrix = Matrix().apply { postRotate(normalized.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}

class CameraCaptureActivity : ComponentActivity() {

    private lateinit var prefsManager: SecurePrefsManager
    private lateinit var brainClient: GeminiBrainClient
    private lateinit var voiceEngine: FillerVoiceEngine
    private lateinit var cameraExecutor: ExecutorService

    private lateinit var previewView: PreviewView
    private lateinit var statusDotView: View
    private lateinit var statusTextView: TextView
    private lateinit var replyTextView: TextView

    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var activeTempFile: File? = null
    private var captureFlowJob: Job? = null
    private var hasCapturedOnce = false

    private var requestedLens: String = CameraVisionHelper.LENS_BACK
    private var userPrompt: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestedLens = intent.getStringExtra(CameraVisionHelper.EXTRA_LENS)
            ?.takeIf { it.equals(CameraVisionHelper.LENS_FRONT, ignoreCase = true) }
            ?: CameraVisionHelper.LENS_BACK
        userPrompt = intent.getStringExtra(CameraVisionHelper.EXTRA_PROMPT)
            ?.trim()
            ?.ifBlank { null }
            ?: getString(R.string.default_vision_prompt)

        prefsManager = SecurePrefsManager(this)
        brainClient = GeminiBrainClient(prefsManager)
        voiceEngine = FillerVoiceEngine(this)
        cameraExecutor = Executors.newSingleThreadExecutor()

        setContentView(buildCompactHudLayout())

        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            val msg = getString(R.string.camera_permission_required_msg, UserPrefs.getUserTitle(this))
            updateStatus("अनुमति आवश्यक", COLOR_DANGER)
            replyTextView.text = msg
            CameraVisionHelper.publishResult(
                DakshAction(
                    replyHi = msg,
                    action = GeminiBrainClient.ACTION_CAMERA_VISION,
                    target = requestedLens,
                    needsConfirm = false,
                ),
            )
            voiceEngine.speakFinal(msg)
            scheduleClose(delayMs = 3000L)
            return
        }

        startCameraAndCaptureOnce()
    }

    private fun buildCompactHudLayout(): View {
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(20), dp(48), dp(20), dp(24))
        }

        val glowBorder = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(COLOR_CYAN, COLOR_BLUE),
            ).apply {
                cornerRadius = dp(18).toFloat()
            }
            val p = dp(2)
            setPadding(p, p, p, p)
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(COLOR_HUD_BG)
            }
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        glowBorder.addView(
            card,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val title = TextView(this).apply {
            val lensLabel = if (requestedLens == CameraVisionHelper.LENS_FRONT) "FRONT" else "BACK"
            text = "दक्ष दृष्टि · $lensLabel"
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, 0)
        }
        statusDotView = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_AMBER)
            }
        }
        statusRow.addView(statusDotView, LinearLayout.LayoutParams(dp(8), dp(8)))
        statusTextView = TextView(this).apply {
            text = "फोकस हो रहा है..."
            setTextColor(COLOR_AMBER)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(6), 0, 0, 0)
        }
        statusRow.addView(statusTextView)
        titleCol.addView(title)
        titleCol.addView(statusRow)
        header.addView(
            titleCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(COLOR_TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
            contentDescription = "Close camera vision"
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(COLOR_INPUT_BG)
                setStroke(dp(1), COLOR_BORDER_SUBTLE)
            }
            setOnClickListener { finish() }
        }
        header.addView(closeBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        card.addView(header)

        // Compact Camera Preview
        val previewFrame = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(COLOR_VOID)
                setStroke(dp(1), COLOR_CYAN_DIM)
            }
            clipToOutline = true
        }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        previewFrame.addView(
            previewView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        card.addView(
            previewFrame,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(210),
            ).apply {
                setMargins(0, dp(10), 0, dp(10))
            },
        )

        // Vision Reply Box
        val replyScroll = ScrollView(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(COLOR_REPLY_BG)
                setStroke(dp(1), COLOR_CYAN_DIM)
            }
        }
        replyTextView = TextView(this).apply {
            text = "देख रहा हूँ ${UserPrefs.getUserTitle(this@CameraCaptureActivity)}..."
            setTextColor(COLOR_TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        replyScroll.addView(replyTextView)
        card.addView(
            replyScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(88),
            ),
        )

        root.addView(
            glowBorder,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )
        return root
    }

    private fun startCameraAndCaptureOnce() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener(
            {
                try {
                    val provider = providerFuture.get()
                    cameraProvider = provider
                    provider.unbindAll()

                    val preferredSelector = if (requestedLens == CameraVisionHelper.LENS_FRONT) {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    } else {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    }
                    val fallbackSelector = if (requestedLens == CameraVisionHelper.LENS_FRONT) {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    } else {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    }

                    val selectedCamera = when {
                        provider.hasCamera(preferredSelector) -> preferredSelector
                        provider.hasCamera(fallbackSelector) -> fallbackSelector
                        else -> {
                            handleFatalFailure("${UserPrefs.getUserTitle(this)}, इस डिवाइस पर कैमरा उपलब्ध नहीं है।")
                            return@addListener
                        }
                    }

                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val capture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build()
                    imageCapture = capture

                    provider.bindToLifecycle(this, selectedCamera, preview, capture)

                    // Wait ~1s for autofocus/exposure settle, then take ONE snapshot
                    captureFlowJob = lifecycleScope.launch {
                        delay(AUTOFOCUS_DELAY_MS)
                        if (!hasCapturedOnce && !isFinishing && !isDestroyed) {
                            hasCapturedOnce = true
                            captureSingleSnapshot(capture)
                        }
                    }
                } catch (e: Exception) {
                    handleFatalFailure("${UserPrefs.getUserTitle(this)}, कैमरा शुरू नहीं हो सका: ${e.localizedMessage ?: "error"}")
                }
            },
            ContextCompat.getMainExecutor(this),
        )
    }

    private fun captureSingleSnapshot(capture: ImageCapture) {
        val watchingMsg = "देख रहा हूँ ${UserPrefs.getUserTitle(this)}..."
        updateStatus(watchingMsg, COLOR_CYAN)
        if (voiceEngine.isFillerEnabled()) {
            voiceEngine.speakFinal(watchingMsg)
        }

        val tempFile = File.createTempFile("daksh_vision_", ".jpg", cacheDir)
        activeTempFile = tempFile
        val outputOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()

        capture.takePicture(
            outputOptions,
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    // Unbind camera immediately after single snapshot (never stream 24x7)
                    runOnUiThread {
                        try {
                            cameraProvider?.unbindAll()
                        } catch (_: Exception) {
                            // Ignore unbind error.
                        }
                    }

                    lifecycleScope.launch {
                        val rotation = previewView.display?.rotation?.let {
                            when (it) {
                                android.view.Surface.ROTATION_90 -> 90
                                android.view.Surface.ROTATION_180 -> 180
                                android.view.Surface.ROTATION_270 -> 270
                                else -> 0
                            }
                        } ?: 0
                        val jpegBytes = withContext(Dispatchers.IO) {
                            try {
                                val exifRotation = readExifRotationDegrees(tempFile, rotation)
                                CameraVisionHelper.decodeRotateAndCompress(
                                    file = tempFile,
                                    rotationDegrees = exifRotation,
                                )
                            } catch (_: Exception) {
                                ByteArray(0)
                            } finally {
                                // Delete temp file immediately — never save to gallery
                                if (tempFile.exists()) {
                                    tempFile.delete()
                                }
                                activeTempFile = null
                            }
                        }

                        if (jpegBytes.isEmpty()) {
                            handleFatalFailure("${UserPrefs.getUserTitle(this@CameraCaptureActivity)}, फ़ोटो प्रोसेस नहीं हो पाई। कृपया फिर प्रयास करें।")
                            return@launch
                        }

                        analyzeWithGemini(jpegBytes)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    if (tempFile.exists()) tempFile.delete()
                    activeTempFile = null
                    runOnUiThread {
                        handleFatalFailure(
                            "${UserPrefs.getUserTitle(this@CameraCaptureActivity)}, फ़ोटो कैप्चर नहीं हो पाई: ${exception.localizedMessage ?: "error"}",
                        )
                    }
                }
            },
        )
    }

    private suspend fun analyzeWithGemini(jpegBytes: ByteArray) {
        voiceEngine.startFillerTimer()
        brainClient.askDakshWithImage(
            userText = userPrompt,
            jpegBytes = jpegBytes,
            onStatus = { status ->
                if (status == GeminiBrainClient.STATUS_RETRYING) {
                    updateStatus("फिर से प्रयास...", COLOR_AMBER)
                    voiceEngine.speakRetryFiller()
                } else {
                    updateStatus("सोच रहा हूँ...", COLOR_CYAN)
                }
            },
            onResult = { action ->
                updateStatus("उत्तर तैयार", COLOR_EMERALD)
                replyTextView.text = action.replyHi
                CameraVisionHelper.publishResult(action)
                voiceEngine.speakFinal(action.replyHi)

                val estimatedSpeakMs = (action.replyHi.length * 75L).coerceIn(3800L, 10000L)
                scheduleClose(estimatedSpeakMs)
            },
        )
    }

    private fun readExifRotationDegrees(file: File, fallbackDegrees: Int): Int =
        try {
            val exif = android.media.ExifInterface(file.absolutePath)
            when (
                exif.getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL,
                )
            ) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (_: Throwable) {
            fallbackDegrees
        }

    private fun handleFatalFailure(message: String) {
        updateStatus("त्रुटि", COLOR_DANGER)
        replyTextView.text = message
        CameraVisionHelper.publishResult(
            DakshAction(
                replyHi = message,
                action = GeminiBrainClient.ACTION_CAMERA_VISION,
                target = requestedLens,
                needsConfirm = false,
            ),
        )
        voiceEngine.speakFinal(message)
        scheduleClose(delayMs = 3200L)
    }

    private fun scheduleClose(delayMs: Long) {
        lifecycleScope.launch {
            delay(delayMs)
            if (!isFinishing && !isDestroyed) {
                finish()
            }
        }
    }

    private fun updateStatus(text: String, color: Int) {
        statusTextView.text = text
        statusTextView.setTextColor(color)
        (statusDotView.background as? GradientDrawable)?.setColor(color)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        ).toInt()

    override fun onDestroy() {
        captureFlowJob?.cancel()
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
            // Ignore cleanup failure.
        }
        activeTempFile?.let { file ->
            if (file.exists()) file.delete()
        }
        activeTempFile = null
        if (::voiceEngine.isInitialized) {
            voiceEngine.release()
        }
        if (::cameraExecutor.isInitialized) {
            cameraExecutor.shutdown()
        }
        super.onDestroy()
    }

    companion object {
        private const val AUTOFOCUS_DELAY_MS = 1000L

        private val COLOR_VOID = Color.parseColor("#050811")
        private val COLOR_HUD_BG = Color.parseColor("#F40A1122")
        private val COLOR_INPUT_BG = Color.parseColor("#060B16")
        private val COLOR_REPLY_BG = Color.parseColor("#1800F3FF")
        private val COLOR_CYAN = Color.parseColor("#00F3FF")
        private val COLOR_CYAN_DIM = Color.parseColor("#6600F3FF")
        private val COLOR_BLUE = Color.parseColor("#2563EB")
        private val COLOR_EMERALD = Color.parseColor("#10B981")
        private val COLOR_AMBER = Color.parseColor("#F59E0B")
        private val COLOR_DANGER = Color.parseColor("#EF4444")
        private val COLOR_BORDER_SUBTLE = Color.parseColor("#3300F3FF")
        private val COLOR_TEXT_PRIMARY = Color.parseColor("#E6F4FF")
        private val COLOR_TEXT_SECONDARY = Color.parseColor("#8BA3C7")
    }
}
