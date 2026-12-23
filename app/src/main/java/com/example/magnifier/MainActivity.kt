package com.example.magnifier

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var frozenImageView: ImageView
    private lateinit var zoomText: TextView
    private lateinit var zoomSeekBar: SeekBar
    private lateinit var freezeBtn: Button
    private lateinit var torchBtn: Button
    private lateinit var saveBtn: Button

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var isFrozen = false
    private var torchEnabled = false
    private var minZoom = 1f
    private var maxZoom = 5f
    private var currentZoom = 1f
    private var frozenBitmap: Bitmap? = null

    private lateinit var cameraExecutor: ExecutorService

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startCamera()
            } else {
                Toast.makeText(this, "يلزم منح صلاحية الكاميرا", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()

        buildUi()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val viewport = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setBackgroundColor(Color.BLACK)
        }

        previewView = PreviewView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }

        frozenImageView = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = ImageView.GONE
            setBackgroundColor(Color.BLACK)
        }

        viewport.addView(previewView)
        viewport.addView(frozenImageView)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1E1E1E"))
            setPadding(36, 28, 36, 36)
        }

        val zoomHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val zoomLabel = TextView(this).apply {
            text = "مستوى التكبير"
            setTextColor(Color.parseColor("#E0E0E0"))
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        zoomText = TextView(this).apply {
            text = "1.0×"
            setTextColor(Color.parseColor("#4DA3FF"))
            textSize = 16f
        }

        zoomHeader.addView(zoomLabel)
        zoomHeader.addView(zoomText)

        zoomSeekBar = SeekBar(this).apply {
            max = 1000
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val ratio = minZoom + (maxZoom - minZoom) * (progress / 1000f)
                    applyZoom(ratio)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }

        val buttonsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 20, 0, 0)
        }

        freezeBtn = makeButton("تجميد") { toggleFreeze() }
        torchBtn = makeButton("الفلاش") { toggleTorch() }
        saveBtn = makeButton("حفظ") { savePhoto() }

        buttonsRow.addView(freezeBtn)
        buttonsRow.addView(space())
        buttonsRow.addView(torchBtn)
        buttonsRow.addView(space())
        buttonsRow.addView(saveBtn)

        panel.addView(zoomHeader)
        panel.addView(zoomSeekBar)
        panel.addView(buttonsRow)

        root.addView(viewport)
        root.addView(panel)
        setContentView(root)
    }

    private fun makeButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2C2C2C"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onClick() }
        }
    }

    private fun space() = TextView(this).apply {
        layoutParams = LinearLayout.LayoutParams(16, 1)
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val cameraProvider = providerFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()

            val selector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(this, selector, preview, imageCapture)

                val zoomState = camera?.cameraInfo?.zoomState?.value
                if (zoomState != null) {
                    minZoom = zoomState.minZoomRatio
                    maxZoom = zoomState.maxZoomRatio.coerceAtMost(10f)
                    applyZoom(minZoom)
                }
            } catch (e: Exception) {
                Toast.makeText(this, "تعذر تشغيل الكاميرا", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun applyZoom(ratio: Float) {
        currentZoom = ratio
        zoomText.text = String.format("%.1f×", ratio)

        if (!isFrozen) {
            camera?.cameraControl?.setZoomRatio(ratio)
        } else {
            frozenBitmap?.let { bmp ->
                val scale = (ratio / minZoom).coerceAtLeast(1f)
                frozenImageView.scaleX = scale
                frozenImageView.scaleY = scale
                frozenImageView.setImageBitmap(bmp)
            }
        }
    }

    private fun toggleFreeze() {
        if (!isFrozen) {
            val bitmap = previewView.bitmap ?: return
            frozenBitmap = bitmap
            isFrozen = true
            frozenImageView.setImageBitmap(bitmap)
            frozenImageView.visibility = ImageView.VISIBLE
            previewView.visibility = ImageView.GONE
            freezeBtn.text = "إلغاء التجميد"
        } else {
            isFrozen = false
            frozenBitmap = null
            frozenImageView.scaleX = 1f
            frozenImageView.scaleY = 1f
            frozenImageView.visibility = ImageView.GONE
            previewView.visibility = ImageView.VISIBLE
            freezeBtn.text = "تجميد"
            applyZoom(currentZoom)
        }
    }

    private fun toggleTorch() {
        val cam = camera ?: return
        val hasFlash = cam.cameraInfo.hasFlashUnit()
        if (!hasFlash) {
            Toast.makeText(this, "الفلاش غير متوفر", Toast.LENGTH_SHORT).show()
            return
        }
        torchEnabled = !torchEnabled
        cam.cameraControl.enableTorch(torchEnabled)
        torchBtn.text = if (torchEnabled) "إطفاء الفلاش" else "الفلاش"
    }

    private fun savePhoto() {
        if (isFrozen && frozenBitmap != null) {
            saveBitmapToGallery(frozenBitmap!!)
            return
        }

        val capture = imageCapture ?: return
        capture.takePicture(
            cameraExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bitmap = image.toBitmap()
                    val rotated = rotateBitmap(bitmap, image.imageInfo.rotationDegrees.toFloat())
                    image.close()
                    runOnUiThread { saveBitmapToGallery(rotated) }
                }

                override fun onError(exception: ImageCaptureException) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "فشل التقاط الصورة", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    private fun rotateBitmap(source: Bitmap, angle: Float): Bitmap {
        if (angle == 0f) return source
        val matrix = Matrix().apply { postRotate(angle) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private fun saveBitmapToGallery(bitmap: Bitmap) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "magnifier_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CameraMagnifier")
            }
        }

        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri == null) {
            Toast.makeText(this, "تعذر إنشاء ملف الحفظ", Toast.LENGTH_SHORT).show()
            return
        }

        contentResolver.openOutputStream(uri)?.use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
        }
        Toast.makeText(this, "تم حفظ الصورة في المعرض", Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }
}
