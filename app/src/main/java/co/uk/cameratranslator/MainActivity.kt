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
    private lateinit var lensButton: MaterialButton
    private var captureUseCase: ImageCapture? = null
    private var activeCamera: Camera? = null
    private var bitmap: Bitmap? = null
    private var translator: Translator? = null
    private var tts: TextToSpeech? = null
    private var wideAngle = false
    private var wideAngleAvailable = false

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
        lensButton = findViewById(R.id.lensButton)
        tts = TextToSpeech(this, this)

        findViewById<MaterialButton>(R.id.captureButton).setOnClickListener { capture() }
        findViewById<MaterialButton>(R.id.galleryButton).setOnClickListener { gallery.launch("image/*") }
        findViewById<MaterialButton>(R.id.saveButton).setOnClickListener { saveOriginal() }
        findViewById<MaterialButton>(R.id.retakeButton).setOnClickListener { retake() }
        findViewById<MaterialButton>(R.id.copyButton).setOnClickListener {
            val value = translated.text.toString()
            if (value.isNotBlank() && value != "Your translation will appear here.") {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Translation", value))
                Toast.makeText(this, "Translation copied", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<MaterialButton>(R.id.speakButton).setOnClickListener {
            val value = translated.text.toString()
            if (value.isNotBlank() && value != "Your translation will appear here.") {
                tts?.speak(value, TextToSpeech.QUEUE_FLUSH, null, "translation")
            }
        }
        findViewById<MaterialButton>(R.id.stopButton).setOnClickListener {
            tts?.stop()
            status("Audio playback stopped.")
        }
        lensButton.setOnClickListener { toggleWideAngle() }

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
                val minZoom = activeCamera?.cameraInfo?.zoomState?.value?.minZoomRatio ?: 1f
                wideAngleAvailable = minZoom < 0.99f
                lensButton.isEnabled = wideAngleAvailable
                lensButton.text = if (wideAngleAvailable) "Wide angle: Off" else "Wide angle unavailable"
                if (!wideAngleAvailable) status("This phone's camera does not expose an ultra-wide lens to the app.")
                else status("Ready. Wide-angle capture is available.")
            } catch (e: Exception) { status("Camera error: ${e.localizedMessage}") }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun toggleWideAngle() {
        val camera = activeCamera
        if (camera == null || !wideAngleAvailable) {
            status("Wide-angle lens is not available on this camera.")
            return
        }
        val minZoom = camera.cameraInfo.zoomState.value?.minZoomRatio ?: 1f
        if (!wideAngle && minZoom >= 1f) {
            status("This device does not support an ultra-wide camera view.")
            return
        }
        wideAngle = !wideAngle
        val target = if (wideAngle) minZoom else 1f
        camera.cameraControl.setZoomRatio(target).addListener({
            lensButton.text = if (wideAngle) "Wide angle: On" else "Wide angle: Off"
            status(if (wideAngle) "Wide-angle view enabled." else "Normal camera view enabled.")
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
        status("Ready for another photo.")
    }

    private fun translate(image: Bitmap) {
        translated.text = "Reading text…"
        status("Recognising text…")
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            .process(InputImage.fromBitmap(image, 0))
            .addOnSuccessListener { result ->
                val text = result.text.trim()
                if (text.isEmpty()) {
                    translated.text = "No readable text found. Try moving closer and keeping the text in focus."
                    status("No text detected.")
                } else detectLanguage(text)
            }
            .addOnFailureListener { status("Text recognition failed: ${it.localizedMessage}") }
    }

    private fun detectLanguage(source: String) {
        status("Detecting language…")
        LanguageIdentification.getClient().identifyLanguage(source)
            .addOnSuccessListener { language ->
                if (language != "pt" && language != "es") {
                    translated.text = "Detected language: $language. This version supports Portuguese and Spanish."
                    status("Please capture Portuguese or Spanish text.")
                    return@addOnSuccessListener
                }
                translator?.close()
                translator = Translation.getClient(
                    TranslatorOptions.Builder().setSourceLanguage(language).setTargetLanguage("en").build()
                )
                status("Checking translation model…")
                translator?.downloadModelIfNeeded(DownloadConditions.Builder().build())
                    ?.addOnSuccessListener {
                        translator?.translate(source)
                            ?.addOnSuccessListener { translated.text = it; status("Translation complete.") }
                            ?.addOnFailureListener { status("Translation failed: ${it.localizedMessage}") }
                    }
                    ?.addOnFailureListener { status("Model download failed. Connect to the internet: ${it.localizedMessage}") }
            }
            .addOnFailureListener { status("Language detection failed: ${it.localizedMessage}") }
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
