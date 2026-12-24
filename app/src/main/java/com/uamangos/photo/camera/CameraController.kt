package com.uamangos.photo.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.uamangos.photo.gl.PhotoRenderer
import com.uamangos.photo.mediapipe.FaceLandmarkerHelper
import com.uamangos.photo.ui.ScreenEffects
import com.uamangos.photo.ui.UiCameraStatus
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Связывает CameraX (фронтальная камера), MediaPipe Face Landmarker
 * (LIVE_STREAM), OpenGL-рендерер и сохранение снимков в галерею (MediaStore).
 *
 * Поток кадров:
 *  - CameraX Preview -> SurfaceTexture -> OpenGL ES 3.0 ([PhotoRenderer]),
 *    где применяются шейдерное сглаживание кожи и AR-маска;
 *  - CameraX ImageAnalysis -> NV21 -> JPEG/Bitmap -> MediaPipe detectAsync
 *    (478 точек) -> [latestLandmarks] для рендерера.
 */
class CameraController(context: Context) {

    private val appContext = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)

    /** Поток для анализа кадров MediaPipe и сохранения фото. */
    val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "photo-analysis")
    }

    private val faceHelper = FaceLandmarkerHelper(appContext)

    /** Эффекты, читаемые рендерером на GL-потоке. */
    val effects = ScreenEffects()

    /** OpenGL-рендерер превью. */
    val renderer = PhotoRenderer(this)

    /** Последние 478 точек лица [x,y,z,...] в координатах вертикального кадра. */
    val latestLandmarks: FloatArray?
        get() = faceHelper.latestLandmarks

    /** Соотношение сторон вертикального кадра камеры (ширина / высота). */
    @Volatile
    var frameAspect: Float = 0.75f

    private val _uiState = mutableStateOf(UiCameraStatus())
    val uiState: State<UiCameraStatus> get() = _uiState

    private var cameraProvider: ProcessCameraProvider? = null
    private var lifecycleOwner: LifecycleOwner? = null
    private var pendingSurfaceRequest: SurfaceRequest? = null

    @Volatile
    private var cameraSurface: Surface? = null

    @Volatile
    private var lastAnalysisTs = 0L

    /**
     * Привязать фронтальную камеру к жизненному циклу.
     * Вызывается после получения разрешений (и может вызываться повторно).
     */
    fun bindCamera(owner: LifecycleOwner) {
        lifecycleOwner = owner
        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                provider.unbindAll()

                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(mainExecutor) { request ->
                    onSurfaceRequest(request)
                }

                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analysisExecutor) { image ->
                    analyzeFrame(image)
                }

                val selector = CameraSelector.Builder()
                    .requireLensFacing(CameraSelector.LENS_FACING_FRONT)
                    .build()

                provider.bindToLifecycle(owner, selector, preview, analysis)
                _uiState.value = _uiState.value.copy(ready = true, error = null)
            } catch (t: Throwable) {
                Log.e(TAG, "Не удалось привязать камеру", t)
                _uiState.value = UiCameraStatus(
                    ready = false,
                    error = t.message ?: "Не удалось открыть камеру",
                )
            }
        }, mainExecutor)
    }

    /** Показать ошибку в UI (например, отказ в разрешении). */
    fun setError(message: String) {
        _uiState.value = _uiState.value.copy(ready = false, error = message)
    }

    // -------------------------------------------------------------- preview

    private fun onSurfaceRequest(request: SurfaceRequest) {
        val surface = cameraSurface
        if (surface != null && surface.isValid) {
            request.provideSurface(surface, mainExecutor) { }
        } else {
            pendingSurfaceRequest = request
            request.addRequestCancellationListener(mainExecutor) {
                if (pendingSurfaceRequest === request) {
                    pendingSurfaceRequest = null
                }
            }
        }
    }

    /**
     * Вызывается GL-потоком из [PhotoRenderer.onSurfaceCreated], когда
     * создана OES-текстура и Surface для приёма кадров камеры.
     */
    fun onCameraSurfaceReady(surface: Surface) {
        mainExecutor.execute {
            cameraSurface = surface
            val pending = pendingSurfaceRequest
            if (pending != null) {
                pendingSurfaceRequest = null
                if (surface.isValid) {
                    pending.provideSurface(surface, mainExecutor) { }
                }
            } else if (_uiState.value.ready) {
                // EGL-контекст пересоздан — перепривязываем камеру,
                // чтобы CameraX запросил новый Surface.
                lifecycleOwner?.let { bindCamera(it) }
            }
        }
    }

    // ------------------------------------------------------------- analysis

    private fun analyzeFrame(image: ImageProxy) {
        try {
            val now = SystemClock.uptimeMillis()
            if (now - lastAnalysisTs < FRAME_INTERVAL_MS) {
                return
            }
            lastAnalysisTs = now

            val width = image.width
            val height = image.height
            val rotation = image.imageInfo.rotationDegrees
            val uprightW = if (rotation == 90 || rotation == 270) height else width
            val uprightH = if (rotation == 90 || rotation == 270) width else height
            frameAspect = uprightW.toFloat() / uprightH.toFloat().coerceAtLeast(1f)

            val nv21 = yuv420ToNv21(image)
            val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
            val baos = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, width, height), 75, baos)
            val bytes = baos.toByteArray()

            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (bitmap != null) {
                faceHelper.detectAsync(bitmap, rotation, now)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Ошибка анализа кадра", t)
        } finally {
            image.close()
        }
    }

    /** Преобразование YUV_420_888 (CameraX ImageProxy) в NV21. */
    private fun yuv420ToNv21(image: ImageProxy): ByteArray {
        val width = image.width
        val height = image.height
        val ySize = width * height
        val nv21 = ByteArray(ySize * 3 / 2)

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuffer = yPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        var pos = 0
        for (row in 0 until height) {
            val rowOffset = row * yRowStride
            if (yPixelStride == 1) {
                yBuffer.position(rowOffset)
                yBuffer.get(nv21, pos, width)
                pos += width
            } else {
                for (col in 0 until width) {
                    nv21[pos++] = yBuffer.get(rowOffset + col * yPixelStride)
                }
            }
        }

        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        val uvRowStride = uPlane.rowStride
        val uvPixelStride = uPlane.pixelStride
        val uvWidth = width / 2
        val uvHeight = height / 2
        for (row in 0 until uvHeight) {
            val rowOffset = row * uvRowStride
            for (col in 0 until uvWidth) {
                val index = rowOffset + col * uvPixelStride
                nv21[pos++] = vBuffer.get(index)
                nv21[pos++] = uBuffer.get(index)
            }
        }
        return nv21
    }

    // ---------------------------------------------------------------- photo

    /** Нажатие кнопки съёмки: рендерер читает кадр и вызывает onPhotoCaptured. */
    fun takePhoto() {
        if (!_uiState.value.ready) return
        renderer.requestCapture()
        mainExecutor.execute {
            renderer.view?.requestRender()
        }
    }

    /** Вызывается GL-потоком с готовым кадром (со всеми эффектами). */
    fun onPhotoCaptured(bitmap: Bitmap) {
        analysisExecutor.execute {
            try {
                saveToGallery(bitmap)
                bitmap.recycle()
                mainExecutor.execute {
                    _uiState.value = _uiState.value.copy(photoSavedAt = SystemClock.elapsedRealtime())
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Не удалось сохранить фото", t)
                bitmap.recycle()
                mainExecutor.execute {
                    _uiState.value = _uiState.value.copy(
                        error = "Не удалось сохранить фото: ${t.message ?: "ошибка"}",
                    )
                }
            }
        }
    }

    private fun saveToGallery(bitmap: Bitmap) {
        val name = "Photo_${System.currentTimeMillis()}.jpg"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + File.separator + ALBUM_DIR,
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = appContext.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore insert failed")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                } ?: error("openOutputStream failed")
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                ALBUM_DIR,
            )
            if (!dir.exists() && !dir.mkdirs()) {
                error("Не удалось создать папку $ALBUM_DIR")
            }
            val file = File(dir, name)
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                @Suppress("DEPRECATION")
                put(MediaStore.Images.Media.DATA, file.absolutePath)
            }
            appContext.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values,
            )
        }
    }

    fun close() {
        cameraProvider?.unbindAll()
        cameraProvider = null
        pendingSurfaceRequest = null
        analysisExecutor.shutdown()
        try {
            analysisExecutor.awaitTermination(1, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        faceHelper.close()
    }

    companion object {
        private const val TAG = "CameraController"
        private const val ALBUM_DIR = "Photo"
        private const val FRAME_INTERVAL_MS = 66L
    }
}
