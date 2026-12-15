package com.scanner.app

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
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
import androidx.core.content.FileProvider
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.googlecode.tesseract.android.TessBaseAPI
import com.scanner.app.databinding.ActivityMainBinding
import com.scanner.app.databinding.DialogResultBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

import android.util.Size
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
/** یک اسکن در حافظه */
private data class ScanItem(
    val index: Int,
    val barcode: String,
    val text: String
)

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService
    private var imageCapture: ImageCapture? = null

    private val dataPath: String by lazy { filesDir.absolutePath + "/tesseract/" }
    private val lang = "fas"

    // ---- نشست فعلی ----
    private val sessionStamp: String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
    private val scans = mutableListOf<ScanItem>()
    private var sessionFile: File? = null
    private var finished = false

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
        binding.finishButton.setOnClickListener { finishSession() }

        if (hasCameraPermission()) {
            startCamera()
        } else {
            requestPermissions()
        }

        cameraExecutor.execute { copyTrainedData() }
    }

    // ---------------- Tesseract ----------------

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

    // ---------------- Permissions ----------------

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

    // ---------------- Camera ----------------
    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.previewView.surfaceProvider)
            }

            val resolutionSelector = ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(2560, 1920),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setFlashMode(ImageCapture.FLASH_MODE_AUTO)
                .setJpegQuality(100)
                .setResolutionSelector(resolutionSelector)
                .build()

            try {
                cameraProvider.unbindAll()
                val camera = cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture
                )

                // فوکوس و نوردهی با لمس روی پیش‌نمایش
                binding.previewView.setOnTouchListener { _, event ->
                    if (event.action == android.view.MotionEvent.ACTION_UP) {
                        val point = binding.previewView.meteringPointFactory
                            .createPoint(event.x, event.y)
                        val action = FocusMeteringAction.Builder(
                            point,
                            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                        ).setAutoCancelDuration(3, java.util.concurrent.TimeUnit.SECONDS).build()
                        camera.cameraControl.startFocusAndMetering(action)
                    }
                    true
                }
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

                    val uri = output.savedUri
                    if (uri == null) {
                        runOnUiThread { binding.captureButton.isEnabled = true }
                        return
                    }

                    runOnUiThread {
                        Toast.makeText(this@MainActivity, R.string.ocr_working, Toast.LENGTH_SHORT).show()
                    }

                    val barcode = decodeBarcode(uri) ?: ""
                    val text = runOcr(uri) ?: ""

                    runOnUiThread {
                        binding.captureButton.isEnabled = true
                        addScan(barcode, text)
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

    // ---------------- Barcode ----------------

    private fun decodeBarcode(uri: Uri): String? {
        return try {
            val bitmap = contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it)
            } ?: return null

            val image = InputImage.fromBitmap(bitmap, 0)
            val scanner = BarcodeScanning.getClient()
            val task = scanner.process(image)

            // انتظار همگام (این تابع روی ترد پس‌زمینه اجرا می‌شود)
            val deadline = System.currentTimeMillis() + 4000
            while (!task.isComplete && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }

            val value = if (task.isSuccessful) {
                task.result.firstOrNull()?.rawValue
            } else null

            scanner.close()
            bitmap.recycle()
            value
        } catch (e: Exception) {
            android.util.Log.e("ScannerApp", "barcode failed", e)
            null
        }
    }

    // ---------------- OCR ----------------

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

    // ---------------- Session / saving ----------------

    /** افزودن اسکن به نشست + نمایش مینیمال در پنل پایین */
    private fun addScan(barcode: String, text: String) {
        val item = ScanItem(scans.size + 1, barcode, text)
        scans.add(item)

        binding.scanPanel.visibility = android.view.View.VISIBLE

        val row = TextView(this).apply {
            this.text = buildString {
                append(getString(R.string.scan_number, item.index))
                if (barcode.isNotBlank()) append("  |  ").append(getString(R.string.barcode_label)).append(": ").append(barcode)
                if (item.text.isNotBlank()) append("\n").append(item.text.take(120).replace("\n", " "))
            }
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 12f
            gravity = Gravity.START
            setPadding(0, 6, 0, 6)
        }
        binding.scanList.addView(row)

        binding.scanPanel.post { binding.scanPanel.fullScroll(android.view.View.FOCUS_DOWN) }

        // ذخیرهٔ فوری در همان یک فایل نشست
        saveSessionFile()
    }

    /** همهٔ اسکن‌های نشست در یک فایل، هر اسکن یک بخش */
    private fun buildSessionContent(): String {
        val sb = StringBuilder()
        sb.append("اسکن‌های نشست ").append(sessionStamp).append("\n")
        sb.append("تعداد اسکن: ").append(scans.size).append("\n")
        for (s in scans) {
            sb.append("\n=== ").append(getString(R.string.scan_number, s.index)).append(" ===\n")
            sb.append(getString(R.string.barcode_label)).append(": ")
            sb.append(if (s.barcode.isBlank()) getString(R.string.barcode_none) else s.barcode)
            sb.append("\n---\n")
            sb.append(if (s.text.isBlank()) getString(R.string.ocr_empty) else s.text)
            sb.append("\n")
        }
        return sb.toString()
    }

    private fun saveSessionFile(): File? {
        if (scans.isEmpty()) return null
        val content = buildSessionContent()
        return try {
            // ۱) نسخهٔ داخلی برنامه (همیشه قابل نوشتن و قابل باز کردن با FileProvider)
            val dir = File(cacheDir, "scans")
            if (!dir.exists()) dir.mkdirs()
            val f = File(dir, "SCAN_$sessionStamp.txt")
            f.writeText(content)
            sessionFile = f

            // ۲) نسخهٔ قابل مشاهده در Download/Scanner
            publishToDownloads(content)
            f
        } catch (e: Exception) {
            android.util.Log.e("ScannerApp", "saveSessionFile failed", e)
            null
        }
    }

    private fun publishToDownloads(content: String) {
        try {
            val fileName = "SCAN_$sessionStamp.txt"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Scanner")
                }
                val uri = contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    values
                ) ?: return
                contentResolver.openOutputStream(uri, "wt")?.use {
                    it.write(content.toByteArray())
                }
            } else {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "Scanner"
                )
                if (!dir.exists()) dir.mkdirs()
                File(dir, fileName).writeText(content)
            }
        } catch (e: Exception) {
            android.util.Log.e("ScannerApp", "publishToDownloads failed", e)
        }
    }

    /** دکمهٔ پایان: ذخیره + باز کردن خودکار فایل */
    private fun finishSession() {
        if (scans.isEmpty()) {
            Toast.makeText(this, R.string.no_scans, Toast.LENGTH_SHORT).show()
            return
        }
        finished = true
        val file = saveSessionFile()
        showResultDialog(file)
        // باز کردن خودکار فایل پس از پایان کار
        if (file != null) openFile(file)
    }

    private fun showResultDialog(file: File?) {
        val dialogBinding = DialogResultBinding.inflate(layoutInflater)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .setCancelable(true)
            .create()

        for (s in scans) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 8, 0, 12)
            }
            card.addView(TextView(this).apply {
                text = getString(R.string.scan_number, s.index)
                setTextColor(0xFFFFC107.toInt())
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            card.addView(TextView(this).apply {
                text = getString(R.string.barcode_label) + ": " +
                    if (s.barcode.isBlank()) getString(R.string.barcode_none) else s.barcode
                setTextColor(0xFF80D8FF.toInt())
                textSize = 13f
                setPadding(0, 2, 0, 4)
            })
            card.addView(TextView(this).apply {
                text = if (s.text.isBlank()) getString(R.string.ocr_empty) else s.text
                setTextColor(0xFFEEEEEE.toInt())
                textSize = 14f
            })
            dialogBinding.resultList.addView(card)
        }

        if (file != null) {
            dialogBinding.resultTitle.text =
                getString(R.string.file_path_hint, file.absolutePath)
        }

        dialogBinding.openFileButton.setOnClickListener {
            if (file != null) openFile(file)
        }
        dialogBinding.closeButton.setOnClickListener { dialog.dismiss() }

        dialog.show()
    }

    private fun openFile(file: File) {
        try {
            val uri: Uri = FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "text/plain")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.open_file)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.open_file_failed, Toast.LENGTH_LONG).show()
        }
    }

    override fun onStop() {
        super.onStop()
        // اگر کاربر برنامه را بست، نشست ذخیره شود
        if (!finished && scans.isNotEmpty()) saveSessionFile()
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
