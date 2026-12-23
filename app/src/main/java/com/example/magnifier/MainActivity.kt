package com.example.magnifier

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.hardware.camera2.CameraCharacteristics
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
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.ResolutionSelector
import androidx.camera.core.AspectRatio
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var frozenImageView: ImageView
    private lateinit var infoText: TextView
    private lateinit var zoomText: TextView
    private lateinit var zoomSeekBar: SeekBar
    private lateinit var freezeBtn: Button
    private lateinit var lensBtn: Button
    private lateinit var torchBtn: Button
    private lateinit var nightBtn: Button
    private lateinit var bwBtn: Button
    private lateinit var saveBtn: Button

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null

    private var backCameraSelectors: List<Pair<String, CameraSelector>> = emptyList()
    private var currentLensIndex = 0

    private var isFrozen = false
    private var isCapturingFreeze = false
    private var torchEnabled = false
    private var nightMode = false
    private var highContrastBw = false

    private var minZoom = 1f
    private var hardwareMaxZoom = 5f
    private var uiMaxZoom = 12f
    private var currentZoom = 1f
    private var frozenBitmap: Bitmap? = null

    private var lastTouchX = 0f
    private var lastTouchY = 0f

    private lateinit var cameraExecutor: ExecutorService

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                initCameraProviderAndStart()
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
            initCameraProviderAndStart()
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

        infoText = TextView(this).apply {
            text = "العدسة: افتراضي"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#99000000"))
            setPadding(24, 10, 24, 10)
            textSize = 12f
            val params = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                setMargins(16, 16, 16, 16)
            }
            layoutParams = params
        }

        viewport.addView(previewView)
        viewport.addView(frozenImageView)
        viewport.addView(infoText)

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1E1E1E"))
            setPadding(32, 22, 32, 32)
        }

        val zoomHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val zoomLabel = TextView(this).apply {
            text = "التكبير (الحد البصري/النظامي يحدد الوضوح)"
            setTextColor(Color.parseColor("#E0E0E0"))
            textSize = 13f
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
            setPadding(0, 14, 0, 0)
        }

        freezeBtn = makeButton("تجميد HQ") { toggleFreezeHighRes() }
        lensBtn = makeButton("تبديل العدسة") { switchLens() }
        torchBtn = makeButton("الفلاش") { toggleTorch() }

        row1.addView(freezeBtn)
        row1.addView(space())
        row1.addView(lensBtn)
        row1.addView(space())
        row1.addView(torchBtn)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 10, 0, 0)
        }

        nightBtn = makeButton("وضع ليلي") { toggleNightMode() }
        bwBtn = makeButton("تباين عالٍ") { toggleHighContrastBw() }
        saveBtn = makeButton("حفظ") { savePhoto() }

        row2.addView(nightBtn)
        row2.addView(space())
        row2.addView(bwBtn)
        row2.addView(space())
        row2.addView(saveBtn)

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
        layoutParams = LinearLayout.LayoutParams(12, 1)
    }

    private fun initCameraProviderAndStart() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            cameraProvider = provider
            discoverBackCameras(provider)
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun discoverBackCameras(provider: ProcessCameraProvider) {
        val list = mutableListOf<Pair<String, CameraSelector>>()
        val backInfos = provider.availableCameraInfos.filter { info ->
            try {
                info.lensFacing == CameraSelector.LENS_FACING_BACK
            } catch (_: Exception) {
                false
            }
        }

        backInfos.forEachIndexed { index, info ->
            val camera2Info = Camera2CameraInfo.from(info)
            val id = camera2Info.cameraId
            val focalLengths = camera2Info.getCameraCharacteristic(
                CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
            )
            val maxFocal = focalLengths?.maxOrNull() ?: 0f
            val label = "عدسة ${index + 1} (${String.format("%.1fmm", maxFocal)})"

            val selector = CameraSelector.Builder()
                .addCameraFilter { infos -> infos.filter { Camera2CameraInfo.from(it).cameraId == id } }
                .build()
            list.add(label to selector)
        }

        backCameraSelectors = if (list.isNotEmpty()) {
            list
        } else {
            listOf("خلفي افتراضي" to CameraSelector.DEFAULT_BACK_CAMERA)
        }
        currentLensIndex = 0
    }

    private fun buildColorMatrix(): ColorMatrix {
        val cm = ColorMatrix()
        if (highContrastBw) {
            val sat = ColorMatrix().apply { setSaturation(0f) }
            val contrast = if (nightMode) 1.35f else 1.4f
            val brightness = if (nightMode) 20f else 8f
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
            val contrast = 1.12f
            val brightness = 28f
            val translate = (-0.5f * contrast + 0.5f) * 255f + brightness
            cm.set(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        }
        return cm
    }

    private fun applyColorFilters() {
        val matrix = buildColorMatrix()
        val filter = ColorMatrixColorFilter(matrix)
        val hasFilter = nightMode || highContrastBw
        val paint = if (hasFilter) Paint().apply { colorFilter = filter } else null
        previewView.setLayerType(
            if (hasFilter) LinearLayout.LAYER_TYPE_HARDWARE else LinearLayout.LAYER_TYPE_NONE,
            paint
        )
        frozenImageView.colorFilter = if (hasFilter) filter else null
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        val (lensLabel, selector) = backCameraSelectors[currentLensIndex]

        val resolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()

        val preview = Preview.Builder()
            .setResolutionSelector(resolutionSelector)
            .build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }

        val captureMode = if (nightMode) {
            ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
        } else {
            ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
        }

        imageCapture = ImageCapture.Builder()
            .setResolutionSelector(resolutionSelector)
            .setCaptureMode(captureMode)
            .build()

        try {
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, preview, imageCapture)

            if (torchEnabled && camera?.cameraInfo?.hasFlashUnit() == true) {
                camera?.cameraControl?.enableTorch(true)
            }

            val zoomState = camera?.cameraInfo?.zoomState?.value
            if (zoomState != null) {
                minZoom = zoomState.minZoomRatio
                hardwareMaxZoom = zoomState.maxZoomRatio
                // سقف منطقي لتقليل التشويش العشوائي؛ نعتمد على عدسة التجميد عالية الدقة للتفاصيل
                uiMaxZoom = hardwareMaxZoom.coerceAtLeast(6f).coerceAtMost(12f)
                currentZoom = currentZoom.coerceIn(minZoom, uiMaxZoom)
                val progress = ((currentZoom - minZoom) / (uiMaxZoom - minZoom).coerceAtLeast(0.01f) * 1000f)
                    .toInt().coerceIn(0, 1000)
                zoomSeekBar.progress = progress
                applyZoom(currentZoom)
            }

            infoText.text = "$lensLabel | أقصى عتادي: ${String.format("%.1f×", hardwareMaxZoom)}"
            applyColorFilters()
        } catch (e: Exception) {
            Toast.makeText(this, "تعذر تشغيل الكاميرا", Toast.LENGTH_SHORT).show()
        }
    }

    private fun switchLens() {
        if (backCameraSelectors.size <= 1) {
            Toast.makeText(this, "لا توجد عدسات خلفية إضافية متاحة", Toast.LENGTH_SHORT).show()
            return
        }
        if (isFrozen) unfreeze()
        currentLensIndex = (currentLensIndex + 1) % backCameraSelectors.size
        bindCamera()
    }

    private fun applyZoom(ratio: Float) {
        currentZoom = ratio
        zoomText.text = String.format("%.1f×", ratio)

        if (!isFrozen) {
            val hwRatio = ratio.coerceIn(minZoom, hardwareMaxZoom)
            camera?.cameraControl?.setZoomRatio(hwRatio)
            // لا نضاعف المعاينة الرقمية فوق حد النظام حتى لا تزداد الضبابية
            previewView.scaleX = 1f
            previewView.scaleY = 1f
        } else {
            frozenBitmap?.let {
                val scale = (ratio / minZoom).coerceIn(1f, 6f)
                frozenImageView.scaleX = scale
                frozenImageView.scaleY = scale
            }
        }
    }

    private fun toggleFreezeHighRes() {
        if (isFrozen) {
            unfreeze()
            return
        }
        if (isCapturingFreeze) return
        val capture = imageCapture ?: return

        isCapturingFreeze = true
        freezeBtn.isEnabled = false
        freezeBtn.text = "جاري الالتقاط..."

        capture.takePicture(
            cameraExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bitmap = imageProxyToBitmap(image)
                    image.close()
                    runOnUiThread {
                        isCapturingFreeze = false
                        freezeBtn.isEnabled = true
                        if (bitmap != null) {
                            frozenBitmap = bitmap
                            isFrozen = true
                            frozenImageView.translationX = 0f
                            frozenImageView.translationY = 0f
                            frozenImageView.setImageBitmap(bitmap)
                            frozenImageView.visibility = ImageView.VISIBLE
                            previewView.visibility = ImageView.GONE
                            freezeBtn.text = "إلغاء التجميد"
                            applyZoom(currentZoom)
                        } else {
                            freezeBtn.text = "تجميد HQ"
                            Toast.makeText(this@MainActivity, "تعذر قراءة الصورة", Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    runOnUiThread {
                        isCapturingFreeze = false
                        freezeBtn.isEnabled = true
                        freezeBtn.text = "تجميد HQ"
                        // fallback سريع من المعاينة إذا فشل الالتقاط
                        val fallback = previewView.bitmap ?: return@runOnUiThread
                        frozenBitmap = fallback
                        isFrozen = true
                        frozenImageView.translationX = 0f
                        frozenImageView.translationY = 0f
                        frozenImageView.setImageBitmap(fallback)
                        frozenImageView.visibility = ImageView.VISIBLE
                        previewView.visibility = ImageView.GONE
                        freezeBtn.text = "إلغاء التجميد"
                        applyZoom(currentZoom)
                    }
                }
            }
        )
    }

    private fun unfreeze() {
        isFrozen = false
        frozenBitmap = null
        frozenImageView.scaleX = 1f
        frozenImageView.scaleY = 1f
        frozenImageView.translationX = 0f
        frozenImageView.translationY = 0f
        frozenImageView.visibility = ImageView.GONE
        previewView.visibility = ImageView.VISIBLE
        freezeBtn.text = "تجميد HQ"
        applyZoom(currentZoom)
    }

    private fun imageProxyToBitmap(image: ImageProxy): Bitmap? {
        return try {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            rotateBitmap(decoded, image.imageInfo.rotationDegrees.toFloat())
        } catch (_: Exception) {
            null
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
        torchBtn.setBackgroundColor(Color.parseColor(if (torchEnabled) "#26486B" else "#2C2C2C"))
    }

    private fun toggleNightMode() {
        nightMode = !nightMode
        nightBtn.text = if (nightMode) "الوضع العادي" else "وضع ليلي"
        nightBtn.setBackgroundColor(Color.parseColor(if (nightMode) "#26486B" else "#2C2C2C"))
        bindCamera()
    }

    private fun toggleHighContrastBw() {
        highContrastBw = !highContrastBw
        bwBtn.text = if (highContrastBw) "ألوان طبيعية" else "تباين عالٍ"
        bwBtn.setBackgroundColor(Color.parseColor(if (highContrastBw) "#26486B" else "#2C2C2C"))
        applyColorFilters()
    }

    private fun savePhoto() {
        if (isFrozen && frozenBitmap != null) {
            saveBitmapToGallery(applyBitmapColorMatrix(frozenBitmap!!))
            return
        }
        val capture = imageCapture ?: return
        capture.takePicture(
            cameraExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bmp = imageProxyToBitmap(image)
                    image.close()
                    if (bmp != null) {
                        runOnUiThread { saveBitmapToGallery(applyBitmapColorMatrix(bmp)) }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "فشل حفظ الصورة", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    private fun applyBitmapColorMatrix(source: Bitmap): Bitmap {
        if (!nightMode && !highContrastBw) return source
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(buildColorMatrix()) }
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
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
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
