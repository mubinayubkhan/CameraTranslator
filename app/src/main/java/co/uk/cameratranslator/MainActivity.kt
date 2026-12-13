package co.uk.cameratranslator

import android.Manifest
import android.content.ContentValues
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
    private var activeCamera: Camera? = null
    private var bitmap: Bitmap? = null
    private var translator: Translator? = null
    private var tts: TextToSpeech? = null
    private var lastTranslation: String = ""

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        preview = findViewById(R.id.previewView)
        capturedView = findViewById(R.id.capturedImage)
        translated = findViewById(R.id.translationText)
        statusView = findViewById(R.id.statusText)
        zoomWide = findViewById(R.id.zoomWideButton)
        zoomNormal = findViewById(R.id.zoomNormalButton)
        zoomTele = findViewById(R.id.zoomTeleButton)
        tts = TextToSpeech(this, this)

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
        findViewById<MaterialButton>(R.id.speakButton).setOnClickListener { speakTranslation() }
        findViewById<MaterialButton>(R.id.playButton).setOnClickListener { speakTranslation() }
        findViewById<MaterialButton>(R.id.stopButton).setOnClickListener {
            tts?.stop()
            status("Audio playback stopped.")
        }
        zoomWide.setOnClickListener { setZoom(0.6f) }
        zoomNormal.setOnClickListener { setZoom(1.0f) }
        zoomTele.setOnClickListener { setZoom(2.0f) }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else permission.launch(Manifest.permission.CAMERA)
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val previewUseCase = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            captureUseCase = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
            try {
                provider.unbindAll()
                activeCamera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previewUseCase, captureUseCase)
                val state = activeCamera?.cameraInfo?.zoomState?.value
                zoomWide.isEnabled = state != null && state.minZoomRatio <= 0.6f
                zoomTele.isEnabled = state != null && state.maxZoomRatio >= 2.0f
                if (!zoomWide.isEnabled) zoomWide.text = "0.6×\nUnavailable"
                if (!zoomTele.isEnabled) zoomTele.text = "2.0×\nUnavailable"
                status("Ready. Point the camera at Spanish or Portuguese text.")
                setZoom(1.0f)
            } catch (e: Exception) { status("Camera error: ${e.localizedMessage}") }
        }, ContextCompat.getMainExecutor(this))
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
        status("Ready for another photo.")
    }

    private fun translate(image: Bitmap) {
        translated.text = "Reading text…"
        lastTranslation = ""
        status("Recognising individual text lines…")
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            .process(InputImage.fromBitmap(image, 0))
            .addOnSuccessListener { result ->
                // Work line-by-line rather than identifying the language of the whole image.
                // This prevents bilingual signs/screens from mixing English with Portuguese/Spanish.
                val lines = result.textBlocks
                    .flatMap { block -> block.lines.map { it.text.trim() } }
                    .filter { line ->
                        val letters = line.count { it.isLetter() }
                        val hasTimeCode = Regex(".*\\d{1,2}:\\d{2}.*").matches(line)
                        line.length >= 3 && letters >= 3 &&
                            letters.toFloat() / line.length.toFloat() >= 0.55f &&
                            !hasTimeCode
                    }
                    .distinctBy { it.lowercase(Locale.ROOT) }

                if (lines.isEmpty()) {
                    translated.text = "No clear text found. Try filling more of the frame with the words."
                    status("No readable text detected.")
                    return@addOnSuccessListener
                }
                identifyLines(lines)
            }
            .addOnFailureListener { status("Text recognition failed: ${it.localizedMessage}") }
    }

    private fun identifyLines(lines: List<String>) {
        status("Checking each line for Portuguese or Spanish…")
        val languageTasks = lines.map { line ->
            LanguageIdentification.getClient().identifyLanguage(line)
        }
        com.google.android.gms.tasks.Tasks.whenAllSuccess<String>(languageTasks)
            .addOnSuccessListener { languages ->
                val supported = lines.indices
                    .filter { languages[it] == "pt" || languages[it] == "es" }
                if (supported.isEmpty()) {
                    translated.text = "I couldn't find a clear Portuguese or Spanish line. Try framing just the foreign-language text."
                    status("English text and screen information were ignored.")
                    return@addOnSuccessListener
                }

                // Prefer the most frequently detected supported language, ignoring English UI/text.
                val chosenLanguage = supported.groupingBy { languages[it] }.eachCount().maxByOrNull { it.value }?.key ?: "es"
                val sourceLines = supported.filter { languages[it] == chosenLanguage }
                    .map { lines[it] }
                    .distinct()
                val sourceText = sourceLines.joinToString("\n")

                translated.text = "Translating $chosenLanguage text…"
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
                                status("Translated only the detected Portuguese/Spanish text.")
                            }
                            ?.addOnFailureListener { status("Translation failed: ${it.localizedMessage}") }
                    }
                    ?.addOnFailureListener { status("Model download failed. Connect to the internet: ${it.localizedMessage}") }
            }
            .addOnFailureListener { status("Language detection failed: ${it.localizedMessage}") }
    }

    private fun speakTranslation() {
        if (lastTranslation.isBlank()) {
            status("Translate some text before playing audio.")
            return
        }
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
        tts?.stop()
        translator?.close()
        tts?.shutdown()
        super.onDestroy()
    }
}
