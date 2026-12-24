package co.uk.cameratranslator

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.app.AlertDialog
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.RecognitionListener
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {
    private lateinit var preview: PreviewView
    private lateinit var capturedView: ImageView
    private lateinit var translated: TextView
    private lateinit var statusView: TextView
    private lateinit var zoomWide: MaterialButton
    private lateinit var zoomNormal: MaterialButton
    private lateinit var zoomTele: MaterialButton
    private var captureUseCase: ImageCapture? = null
    private var previewUseCase: Preview? = null
    private data class WideLens(val logicalCameraId: String, val physicalCameraId: String, val focalLength: Float)
    private var wideLens: WideLens? = null
    private lateinit var sourceLanguageLabel: TextView
    private var detectedSourceLanguage: String? = null
    private var lastSourceText: String = ""
    private var activeCamera: Camera? = null
    private var bitmap: Bitmap? = null
    private var translator: Translator? = null
    private var tts: TextToSpeech? = null
    private var lastTranslation: String = ""
    private var speechRecognizer: SpeechRecognizer? = null
    private var voiceTranslator: Translator? = null
    private var voiceSourceLanguage = "es"
    private var voiceReverseDirection = false
    private var voiceOriginal = ""
    private var voiceTranslated = ""
    private var continuousListening = false
    private var voiceListening = false
    private var voiceContinuousMode = false
    private val voiceHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else status("Camera permission is required.")
    }
    private val gallery = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) try {
            val image = if (Build.VERSION.SDK_INT >= 28) {
                val source = android.graphics.ImageDecoder.createSource(contentResolver, uri)
                android.graphics.ImageDecoder.decodeBitmap(source)
            } else {
                @Suppress("DEPRECATION")
                MediaStore.Images.Media.getBitmap(contentResolver, uri)
            }
            showImage(image)
            translate(image)
        } catch (e: Exception) { status("Could not open image: ${e.localizedMessage}") }
    }

    private val audioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoiceSession(voiceContinuousMode) else voiceStatus("Microphone permission is required for voice translation.")
    }

    private val splashHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val showHomeAfterSplash = Runnable { showHome() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        showSplashScreen()
    }

    private fun showSplashScreen() {
        val preferences = getSharedPreferences("camera_translator_splash", MODE_PRIVATE)
        val nextIndex = preferences.getInt("next_image", 0).coerceIn(0, 2)
        val splashImages = intArrayOf(
            R.drawable.splash_travel,
            R.drawable.splash_global,
            R.drawable.splash_explorer
        )
        setContentView(R.layout.page_splash)
        findViewById<ImageView>(R.id.splashImageView).setImageResource(splashImages[nextIndex])
        preferences.edit().putInt("next_image", (nextIndex + 1) % splashImages.size).apply()
        splashHandler.removeCallbacks(showHomeAfterSplash)
        splashHandler.postDelayed(showHomeAfterSplash, 2500L)
    }

    private fun setVersionStamp(viewId: Int) {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
        findViewById<TextView>(viewId)?.text = "v${info.versionName ?: "unknown"}"
    }

    private fun stopCameraAndReturnHome() {
        tts?.stop()
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try { future.get().unbindAll() } catch (_: Exception) {}
            showHome()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun showHome() {
        stopVoiceSession()
        speechRecognizer?.destroy()
        speechRecognizer = null
        setContentView(R.layout.page_home)
        setVersionStamp(R.id.versionStamp)
        findViewById<MaterialButton>(R.id.openCameraButton).setOnClickListener { showCamera() }
        findViewById<MaterialButton>(R.id.openVoiceButton).setOnClickListener { showVoice() }
        findViewById<MaterialButton>(R.id.openExplorerButton).setOnClickListener {
            startActivity(Intent(this, TouristExplorerActivity::class.java))
        }
    }

    private fun showCamera() {
        setContentView(R.layout.activity_main)
        setVersionStamp(R.id.versionStamp)
        preview = findViewById(R.id.previewView)
        capturedView = findViewById(R.id.capturedImage)
        translated = findViewById(R.id.translationText)
        statusView = findViewById(R.id.statusText)
        zoomWide = findViewById(R.id.zoomWideButton)
        zoomWide.text = "0.6×\nChecking…"
        zoomWide.isEnabled = false
        zoomWide.text = "0.6×\nChecking…"
        zoomWide.isEnabled = false
        zoomNormal = findViewById(R.id.zoomNormalButton)
        zoomTele = findViewById(R.id.zoomTeleButton)
        sourceLanguageLabel = findViewById(R.id.sourceLanguageLabel)
        findViewById<MaterialButton>(R.id.captureButton).setOnClickListener { capture() }
        findViewById<MaterialButton>(R.id.galleryButton).setOnClickListener { gallery.launch("image/*") }
        findViewById<MaterialButton>(R.id.saveButton).setOnClickListener { saveOriginal() }
        findViewById<MaterialButton>(R.id.retakeButton).setOnClickListener { retake() }
        findViewById<MaterialButton>(R.id.copyButton).setOnClickListener {
            if (lastTranslation.isNotBlank()) {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Translation", lastTranslation))
                Toast.makeText(this, "Translation copied", Toast.LENGTH_SHORT).show()
            } else status("Translate some text first.")
        }
        findViewById<MaterialButton>(R.id.sourceSpeakButton).setOnClickListener { speakSourceText() }
        findViewById<MaterialButton>(R.id.englishSpeakButton).setOnClickListener { speakTranslation() }
        updateCameraTranslationLanguageLabel("en")
        findViewById<MaterialButton>(R.id.stopButton).setOnClickListener {
            tts?.stop()
            status("Audio playback stopped.")
        }
        zoomWide.setOnClickListener {
            if (wideLens != null) {
                switchToWideCamera()
            } else {
                val state = activeCamera?.cameraInfo?.zoomState?.value
                if (state != null && state.minZoomRatio <= 0.6f && state.maxZoomRatio >= 0.6f) {
                    setZoom(0.6f)
                    status("Testing 0.6× through CameraX zoom control. Check whether the view becomes genuinely wider.")
                } else {
                    showCameraDiagnostics()
                }
            }
        }
        zoomNormal.setOnClickListener { switchToNormalCamera() }
        zoomTele.setOnClickListener { setZoom(2.0f) }

        findViewById<View>(R.id.homeBackButton).setOnClickListener { stopCameraAndReturnHome() }
        findViewById<TextView>(R.id.appTitleHomeButton).setOnClickListener { stopCameraAndReturnHome() }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else permission.launch(Manifest.permission.CAMERA)
    }

    private var detectedTurnLanguage = "und"
    private var voiceRecognitionIntent: Intent? = null

    private fun showVoice() {
        setContentView(R.layout.page_voice)
        setVersionStamp(R.id.versionStamp)
        updateVoiceLanguageLabels()
        findViewById<MaterialButton>(R.id.voiceBackButton).setOnClickListener {
            stopVoiceSession()
            showHome()
        }
        findViewById<MaterialButton>(R.id.voiceSourceButton).setOnClickListener {
            voiceSourceLanguage = if (voiceSourceLanguage == "es") "pt" else "es"
            updateVoiceLanguageLabels()
        }
        findViewById<MaterialButton>(R.id.voiceSwapButton).setOnClickListener {
            voiceReverseDirection = !voiceReverseDirection
            updateVoiceLanguageLabels()
        }
        findViewById<MaterialButton>(R.id.voiceMicButton).setOnClickListener {
            if (voiceListening) {
                stopVoiceSession()
                voiceStatus("Single-sentence capture cancelled.")
            } else {
                voiceContinuousMode = false
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    startVoiceSession(false)
                } else audioPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        findViewById<MaterialButton>(R.id.voiceContinuousButton).setOnClickListener {
            if (voiceListening && continuousListening) {
                stopVoiceSession()
                voiceStatus("Continuous conversation ended.")
            } else {
                voiceContinuousMode = true
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    startVoiceSession(true)
                } else audioPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        findViewById<MaterialButton>(R.id.voiceStopButton).setOnClickListener {
            stopVoiceSession()
            tts?.stop()
            voiceStatus("Conversation stopped.")
        }
        findViewById<MaterialButton>(R.id.voiceOriginalSpeakButton).setOnClickListener { speakVoiceOriginal() }
        findViewById<MaterialButton>(R.id.voiceTranslatedSpeakButton).setOnClickListener { speakVoiceTranslation() }
    }

    private fun updateVoiceLanguageLabels() {
        val source = if (voiceReverseDirection) "🇬🇧  English" else if (voiceSourceLanguage == "es") "🇪🇸  Spanish" else "🇵🇹  Portuguese"
        val target = if (voiceReverseDirection) if (voiceSourceLanguage == "es") "🇪🇸  Spanish" else "🇵🇹  Portuguese" else "🇬🇧  English"
        findViewById<MaterialButton>(R.id.voiceSourceButton).text = source
        findViewById<MaterialButton>(R.id.voiceTargetButton).text = target
        findViewById<MaterialButton>(R.id.voiceMicButton).text =
            if (voiceListening && !continuousListening) "■  Stop recording" else "🎙  Translate sentence"
    }

    private fun startVoiceSession(continuous: Boolean) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            voiceStatus("Speech recognition is not available on this device.")
            return
        }
        voiceListening = true
        continuousListening = continuous
        findViewById<MaterialButton>(R.id.voiceMicButton).text = if (continuous) "Listening…" else "■  Stop recording"
        findViewById<MaterialButton?>(R.id.voiceContinuousButton)?.text = if (continuous) "■  End conversation" else "↔  Continuous conversation"
        detectedTurnLanguage = "und"
        createVoiceRecognizerIfNeeded()
        startVoiceRecognition()
    }

    private fun stopVoiceSession() {
        continuousListening = false
        voiceListening = false
        voiceHandler.removeCallbacksAndMessages(null)
        try { speechRecognizer?.cancel() } catch (_: Exception) {}
        findViewById<MaterialButton?>(R.id.voiceMicButton)?.text = "🎙  Translate sentence"
        findViewById<MaterialButton?>(R.id.voiceContinuousButton)?.text = "↔  Continuous conversation"
    }

    private fun createVoiceRecognizerIfNeeded() {
        if (speechRecognizer != null) return
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).also { recognizer ->
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (continuousListening) voiceStatus("Listening — speak in English, Spanish or Portuguese.")
                }
                override fun onBeginningOfSpeech() { voiceStatus("Hearing you…") }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { voiceStatus("Processing speech…") }
                override fun onError(error: Int) {
                    if (continuousListening) {
                        voiceStatus("Reconnecting microphone…")
                        scheduleVoiceRestart(900)
                    } else {
                        voiceListening = false
                        findViewById<MaterialButton?>(R.id.voiceMicButton)?.text = "🎙  Translate sentence"
                        voiceStatus("Speech recognition stopped. Tap the microphone to try again.")
                    }
                }
                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (spoken.isBlank()) {
                        if (continuousListening) scheduleVoiceRestart(500) else { voiceListening = false; findViewById<MaterialButton?>(R.id.voiceMicButton)?.text = "🎙  Translate sentence" }
                        return
                    }
                    voiceOriginal = spoken
                    findViewById<TextView>(R.id.voiceOriginalText)?.text = spoken
                    identifyAndTranslateVoice(spoken)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!partial.isNullOrBlank()) findViewById<TextView?>(R.id.voiceOriginalText)?.text = partial
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onLanguageDetection(results: Bundle) {
                    val tag = results.getString(SpeechRecognizer.DETECTED_LANGUAGE)?.substringBefore("-")?.lowercase()
                    if (tag in listOf("en", "es", "pt")) detectedTurnLanguage = tag!!
                }
            })
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            if (Build.VERSION.SDK_INT >= 34) {
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, 1) // balanced language switching
                putStringArrayListExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES,
                    arrayListOf("en-GB", "en-US", "es-ES", "es-MX", "pt-PT", "pt-BR")
                )
                putStringArrayListExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES,
                    arrayListOf("en-GB", "en-US", "es-ES", "es-MX", "pt-PT", "pt-BR")
                )
            }
        }
        voiceRecognitionIntent = intent
    }

    private fun startVoiceRecognition() {
        if (!voiceListening) return
        try {
            createVoiceRecognizerIfNeeded()
            speechRecognizer?.startListening(voiceRecognitionIntent)
        } catch (e: Exception) {
            voiceStatus("Couldn't restart listening: ${e.localizedMessage}")
            scheduleVoiceRestart(1200)
        }
    }

    private fun scheduleVoiceRestart(delayMs: Long) {
        if (!continuousListening) return
        voiceHandler.removeCallbacksAndMessages(null)
        voiceHandler.postDelayed({
            if (continuousListening && findViewById<View?>(R.id.voiceMicButton) != null) {
                startVoiceRecognition()
            }
        }, delayMs)
    }

    private fun identifyAndTranslateVoice(spoken: String) {
        val known = detectedTurnLanguage
        if (known in listOf("en", "es", "pt")) {
            translateDetectedTurn(spoken, known)
            return
        }
        LanguageIdentification.getClient().identifyLanguage(spoken)
            .addOnSuccessListener { language ->
                val detected = if (language in listOf("en", "es", "pt")) language else "und"
                translateDetectedTurn(spoken, detected)
            }
            .addOnFailureListener { translateDetectedTurn(spoken, "und") }
    }

    private fun translateDetectedTurn(spoken: String, detected: String) {
        val from = when (detected) {
            "en" -> "en"
            "es" -> "es"
            "pt" -> "pt"
            else -> if (voiceReverseDirection) "en" else voiceSourceLanguage
        }
        val to = when (from) {
            "en" -> voiceSourceLanguage
            "es", "pt" -> "en"
            else -> "en"
        }
        val languageName = when (from) {
            "en" -> "English"
            "es" -> "Spanish"
            "pt" -> "Portuguese"
            else -> "selected language"
        }
        voiceStatus("Detected $languageName — translating…")
        voiceTranslator?.close()
        voiceTranslator = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build()
        )
        voiceTranslator?.downloadModelIfNeeded(DownloadConditions.Builder().build())
            ?.addOnSuccessListener {
                voiceTranslator?.translate(spoken)
                    ?.addOnSuccessListener { result ->
                        voiceTranslated = result
                        findViewById<TextView?>(R.id.voiceTranslatedText)?.text = result
                        val targetFlag = when (to) { "es" -> "🇪🇸"; "pt" -> "🇵🇹"; else -> "🇬🇧" }
                        val translatedLanguageName = when (to) { "es" -> "Spanish"; "pt" -> "Portuguese"; else -> "English" }
                        findViewById<TextView?>(R.id.voiceTranslationLabel)?.text = "$targetFlag  $translatedLanguageName translation"
                        findViewById<MaterialButton?>(R.id.voiceTranslatedSpeakButton)?.text = "$targetFlag  🔊  $translatedLanguageName"
                        if (continuousListening) {
                            voiceStatus("$languageName → $translatedLanguageName. Listening for the next speaker…")
                            scheduleVoiceRestart(850)
                        } else {
                            voiceListening = false
                            voiceStatus("Translation ready. Tap the microphone to translate another sentence.")
                            findViewById<MaterialButton?>(R.id.voiceMicButton)?.text = "🎙  Translate sentence"
                        }
                    }
                    ?.addOnFailureListener {
                        voiceStatus("Translation failed: ${it.localizedMessage}")
                        if (continuousListening) scheduleVoiceRestart(1000) else { voiceListening = false; findViewById<MaterialButton?>(R.id.voiceMicButton)?.text = "🎙  Translate sentence" }
                    }
            }
            ?.addOnFailureListener {
                voiceStatus("Language model download failed. Check your internet connection.")
                if (continuousListening) scheduleVoiceRestart(1400) else { voiceListening = false; findViewById<MaterialButton?>(R.id.voiceMicButton)?.text = "🎙  Translate sentence" }
            }
    }

    private fun speakVoiceOriginal() {
        if (voiceOriginal.isBlank()) { voiceStatus("Speak first."); return }
        val code = when (detectedTurnLanguage) {
            "en" -> "en-GB"
            "pt" -> "pt-PT"
            "es" -> "es-ES"
            else -> if (voiceReverseDirection) "en-GB" else if (voiceSourceLanguage == "es") "es-ES" else "pt-PT"
        }
        speakText(voiceOriginal, Locale.forLanguageTag(code))
    }

    private fun speakVoiceTranslation() {
        if (voiceTranslated.isBlank()) { voiceStatus("Translate a phrase first."); return }
        val code = when (detectedTurnLanguage) {
            "en" -> if (voiceSourceLanguage == "es") "es-ES" else "pt-PT"
            "pt", "es" -> "en-GB"
            else -> if (voiceReverseDirection) if (voiceSourceLanguage == "es") "es-ES" else "pt-PT" else "en-GB"
        }
        speakText(voiceTranslated, Locale.forLanguageTag(code))
    }

    private fun speakText(text: String, locale: Locale) {
        val result = tts?.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            voiceStatus("The selected speech voice is not installed on this phone.")
            return
        }
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "voice_translation")
    }

    private fun voiceStatus(message: String) {
        findViewById<TextView?>(R.id.voiceStatusText)?.text = message
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            previewUseCase = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            captureUseCase = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
            try {
                bindCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                wideLens = findUltraWidePhysicalCamera(activeCamera)
                zoomWide.isEnabled = true
                zoomWide.text = if (wideLens != null) "0.6×\nWide" else "0.6×\nDiagnose"
                zoomTele.isEnabled = activeCamera?.cameraInfo?.zoomState?.value?.maxZoomRatio?.let { it >= 2f } ?: false
                status(if (wideLens != null) "Ultra-wide physical lens found (${wideLens!!.focalLength}mm). Tap 0.6× to switch." else "No separate ultra-wide physical lens is exposed by the selected rear camera.")
                setZoom(1.0f)
            } catch (e: Exception) { status("Camera error: ${e.localizedMessage}") }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun showCameraDiagnostics() {
        val report = buildString {
            appendLine("CameraTranslator camera diagnostic")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine()
            val manager = getSystemService(CAMERA_SERVICE) as CameraManager
            val provider = ProcessCameraProvider.getInstance(this@MainActivity).get()
            val cameraXIds = provider.availableCameraInfos.mapNotNull { info ->
                try { Camera2CameraInfo.from(info).cameraId } catch (_: Exception) { null }
            }.toSet()
            appendLine("CameraX available camera IDs: ${cameraXIds.joinToString().ifBlank { "none" }}")
            val selectedId = activeCamera?.let {
                try { Camera2CameraInfo.from(it.cameraInfo).cameraId } catch (_: Exception) { "unknown" }
            } ?: "none"
            appendLine("CameraX selected rear ID: $selectedId")
            val zoom = activeCamera?.cameraInfo?.zoomState?.value
            appendLine("CameraX zoom range: ${zoom?.minZoomRatio ?: "unknown"}× to ${zoom?.maxZoomRatio ?: "unknown"}×")
            appendLine("CameraX linear zoom: ${zoom?.linearZoom ?: "unknown"}")
            appendLine()
            manager.cameraIdList.forEach { id ->
                appendLine("Camera ID: $id ${if (cameraXIds.contains(id)) "[CameraX available]" else "[not listed by CameraX]"}")
                try {
                    val c = manager.getCameraCharacteristics(id)
                    val facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
                        CameraCharacteristics.LENS_FACING_BACK -> "BACK"
                        CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"
                        CameraCharacteristics.LENS_FACING_EXTERNAL -> "EXTERNAL"
                        else -> "UNKNOWN"
                    }
                    appendLine("  Facing: $facing")
                    appendLine("  Focal lengths: ${c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString() ?: "not reported"}")
                    appendLine("  Sensor size: ${c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let { "${it.width} x ${it.height} mm" } ?: "not reported"}")
                    appendLine("  Hardware level: ${when (c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
                        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
                        else -> "unknown"
                    }}")
                    appendLine("  Physical child IDs: ${if (Build.VERSION.SDK_INT >= 28) c.physicalCameraIds.joinToString().ifBlank { "none" } else "API < 28"}")
                    appendLine("  Capabilities: ${c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.joinToString() ?: "not reported"}")
                } catch (e: Exception) {
                    appendLine("  Could not read characteristics: ${e.javaClass.simpleName}: ${e.localizedMessage}")
                }
                appendLine()
            }
            // Probe numeric IDs omitted from cameraIdList; this reads metadata only and does not open cameras.
            val listedIds = manager.cameraIdList.toSet()
            val hiddenCameras = (0..99).mapNotNull { candidate ->
                val id = candidate.toString()
                if (id in listedIds) return@mapNotNull null
                try {
                    val characteristics = manager.getCameraCharacteristics(id)
                    val facing = when (characteristics.get(CameraCharacteristics.LENS_FACING)) {
                        CameraCharacteristics.LENS_FACING_BACK -> "BACK"
                        CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"
                        CameraCharacteristics.LENS_FACING_EXTERNAL -> "EXTERNAL"
                        else -> "UNKNOWN"
                    }
                    val focal = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString() ?: "not reported"
                    val sensor = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let { "${it.width} x ${it.height} mm" } ?: "not reported"
                    "$id|$facing|$focal|$sensor"
                } catch (_: Exception) { null }
            }
            appendLine("Hidden numeric camera IDs (metadata probe 0–99): ${hiddenCameras.size}")
            if (hiddenCameras.isEmpty()) appendLine("  No additional numeric camera IDs responded.")
            else hiddenCameras.forEach { entry ->
                val parts = entry.split("|")
                appendLine("  Camera ID ${parts[0]} [hidden]: ${parts[1]}; focal lengths: ${parts[2]} mm; sensor: ${parts[3]}")
            }
            appendLine("Note: Metadata response does not prove a hidden camera can be opened by a third-party app.")
            appendLine()
            appendLine("Detected physical ultra-wide: ${wideLens?.let { "ID ${it.physicalCameraId}, ${it.focalLength}mm" } ?: "none"}")
        }
        AlertDialog.Builder(this)
            .setTitle("Camera diagnostics")
            .setMessage(report)
            .setPositiveButton("Copy report") { _, _ ->
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Camera diagnostics", report))
                Toast.makeText(this, "Diagnostic report copied", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun findUltraWidePhysicalCamera(camera: Camera?): WideLens? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || camera == null) return null
        return try {
            val manager = getSystemService(CAMERA_SERVICE) as CameraManager
            // Use the exact logical camera CameraX selected as DEFAULT_BACK_CAMERA.
            val logicalId = Camera2CameraInfo.from(camera.cameraInfo).cameraId
            val logicalChars = manager.getCameraCharacteristics(logicalId)
            val physicalIds = logicalChars.physicalCameraIds
            if (physicalIds.isEmpty()) return null

            val logicalFocal = logicalChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                ?.minOrNull() ?: return null
            val physicalCandidates = physicalIds.mapNotNull { physicalId ->
                try {
                    val chars = manager.getCameraCharacteristics(physicalId)
                    if (chars.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) return@mapNotNull null
                    val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull()
                        ?: return@mapNotNull null
                    WideLens(logicalId, physicalId, focal)
                } catch (_: Exception) { null }
            }
            // Reject the main lens: a genuine ultra-wide should have a materially shorter focal length.
            physicalCandidates
                .filter { it.focalLength < logicalFocal * 0.80f }
                .minByOrNull { it.focalLength }
        } catch (_: Exception) { null }
    }

    private fun bindCamera(selector: CameraSelector, physicalCameraId: String? = null) {
        val provider = ProcessCameraProvider.getInstance(this).get()
        provider.unbindAll()

        val previewBuilder = Preview.Builder()
        val captureBuilder = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)

        if (physicalCameraId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Both use cases must request the same physical lens on a logical multi-camera.
            Camera2Interop.Extender(previewBuilder).setPhysicalCameraId(physicalCameraId)
            Camera2Interop.Extender(captureBuilder).setPhysicalCameraId(physicalCameraId)
        }

        val previewUseCase = previewBuilder.build().also {
            it.setSurfaceProvider(preview.surfaceProvider)
        }
        val captureUseCase = captureBuilder.build()
        activeCamera = provider.bindToLifecycle(this, selector, previewUseCase, captureUseCase)
        this.previewUseCase = previewUseCase
        this.captureUseCase = captureUseCase
    }

    private fun switchToWideCamera() {
        val lens = wideLens
        if (lens == null) {
            status("The ultra-wide camera is not exposed by this phone's camera service.")
            return
        }
        try {
            val logicalSelector = CameraSelector.Builder()
                .addCameraFilter { infos ->
                    infos.filter { Camera2CameraInfo.from(it).cameraId == lens.logicalCameraId }
                }
                .build()
            bindCamera(logicalSelector, lens.physicalCameraId)
            zoomWide.isEnabled = true
            zoomWide.setBackgroundColor(ContextCompat.getColor(this, R.color.gold))
            zoomWide.setTextColor(ContextCompat.getColor(this, R.color.emerald_dark))
            zoomNormal.setBackgroundColor(ContextCompat.getColor(this, R.color.emerald))
            zoomNormal.setTextColor(ContextCompat.getColor(this, R.color.ivory))
            status("Ultra-wide camera selected.")
        } catch (e: Exception) {
            zoomWide.isEnabled = false
            status("The phone reported an ultra-wide lens, but CameraX could not open it: ${e.localizedMessage}")
        }
    }

    private fun switchToNormalCamera() {
        try {
            bindCamera(CameraSelector.DEFAULT_BACK_CAMERA)
            zoomWide.setBackgroundColor(ContextCompat.getColor(this, R.color.emerald))
            zoomWide.setTextColor(ContextCompat.getColor(this, R.color.ivory))
            zoomNormal.setBackgroundColor(ContextCompat.getColor(this, R.color.gold))
            zoomNormal.setTextColor(ContextCompat.getColor(this, R.color.emerald_dark))
            setZoom(1.0f)
            status("Main rear camera selected.")
        } catch (e: Exception) { status("Could not switch to the main camera: ${e.localizedMessage}") }
    }

    private fun setZoom(requested: Float) {
        val camera = activeCamera ?: return
        val state = camera.cameraInfo.zoomState.value ?: return
        if (requested < state.minZoomRatio || requested > state.maxZoomRatio) {
            status("That zoom level is not available on this camera.")
            return
        }
        camera.cameraControl.setZoomRatio(requested).addListener({
            val selected = when (requested) {
                0.6f -> zoomWide
                1.0f -> zoomNormal
                else -> zoomTele
            }
            listOf(zoomWide, zoomNormal, zoomTele).forEach {
                it.setTextColor(ContextCompat.getColor(this,
                    if (it == selected) R.color.emerald_dark else R.color.ivory))
                it.setBackgroundColor(ContextCompat.getColor(this,
                    if (it == selected) R.color.gold else R.color.emerald))
            }
            status(when (requested) {
                0.6f -> "Wide view selected."
                1.0f -> "Normal view selected."
                else -> "2× zoom selected."
            })
        }, ContextCompat.getMainExecutor(this))
    }

    private fun capture() {
        val useCase = captureUseCase ?: run { status("Camera is not ready."); return }
        useCase.takePicture(ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: androidx.camera.core.ImageProxy) {
                try {
                    val buffer = image.planes[0].buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    val raw = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (raw == null) { status("Could not decode photo."); return }
                    val degrees = image.imageInfo.rotationDegrees
                    val fixed = if (degrees == 0) raw else {
                        val matrix = android.graphics.Matrix().apply { postRotate(degrees.toFloat()) }
                        Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
                    }
                    showImage(fixed)
                    translate(fixed)
                } finally { image.close() }
            }
            override fun onError(exception: ImageCaptureException) { status("Capture failed: ${exception.localizedMessage}") }
        })
    }

    private fun showImage(image: Bitmap) {
        bitmap = image
        capturedView.setImageBitmap(image)
        capturedView.visibility = View.VISIBLE
        preview.visibility = View.INVISIBLE
    }

    private fun retake() {
        tts?.stop()
        bitmap = null
        capturedView.setImageDrawable(null)
        capturedView.visibility = View.GONE
        preview.visibility = View.VISIBLE
        translated.text = "Your translation will appear here."
        lastTranslation = ""
        lastSourceText = ""
        detectedSourceLanguage = null
        sourceLanguageLabel.text = "🔎  Auto detect"
        findViewById<MaterialButton>(R.id.sourceSpeakButton).text = "🔊"
        status("Ready for another photo.")
    }

    private fun translate(image: Bitmap) {
        translated.text = "Reading text…"
        lastTranslation = ""
        lastSourceText = ""
        detectedSourceLanguage = null
        sourceLanguageLabel.text = "🔎  Auto detect"
        findViewById<MaterialButton>(R.id.sourceSpeakButton).text = "🔊"
        status("Recognising complete text blocks…")
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            .process(InputImage.fromBitmap(image, 0))
            .addOnSuccessListener { result ->
                // Keep the recognizer's text blocks intact so adjacent lines in one sentence
                // are language-identified together (e.g. "Eu gostaria de uma" + "pizza, por favor.").
                val blocks = result.textBlocks.map { block ->
                    block.lines.joinToString("\n") { it.text.trim() }.trim()
                }.filter { block ->
                    val letters = block.count { it.isLetter() }
                    block.length >= 4 && letters >= 4 &&
                        letters.toFloat() / block.length.toFloat() >= 0.45f
                }.distinctBy { it.lowercase(Locale.ROOT) }

                if (blocks.isEmpty()) {
                    translated.text = "No clear text found. Try filling more of the frame with the words."
                    status("No readable text detected.")
                    return@addOnSuccessListener
                }
                identifyBlocks(blocks)
            }
            .addOnFailureListener { status("Text recognition failed: ${it.localizedMessage}") }
    }

    private fun identifyBlocks(blocks: List<String>) {
        status("Identifying each complete text block…")
        val languageTasks = blocks.map { block ->
            LanguageIdentification.getClient().identifyLanguage(block)
        }
        com.google.android.gms.tasks.Tasks.whenAllSuccess<String>(languageTasks)
            .addOnSuccessListener { languages ->
                val supported = blocks.indices.filter { languages[it] == "pt" || languages[it] == "es" }
                if (supported.isEmpty()) {
                    translated.text = "I couldn't identify Portuguese or Spanish text. Try framing the sentence more closely."
                    status("No supported-language text block detected.")
                    return@addOnSuccessListener
                }

                val chosenLanguage = supported.groupingBy { languages[it] }
                    .eachCount().maxByOrNull { it.value }?.key ?: "pt"
                val sourceText = supported
                    .filter { languages[it] == chosenLanguage }
                    .map { blocks[it] }
                    .distinct()
                    .joinToString("\n\n")
                detectedSourceLanguage = chosenLanguage
                lastSourceText = sourceText
                sourceLanguageLabel.text = if (chosenLanguage == "es") "🇪🇸  Spanish" else "🇵🇹  Portuguese"
                updateCameraTranslationLanguageLabel("en")
                findViewById<MaterialButton>(R.id.sourceSpeakButton).text = if (chosenLanguage == "es") "🇪🇸 🔊" else "🇵🇹 🔊"

                translated.text = "Translating…"
                translator?.close()
                translator = Translation.getClient(
                    TranslatorOptions.Builder().setSourceLanguage(chosenLanguage).setTargetLanguage("en").build()
                )
                status("Preparing translation model…")
                translator?.downloadModelIfNeeded(DownloadConditions.Builder().build())
                    ?.addOnSuccessListener {
                        translator?.translate(sourceText)
                            ?.addOnSuccessListener { output ->
                                lastTranslation = output.trim()
                                translated.text = lastTranslation
                                status("Translated complete Portuguese/Spanish text blocks.")
                            }
                            ?.addOnFailureListener { status("Translation failed: ${it.localizedMessage}") }
                    }
                    ?.addOnFailureListener { status("Model download failed. Connect to the internet: ${it.localizedMessage}") }
            }
            .addOnFailureListener { status("Language detection failed: ${it.localizedMessage}") }
    }

    private fun updateCameraTranslationLanguageLabel(language: String) {
        val flag = when (language) { "es" -> "🇪🇸"; "pt" -> "🇵🇹"; else -> "🇬🇧" }
        val name = when (language) { "es" -> "Spanish"; "pt" -> "Portuguese"; else -> "English" }
        findViewById<TextView?>(R.id.translationLanguageLabel)?.text = "$flag  $name translation"
        findViewById<MaterialButton?>(R.id.englishSpeakButton)?.text = "$flag 🔊"
    }

    private fun speakSourceText() {
        if (lastSourceText.isBlank() || detectedSourceLanguage == null) {
            status("Capture text first to hear the original language.")
            return
        }
        val language = detectedSourceLanguage!!
        val locale = if (language == "es") Locale("es", "ES") else Locale("pt", "PT")
        val result = tts?.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            status("A voice for this language is not installed on your phone.")
            return
        }
        tts?.speak(lastSourceText, TextToSpeech.QUEUE_FLUSH, null, "source_translation")
        status(if (language == "es") "Playing original Spanish text…" else "Playing original Portuguese text…")
    }

    private fun speakTranslation() {
        if (lastTranslation.isBlank()) {
            status("Translate some text before playing audio.")
            return
        }
        tts?.setLanguage(Locale.UK)
        tts?.speak(lastTranslation, TextToSpeech.QUEUE_FLUSH, null, "translation")
        status("Playing English translation…")
    }

    private fun saveOriginal() {
        val image = bitmap ?: run { status("Capture or select a photo first."); return }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "CameraTranslator_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CameraTranslator")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri == null) { status("Could not save photo."); return }
        contentResolver.openOutputStream(uri)?.use { image.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        status("Original photo saved in Pictures/CameraTranslator.")
    }

    private fun status(message: String) { statusView.text = message }
    override fun onInit(result: Int) { if (result == TextToSpeech.SUCCESS) tts?.language = Locale.UK }
    override fun onDestroy() {
        splashHandler.removeCallbacks(showHomeAfterSplash)
        tts?.stop()
        translator?.close()
        voiceTranslator?.close()
        stopVoiceSession()
        speechRecognizer?.destroy()
        speechRecognizer = null
        tts?.shutdown()
        super.onDestroy()
    }
}
