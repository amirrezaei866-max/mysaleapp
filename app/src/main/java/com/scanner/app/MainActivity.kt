package com.scanner.app

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.googlecode.tesseract.android.TessBaseAPI
import com.scanner.app.databinding.ActivityMainBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService
    private var imageCapture: ImageCapture? = null

    private val dataPath: String by lazy { filesDir.absolutePath + "/tesseract/" }
    private val lang = "fas"

    @Volatile
    private var lastError: String = ""

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.CAMERA] == true) startCamera()
        else Toast.makeText(this, R.string.camera_permission_required, Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraExecutor = Executors.newSingleThreadExecutor()
        binding.captureButton.setOnClickListener { takePhoto() }

        if (hasCameraPermission()) startCamera() else requestPermissions()
        cameraExecutor.execute { copyTrainedData() }
    }

    private fun copyTrainedData(): Boolean {
        return try {
            val dir = File(dataPath, "tessdata")
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, "$lang.traineddata")
            if (target.exists() && target.length() > 1000) return true
            assets.open("tessdata/$lang.traineddata").use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            true
        } catch (e: Exception) {
            lastError = "copy: ${e.message}"
            android.util.Log.e("ScannerApp", "copyTrainedData failed", e)
            false
        }
    }

    private fun requiredPermissions(): Array<String> {
        val p = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            p.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        return p.toTypedArray()
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestPermissions() = permissionLauncher.launch(requiredPermissions())

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.previewView.surfaceProvider)
            }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()
            try {
                provider.unbindAll()
                provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture
                )
            } catch (e: Exception) {
                Toast.makeText(this, R.string.camera_start_failed, Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        binding.captureButton.isEnabled = false

        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(System.currentTimeMillis())

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "SCAN_$name")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Scanner")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }

        val options = ImageCapture.OutputFileOptions
            .Builder(contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            .build()

        capture.takePicture(options, cameraExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    output.savedUri?.let { uri ->
                        values.clear()
                        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        contentResolver.update(uri, values, null, null)
                    }
                }

                val uri = output.savedUri
                if (uri == null) {
                    lastError = "savedUri == null"
                    runOnUiThread {
                        binding.captureButton.isEnabled = true
                        showResult(null, false)
                    }
                    return
                }

                val text = runOcr(uri)
                val saved = if (text != null) saveText(name, text) else false
                runOnUiThread {
                    binding.captureButton.isEnabled = true
                    showResult(text, saved)
                }
            }

            override fun onError(exc: ImageCaptureException) {
                lastError = "capture: ${exc.message}"
                runOnUiThread {
                    binding.captureButton.isEnabled = true
                    showResult(null, false)
                }
            }
        })
    }

    private fun runOcr(uri: Uri): String? {
        var tess: TessBaseAPI? = null
        var bitmap: Bitmap? = null
        var scaled: Bitmap? = null
        try {
            if (!copyTrainedData()) return null

            bitmap = contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it)
            }
            if (bitmap == null) {
                lastError = "decode failed"
                return null
            }

            scaled = upscale(bitmap, 1600)

            tess = TessBaseAPI()
            if (!tess.init(dataPath, lang)) {
                lastError = "init failed (tessdata?)"
                return null
            }
            tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
            tess.setImage(scaled)

            val text = tess.getUTF8Text()
            lastError = "confidence=${tess.meanConfidence()}"
            return text?.trim()
        } catch (e: Throwable) {
            lastError = "ocr: ${e.javaClass.simpleName}: ${e.message}"
            android.util.Log.e("ScannerApp", "OCR failed", e)
            return null
        } finally {
              try { tess?.recycle() } catch (_: Exception) {}

            try { scaled?.recycle() } catch (_: Exception) {}
            try { bitmap?.recycle() } catch (_: Exception) {}
        }
    }

    private fun upscale(src: Bitmap, targetWidth: Int): Bitmap {
        if (src.width >= targetWidth) return src
        val ratio = targetWidth.toFloat() / src.width
        val h = (src.height * ratio).toInt()
        return Bitmap.createScaledBitmap(src, targetWidth, h, true)
    }

    private fun saveText(name: String, text: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val v = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "SCAN_$name.txt")
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Scanner")
                }
                val out = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
                    ?: return false
                contentResolver.openOutputStream(out)?.use { it.write(text.toByteArray()) }
            } else {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "Scanner"
                )
                if (!dir.exists()) dir.mkdirs()
                File(dir, "SCAN_$name.txt").writeText(text)
            }
            true
        } catch (e: Exception) {
            lastError = "save: ${e.message}"
            false
        }
    }

    private fun showResult(text: String?, saved: Boolean) {
        val body = when {
            text == null -> "خطا: $lastError"
            text.isBlank() -> getString(R.string.ocr_empty) + "\n\n" + lastError
            else -> text
        }
        val title = if (saved) R.string.scan_saved else R.string.ocr_not_saved
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(body)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
