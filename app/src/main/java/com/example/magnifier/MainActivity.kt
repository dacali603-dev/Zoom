package com.example.magnifier

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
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
    private lateinit var nightBtn: Button
    private lateinit var bwBtn: Button
    private lateinit var saveBtn: Button

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var isFrozen = false
    private var torchEnabled = false
    private var nightMode = false
    private var highContrastBw = false

    private var minZoom = 1f
    private var hardwareMaxZoom = 5f
    private var uiMaxZoom = 25f
    private var currentZoom = 1f
    private var frozenBitmap: Bitmap? = null

    private var lastTouchX = 0f
    private var lastTouchY = 0f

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
            clipChildren = true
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

            setOnTouchListener { v, event ->
                if (!isFrozen) return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        lastTouchX = event.x
                        lastTouchY = event.y
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.x - lastTouchX
                        val dy = event.y - lastTouchY
                        lastTouchX = event.x
                        lastTouchY = event.y

                        val maxPanX = (v.width * (v.scaleX - 1f)) / 2f
                        val maxPanY = (v.height * (v.scaleY - 1f)) / 2f

                        v.translationX = (v.translationX + dx).coerceIn(-maxPanX, maxPanX)
                        v.translationY = (v.translationY + dy).coerceIn(-maxPanY, maxPanY)
                        true
                    }
                    else -> false
                }
            }
        }

        viewport.addView(previewView)
        viewport.addView(frozenImageView)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1E1E1E"))
            setPadding(32, 24, 32, 32)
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
                    val ratio = minZoom + (uiMaxZoom - minZoom) * (progress / 1000f)
                    applyZoom(ratio)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 16, 0, 0)
        }

        freezeBtn = makeButton("تجميد") { toggleFreeze() }
        torchBtn = makeButton("الفلاش") { toggleTorch() }
        saveBtn = makeButton("حفظ") { savePhoto() }

        row1.addView(freezeBtn)
        row1.addView(space())
        row1.addView(torchBtn)
        row1.addView(space())
        row1.addView(saveBtn)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 12, 0, 0)
        }

        nightBtn = makeButton("وضع ليلي") { toggleNightMode() }
        bwBtn = makeButton("تباين عالٍ") { toggleHighContrastBw() }

        row2.addView(nightBtn)
        row2.addView(space())
        row2.addView(bwBtn)

        panel.addView(zoomHeader)
        panel.addView(zoomSeekBar)
        panel.addView(row1)
        panel.addView(row2)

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
        layoutParams = LinearLayout.LayoutParams(14, 1)
    }

    private fun buildColorMatrix(): ColorMatrix {
        val cm = ColorMatrix()
        if (highContrastBw) {
            val sat = ColorMatrix().apply { setSaturation(0f) }
            val contrast = if (nightMode) 1.65f else 1.45f
            val brightness = if (nightMode) 45f else 10f
            val translate = (-0.5f * contrast + 0.5f) * 255f + brightness
            val cMatrix = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            cm.postConcat(sat)
            cm.postConcat(cMatrix)
        } else if (nightMode) {
            val contrast = 1.25f
            val brightness = 55f
            val translate = (-0.5f * contrast + 0.5f) * 255f + brightness
            cm.set(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast * 0.95f, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        }
        return cm
    }

    private fun applyColorFilters() {
        val matrix = buildColorMatrix()
        val filter = ColorMatrixColorFilter(matrix)

        val paint = Paint().apply { colorFilter = filter }
        previewView.setLayerType(LinearLayout.LAYER_TYPE_HARDWARE, paint)
        frozenImageView.colorFilter = filter
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val cameraProvider = providerFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val captureMode = if (nightMode) {
                ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
            } else {
                ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
            }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(captureMode)
                .build()

            val selector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(this, selector, preview, imageCapture)

                if (torchEnabled && camera?.cameraInfo?.hasFlashUnit() == true) {
                    camera?.cameraControl?.enableTorch(true)
                }

                val zoomState = camera?.cameraInfo?.zoomState?.value
                if (zoomState != null) {
                    minZoom = zoomState.minZoomRatio
                    hardwareMaxZoom = zoomState.maxZoomRatio
                    uiMaxZoom = hardwareMaxZoom.coerceAtLeast(15f).coerceAtMost(30f)
                    applyZoom(currentZoom.coerceIn(minZoom, uiMaxZoom))
                }
                applyColorFilters()
            } catch (e: Exception) {
                Toast.makeText(this, "تعذر تشغيل الكاميرا", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun applyZoom(ratio: Float) {
        currentZoom = ratio
        zoomText.text = String.format("%.1f×", ratio)

        if (!isFrozen) {
            val hwRatio = ratio.coerceIn(minZoom, hardwareMaxZoom)
            camera?.cameraControl?.setZoomRatio(hwRatio)

            val extraScale = if (ratio > hardwareMaxZoom) ratio / hardwareMaxZoom else 1f
            previewView.scaleX = extraScale
            previewView.scaleY = extraScale
        } else {
            frozenBitmap?.let { bmp ->
                val scale = (ratio / minZoom).coerceIn(1f, 8f)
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
            previewView.scaleX = 1f
            previewView.scaleY = 1f
            frozenImageView.translationX = 0f
            frozenImageView.translationY = 0f
            frozenImageView.setImageBitmap(bitmap)
            frozenImageView.visibility = ImageView.VISIBLE
            previewView.visibility = ImageView.GONE
            freezeBtn.text = "إلغاء التجميد"
            applyZoom(currentZoom)
        } else {
            isFrozen = false
            frozenBitmap = null
            frozenImageView.scaleX = 1f
            frozenImageView.scaleY = 1f
            frozenImageView.translationX = 0f
            frozenImageView.translationY = 0f
            frozenImageView.visibility = ImageView.GONE
            previewView.visibility = ImageView.VISIBLE
            freezeBtn.text = "تجميد"
            applyZoom(currentZoom)
        }
    }

    private fun toggleTorch() {
        val cam = camera ?: return
        if (!cam.cameraInfo.hasFlashUnit()) {
            Toast.makeText(this, "الفلاش غير متوفر", Toast.LENGTH_SHORT).show()
            return
        }
        torchEnabled = !torchEnabled
        cam.cameraControl.enableTorch(torchEnabled)
        torchBtn.text = if (torchEnabled) "إطفاء الفلاش" else "الفلاش"
        torchBtn.setBackgroundColor(
            Color.parseColor(if (torchEnabled) "#26486B" else "#2C2C2C")
        )
    }

    private fun toggleNightMode() {
        nightMode = !nightMode
        nightBtn.text = if (nightMode) "الوضع العادي" else "وضع ليلي"
        nightBtn.setBackgroundColor(
            Color.parseColor(if (nightMode) "#26486B" else "#2C2C2C")
        )
        applyColorFilters()
        startCamera()
        Toast.makeText(
            this,
            if (nightMode) "تم تفعيل الوضع الليلي (جودة أعلى للالتقاط)" else "تم إيقاف الوضع الليلي",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun toggleHighContrastBw() {
        highContrastBw = !highContrastBw
        bwBtn.text = if (highContrastBw) "ألوان طبيعية" else "تباين عالٍ"
        bwBtn.setBackgroundColor(
            Color.parseColor(if (highContrastBw) "#26486B" else "#2C2C2C")
        )
        applyColorFilters()
    }

    private fun savePhoto() {
        if (isFrozen && frozenBitmap != null) {
            val filtered = applyBitmapColorMatrix(frozenBitmap!!)
            saveBitmapToGallery(filtered)
            return
        }

        val capture = imageCapture ?: return
        capture.takePicture(
            cameraExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bitmap = image.toBitmap()
                    val rotated = rotateBitmap(bitmap, image.imageInfo.rotationDegrees.toFloat())
                    val filtered = applyBitmapColorMatrix(rotated)
                    image.close()
                    runOnUiThread { saveBitmapToGallery(filtered) }
                }

                override fun onError(exception: ImageCaptureException) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "فشل التقاط الصورة", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    private fun applyBitmapColorMatrix(source: Bitmap): Bitmap {
        if (!nightMode && !highContrastBw) return source
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(buildColorMatrix())
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return output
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
