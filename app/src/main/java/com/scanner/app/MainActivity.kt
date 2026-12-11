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

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.CAMERA] == true) {
            startCamera()
        } else {
            Toast.makeText(this, R.string.camera_permission_required, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraExecutor = Executors.newSingleThreadExecutor()

        binding.captureButton.setOnClickListener { takePhoto() }

        if (hasCameraPermission()) {
            startCamera()
        } else {
            requestPermissions()
        }

        cameraExecutor.execute { copyTrainedData() }
    }

    private fun copyTrainedData() {
        try {
            val dir = File(dataPath, "tessdata")
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, "$lang.traineddata")
            if (target.exists() && target.length() > 1000) return

            assets.open("tessdata/$lang.traineddata").use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        } catch (e: Exception) {
            android.util.Log.e("ScannerApp", "copyTrainedData failed", e)
        }
    }

    private fun requiredPermissions(): Array<String> {
        val permissions = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            permissions.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        return permissions.toTypedArray()
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestPermissions() {
        permissionLauncher.launch(requiredPermissions())
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.previewView.surfaceProvider)
            }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture
                )
            } catch (e: Exception) {
                Toast.makeText(this, R.string.camera_start_failed, Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return

        binding.captureButton.isEnabled = false

        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "SCAN_$name")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Scanner")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }

        val outputOptions = ImageCapture.OutputFileOptions
            .Builder(contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
            .build()

        capture.takePicture(
            outputOptions,
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        output.savedUri?.let { uri ->
                            contentValues.clear()
                            contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
                            contentResolver.update(uri, contentValues, null, null)
                        }
                    }

                    runOnUiThread {
                        Toast.makeText(this@MainActivity, R.string.photo_saved, Toast.LENGTH_SHORT).show()
                        Toast.makeText(this@MainActivity, R.string.ocr_working, Toast.LENGTH_SHORT).show()
                    }

                    val uri = output.savedUri
                    if (uri != null) {
                        val text = runOcr(uri)
                        if (text != null) {
                            val saved = if (text.isBlank()) false else saveText(name, text)
                            runOnUiThread {
                                binding.captureButton.isEnabled = true
                                showResult(text, saved)
                            }
                        } else {
                            runOnUiThread {
                                binding.captureButton.isEnabled = true
                                Toast.makeText(
                                    this@MainActivity,
                                    R.string.ocr_failed,
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    } else {
                        runOnUiThread { binding.captureButton.isEnabled = true }
                    }
                }

                override fun onError(exc: ImageCaptureException) {
                    runOnUiThread {
                        binding.captureButton.isEnabled = true
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.photo_save_failed, exc.message ?: ""),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        )
    }

    private fun runOcr(uri: Uri): String? {
        var tess: TessBaseAPI? = null
        var bitmap: Bitmap? = null
        var prepared: Bitmap? = null
        try {
            copyTrainedData()

            bitmap = contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it)
            } ?: return null

            prepared = prepare(bitmap)

            tess = TessBaseAPI()
            if (!tess.init(dataPath, lang)) {
                android.util.Log.e("ScannerApp", "tess init failed")
                return null
            }
            tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
            tess.setImage(prepared)

            val text = tess.getUTF8Text()
            return text?.trim()
        } catch (e: Exception) {
            android.util.Log.e("ScannerApp", "OCR failed", e)
            return null
        } finally {
            try { tess?.recycle() } catch (_: Exception) {}
            try { if (prepared !== bitmap) prepared?.recycle() } catch (_: Exception) {}
            try { bitmap?.recycle() } catch (_: Exception) {}
        }
    }

    private fun prepare(src: Bitmap): Bitmap {
        val targetW = 2000
        val bmp = if (src.width < targetW) {
            val h = (src.height.toLong() * targetW / src.width).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(src, targetW, h, true)
        } else {
            src
        }

        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)

        val g = IntArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            g[i] = ((c shr 16 and 0xFF) * 299 + (c shr 8 and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
        }

        val stride = w + 1
        val integ = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var rowSum = 0L
            val rowBase = y * w
            val cur = (y + 1) * stride
            val prev = y * stride
            for (x in 0 until w) {
                rowSum += g[rowBase + x]
                integ[cur + x + 1] = integ[prev + x + 1] + rowSum
            }
        }

        val r = (minOf(w, h) / 16).coerceIn(15, 120)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val y0 = (y - r).coerceAtLeast(0)
            val y1 = (y + r).coerceAtMost(h - 1)
            val rowTop = y0 * stride
            val rowBottom = (y1 + 1) * stride
            for (x in 0 until w) {
                val x0 = (x - r).coerceAtLeast(0)
                val x1 = (x + r).coerceAtMost(w - 1)
                val area = ((x1 - x0 + 1) * (y1 - y0 + 1)).toFloat()
                val sum = integ[rowBottom + x1 + 1] - integ[rowTop + x1 + 1] -
                    integ[rowBottom + x0] + integ[rowTop + x0]
                val bg = (sum / area).coerceAtLeast(1f)
                val v = (g[y * w + x] / bg * 200f).toInt().coerceIn(0, 255)
                out[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }

        val result = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
        if (bmp !== src) bmp.recycle()
        return result
    }

    private fun saveText(name: String, text: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "SCAN_$name.txt")
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Scanner")
                }
                val uri = contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    values
                ) ?: return false
                contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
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
            android.util.Log.e("ScannerApp", "saveText failed", e)
            false
        }
    }

    private fun showResult(text: String, saved: Boolean) {
        val message = if (text.isBlank()) getString(R.string.ocr_empty) else text
        val title = if (saved) R.string.scan_saved else R.string.ocr_not_saved
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
