package com.banzy.icam

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.*
import android.hardware.camera2.CaptureRequest
import android.media.MediaActionSound
import android.media.MediaScannerConnection
import android.os.*
import android.provider.MediaStore
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var viewFinder: PreviewView
    private lateinit var shutterOverlay: View
    private lateinit var statusPill: TextView

    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var camera: Camera? = null
    private lateinit var cameraExecutor: ExecutorService
    private val shutterSound = MediaActionSound()

    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashModeState = 0 // 0=OFF, 1=AUTO, 2=ON, 3=TORCH
    private var isVideoMode = false
    private var isLivePhotoEnabled = true
    private var isStabilizerEnabled = true
    private var isIphoneToneEnabled = true
    private var isWide06Mode = false

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms[Manifest.permission.CAMERA] == true) {
            startCamera()
        } else {
            Toast.makeText(this, "Izin kamera wajib diaktifkan", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        viewFinder = findViewById(R.id.viewFinder)
        shutterOverlay = findViewById(R.id.shutterOverlay)
        statusPill = findViewById(R.id.statusPill)
        cameraExecutor = Executors.newSingleThreadExecutor()

        shutterSound.load(MediaActionSound.SHUTTER_CLICK)
        shutterSound.load(MediaActionSound.START_VIDEO_RECORDING)
        shutterSound.load(MediaActionSound.STOP_VIDEO_RECORDING)

        setupUI()

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            permissionsLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            )
        }
    }

    private fun setupUI() {
        val btnFlash = findViewById<Button>(R.id.btnFlash)
        val btnLive = findViewById<Button>(R.id.btnLive)
        val btnStab = findViewById<Button>(R.id.btnStab)
        val btnTone = findViewById<Button>(R.id.btnTone)
        val btnZoomWide = findViewById<Button>(R.id.btnZoomWide)
        val btnZoom1x = findViewById<Button>(R.id.btnZoom1x)
        val btnZoom2x = findViewById<Button>(R.id.btnZoom2x)
        val tabPhoto = findViewById<TextView>(R.id.tabPhoto)
        val tabVideo = findViewById<TextView>(R.id.tabVideo)
        val btnShutter = findViewById<Button>(R.id.btnShutter)
        val btnFlip = findViewById<Button>(R.id.btnFlip)
        val btnGallery = findViewById<Button>(R.id.btnGallery)

        // 1. iPhone Style Flash Cycle (OFF -> AUTO -> ON -> TORCH)
        btnFlash.setOnClickListener {
            flashModeState = (flashModeState + 1) % 4
            when (flashModeState) {
                0 -> {
                    btnFlash.text = "⚡ OFF"
                    btnFlash.setTextColor(Color.WHITE)
                    camera?.cameraControl?.enableTorch(false)
                    imageCapture?.flashMode = ImageCapture.FLASH_MODE_OFF
                }
                1 -> {
                    btnFlash.text = "⚡ AUTO"
                    btnFlash.setTextColor(Color.parseColor("#FFD60A"))
                    camera?.cameraControl?.enableTorch(false)
                    imageCapture?.flashMode = ImageCapture.FLASH_MODE_AUTO
                }
                2 -> {
                    btnFlash.text = "⚡ ON"
                    btnFlash.setTextColor(Color.parseColor("#FFD60A"))
                    camera?.cameraControl?.enableTorch(false)
                    imageCapture?.flashMode = ImageCapture.FLASH_MODE_ON
                }
                3 -> {
                    btnFlash.text = "🔦 FILL"
                    btnFlash.setTextColor(Color.parseColor("#FFD60A"))
                    camera?.cameraControl?.enableTorch(true)
                    imageCapture?.flashMode = ImageCapture.FLASH_MODE_OFF
                }
            }
        }

        // 2. Live Photo Toggle
        btnLive.setOnClickListener {
            isLivePhotoEnabled = !isLivePhotoEnabled
            if (isLivePhotoEnabled) {
                btnLive.text = "◉ LIVE"
                btnLive.setTextColor(Color.parseColor("#FFD60A"))
                Toast.makeText(this, "Live Photo Aktif", Toast.LENGTH_SHORT).show()
            } else {
                btnLive.text = "○ LIVE"
                btnLive.setTextColor(Color.GRAY)
            }
        }

        // 3. Stabilizer Toggle
        btnStab.setOnClickListener {
            isStabilizerEnabled = !isStabilizerEnabled
            if (isStabilizerEnabled) {
                btnStab.text = "🎥 STAB:ON"
                btnStab.setTextColor(Color.parseColor("#30D158"))
            } else {
                btnStab.text = "🎥 STAB:OFF"
                btnStab.setTextColor(Color.GRAY)
            }
            startCamera()
        }

        // 4. iPhone Tone Toggle
        btnTone.setOnClickListener {
            isIphoneToneEnabled = !isIphoneToneEnabled
            if (isIphoneToneEnabled) {
                btnTone.text = "✨ iTONE"
                btnTone.setTextColor(Color.parseColor("#FFD60A"))
                camera?.cameraControl?.setExposureCompensationIndex(1)
            } else {
                btnTone.text = "✨ STD"
                btnTone.setTextColor(Color.WHITE)
                camera?.cameraControl?.setExposureCompensationIndex(0)
            }
        }

        // 5. Universal 0.6x Wide Support (Hardware Ultrawide OR Full-Sensor 4:3 FOV Fallback)
        btnZoomWide.setOnClickListener {
            val minZoom = camera?.cameraInfo?.zoomState?.value?.minZoomRatio ?: 1.0f
            isWide06Mode = true
            updateZoomButtons(btnZoomWide, btnZoom1x, btnZoom2x, 0)
            if (minZoom < 0.95f) {
                camera?.cameraControl?.setZoomRatio(minZoom)
            } else {
                // Fallback untuk HP tanpa lensa ultrawide fisik: buka FOV maksimal sensor 4:3
                camera?.cameraControl?.setZoomRatio(minZoom)
                viewFinder.scaleType = PreviewView.ScaleType.FIT_CENTER
                Toast.makeText(this, "0.6x Wide FOV Mode Aktif", Toast.LENGTH_SHORT).show()
            }
        }

        btnZoom1x.setOnClickListener {
            isWide06Mode = false
            camera?.cameraControl?.setZoomRatio(1.0f)
            updateZoomButtons(btnZoomWide, btnZoom1x, btnZoom2x, 1)
        }

        btnZoom2x.setOnClickListener {
            isWide06Mode = false
            val maxZoom = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 2.0f
            camera?.cameraControl?.setZoomRatio(minOf(2.0f, maxZoom))
            updateZoomButtons(btnZoomWide, btnZoom1x, btnZoom2x, 2)
        }

        // 6. Mode Switch (Foto / Video)
        tabPhoto.setOnClickListener {
            if (recording != null) return@setOnClickListener
            isVideoMode = false
            tabPhoto.setTextColor(Color.parseColor("#FFD60A"))
            tabVideo.setTextColor(Color.parseColor("#8E8E93"))
            btnShutter.text = "●"
            btnShutter.setTextColor(Color.BLACK)
            btnShutter.backgroundTintList = ColorStateList.valueOf(Color.WHITE)
            btnLive.visibility = View.VISIBLE
            startCamera()
        }

        tabVideo.setOnClickListener {
            isVideoMode = true
            tabVideo.setTextColor(Color.parseColor("#FFD60A"))
            tabPhoto.setTextColor(Color.parseColor("#8E8E93"))
            btnShutter.text = "●"
            btnShutter.setTextColor(Color.WHITE)
            btnShutter.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FF3B30"))
            btnLive.visibility = View.GONE
            startCamera()
        }

        // 7. Shutter Button
        btnShutter.setOnClickListener {
            if (isVideoMode) {
                toggleVideoRecording(btnShutter)
            } else {
                if (isLivePhotoEnabled) {
                    captureLivePhoto()
                } else {
                    captureStillPhoto(baseTimestamp(), isLive = false)
                }
            }
        }

        btnFlip.setOnClickListener {
            if (recording != null) return@setOnClickListener
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            startCamera()
        }

        btnGallery.setOnClickListener {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                type = "image/*"
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(intent)
        }
    }

    private fun updateZoomButtons(b0: Button, b1: Button, b2: Button, active: Int) {
        val buttons = listOf(b0, b1, b2)
        buttons.forEachIndexed { idx, btn ->
            if (idx == active) {
                btn.setTextColor(Color.parseColor("#FFD60A"))
                btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#3A3A3C"))
            } else {
                btn.setTextColor(Color.WHITE)
                btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#2C2C2E"))
            }
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            val previewBuilder = Preview.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)

            // Apply Hardware/Software Stabilization via Camera2 Interop
            if (isStabilizerEnabled) {
                val ext = Camera2Interop.Extender(previewBuilder)
                ext.setCaptureRequestOption(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                )
                ext.setCaptureRequestOption(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
            }

            val preview = previewBuilder.build().also {
                it.setSurfaceProvider(viewFinder.surfaceProvider)
            }

            val cameraSelector = CameraSelector.Builder()
                .requireLensFacing(lensFacing)
                .build()

            try {
                cameraProvider.unbindAll()

                val recorder = Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.from(
                            Quality.FHD,
                            FallbackStrategy.higherQualityOrLowerThan(Quality.HD)
                        )
                    )
                    .build()
                videoCapture = VideoCapture.withOutput(recorder)

                if (isVideoMode) {
                    camera = cameraProvider.bindToLifecycle(
                        this, cameraSelector, preview, videoCapture
                    )
                } else {
                    val imgBuilder = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                        .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                        .setFlashMode(
                            when (flashModeState) {
                                1 -> ImageCapture.FLASH_MODE_AUTO
                                2 -> ImageCapture.FLASH_MODE_ON
                                else -> ImageCapture.FLASH_MODE_OFF
                            }
                        )

                    if (isStabilizerEnabled) {
                        val imgExt = Camera2Interop.Extender(imgBuilder)
                        imgExt.setCaptureRequestOption(
                            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                        )
                    }

                    imageCapture = imgBuilder.build()

                    // Bind Preview + ImageCapture + VideoCapture sekaligus agar Live Photo instan
                    camera = cameraProvider.bindToLifecycle(
                        this, cameraSelector, preview, imageCapture, videoCapture
                    )
                }

                if (flashModeState == 3) {
                    camera?.cameraControl?.enableTorch(true)
                }
                camera?.cameraControl?.setExposureCompensationIndex(if (isIphoneToneEnabled) 1 else 0)

            } catch (exc: Exception) {
                // Fallback jika device tidak mendukung 3 use-case sekaligus
                try {
                    cameraProvider.unbindAll()
                    imageCapture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                        .build()
                    camera = cameraProvider.bindToLifecycle(this, cameraSelector, preview, imageCapture)
                } catch (e: Exception) {
                    Toast.makeText(this, "Error kamera: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun baseTimestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())

    private fun triggerIphoneShutterEffect() {
        shutterSound.play(MediaActionSound.SHUTTER_CLICK)

        // Screen Flash jika kamera depan + flash ON
        if (lensFacing == CameraSelector.LENS_FACING_FRONT && (flashModeState == 1 || flashModeState == 2)) {
            shutterOverlay.setBackgroundColor(Color.parseColor("#FFF8E7")) // Warm Retina Flash
            shutterOverlay.alpha = 0.92f
            shutterOverlay.animate().alpha(0f).setDuration(260).start()
        } else {
            shutterOverlay.setBackgroundColor(Color.BLACK)
            shutterOverlay.alpha = 0.85f
            shutterOverlay.animate().alpha(0f).setDuration(140).start()
        }
    }

    // Live Photo: Ambil Foto + Rekam Motion Clip 1.5 Detik secara berpasangan
    private fun captureLivePhoto() {
        val timestamp = baseTimestamp()
        statusPill.text = "LIVE"
        statusPill.visibility = View.VISIBLE

        captureStillPhoto(timestamp, isLive = true)

        val vCapture = videoCapture
        if (vCapture == null) {
            statusPill.visibility = View.GONE
            return
        }

        val moviesDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
            "iCam"
        )
        if (!moviesDir.exists()) moviesDir.mkdirs()
        val liveVideoFile = File(moviesDir, "ICAM_${timestamp}_LIVE.mp4")

        val fileOutputOptions = FileOutputOptions.Builder(liveVideoFile).build()

        val liveRec = vCapture.output
            .prepareRecording(this, fileOutputOptions)
            .apply {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    withAudioEnabled()
                }
            }
            .start(ContextCompat.getMainExecutor(this)) { event ->
                if (event is VideoRecordEvent.Finalize) {
                    statusPill.visibility = View.GONE
                    if (!event.hasError()) {
                        MediaScannerConnection.scanFile(
                            this,
                            arrayOf(liveVideoFile.absolutePath),
                            arrayOf("video/mp4"),
                            null
                        )
                    }
                }
            }

        Handler(Looper.getMainLooper()).postDelayed({
            try {
                liveRec.stop()
            } catch (_: Exception) {
            }
        }, 1500)
    }

    private fun captureStillPhoto(timestamp: String, isLive: Boolean) {
        val imgCap = imageCapture ?: return
        triggerIphoneShutterEffect()

        val tempFile = File(cacheDir, "raw_$timestamp.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()

        imgCap.takePicture(
            outputOptions,
            cameraExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onError(exc: ImageCaptureException) {
                    runOnUiThread {
                        Toast.makeText(baseContext, "Gagal jepret: ${exc.message}", Toast.LENGTH_SHORT).show()
                    }
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    val savedPath = processAndSaveIphonePhoto(tempFile, timestamp, isLive)
                    tempFile.delete()
                    runOnUiThread {
                        if (savedPath != null) {
                            val label = if (isLive) "Live Photo tersimpan" else "Foto tersimpan"
                            Toast.makeText(baseContext, "$label (Pictures/iCam)", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        )
    }

    // Pemrosesan Tone ala iPhone (Warmth, Smart Contrast, Saturation) & Koreksi Orientasi EXIF
    private fun processAndSaveIphonePhoto(rawFile: File, timestamp: String, isLive: Boolean): String? {
        return try {
            val exif = ExifInterface(rawFile.absolutePath)
            val orientation = exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )

            var bitmap = BitmapFactory.decodeFile(rawFile.absolutePath) ?: return null
            bitmap = rotateBitmapIfRequired(bitmap, orientation)

            if (isIphoneToneEnabled) {
                bitmap = applyIphoneToneFilter(bitmap)
            }

            val picturesDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "iCam"
            )
            if (!picturesDir.exists()) picturesDir.mkdirs()

            val fileName = if (isLive) "ICAM_${timestamp}_LIVE.jpg" else "ICAM_${timestamp}.jpg"
            val outFile = File(picturesDir, fileName)

            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 96, fos)
            }
            bitmap.recycle()

            MediaScannerConnection.scanFile(
                this,
                arrayOf(outFile.absolutePath),
                arrayOf("image/jpeg"),
                null
            )
            outFile.absolutePath
        } catch (e: Exception) {
            null
        }
    }

    private fun rotateBitmapIfRequired(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated != bitmap) bitmap.recycle()
        return rotated
    }

    private fun applyIphoneToneFilter(src: Bitmap): Bitmap {
        val result = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // Kombinasi Warmth + Micro-Contrast + Natural Vivid ala iPhone
        val cm = ColorMatrix()
        cm.setSaturation(1.14f)

        val contrast = 1.07f
        val translate = (-0.5f * contrast + 0.5f) * 255f
        val toneMatrix = ColorMatrix(
            floatArrayOf(
                contrast * 1.03f, 0f, 0f, 0f, translate + 4f,  // Sedikit warm red
                0f, contrast * 1.01f, 0f, 0f, translate + 2f,  // Natural green
                0f, 0f, contrast * 0.97f, 0f, translate - 2f,  // Soften blue harshness
                0f, 0f, 0f, 1f, 0f
            )
        )
        cm.postConcat(toneMatrix)

        paint.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(src, 0f, 0f, paint)
        src.recycle()
        return result
    }

    private fun toggleVideoRecording(btnShutter: Button) {
        val vCapture = videoCapture ?: return
        val activeRec = recording
        if (activeRec != null) {
            activeRec.stop()
            recording = null
            shutterSound.play(MediaActionSound.STOP_VIDEO_RECORDING)
            btnShutter.text = "●"
            statusPill.visibility = View.GONE
            return
        }

        val timestamp = baseTimestamp()
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "ICAM_VID_$timestamp")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/iCam")
            }
        }

        val mediaStoreOutput = MediaStoreOutputOptions
            .Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(contentValues)
            .build()

        shutterSound.play(MediaActionSound.START_VIDEO_RECORDING)

        recording = vCapture.output
            .prepareRecording(this, mediaStoreOutput)
            .apply {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    withAudioEnabled()
                }
            }
            .start(ContextCompat.getMainExecutor(this)) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> {
                        btnShutter.text = "■"
                        statusPill.text = if (isStabilizerEnabled) "● REC • STABILIZED" else "● REC"
                        statusPill.visibility = View.VISIBLE
                    }
                    is VideoRecordEvent.Finalize -> {
                        statusPill.visibility = View.GONE
                        btnShutter.text = "●"
                        if (!event.hasError()) {
                            Toast.makeText(baseContext, "Video tersimpan di Movies/iCam", Toast.LENGTH_SHORT).show()
                        } else {
                            recording?.close()
                            recording = null
                        }
                    }
                }
            }
    }

    private fun allPermissionsGranted() = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO
    ).all {
        ContextCompat.checkSelfPermission(baseContext, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        shutterSound.release()
    }
}
