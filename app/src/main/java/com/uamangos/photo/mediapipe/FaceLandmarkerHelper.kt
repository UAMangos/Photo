package com.uamangos.photo.mediapipe

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.ErrorListener
import com.google.mediapipe.tasks.core.OutputHandler
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult

/**
 * Обёртка над Google MediaPipe Face Landmarker в режиме LIVE_STREAM.
 *
 * Модель `face_landmarker.task` должна лежать в app/src/main/assets/.
 * Результаты приходят асинхронно (478 точек: x, y, z в нормализованных
 * координатах обработанного/повёрнутого изображения) и складываются
 * в [latestLandmarks], откуда их читает OpenGL-поток для отрисовки AR-маски.
 */
class FaceLandmarkerHelper(context: Context) : AutoCloseable {

    private val appContext = context.applicationContext
    private var landmarker: FaceLandmarker? = null

    /** Плоский массив [x0,y0,z0, x1,y1,z1, ...] для 478 точек лица. */
    @Volatile
    var latestLandmarks: FloatArray? = null
        private set

    @Volatile
    var latestTimestampMs: Long = 0L
        private set

    init {
        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(ASSET_NAME)
                .build()

            val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumFaces(1)
                .setMinFaceDetectionConfidence(0.5f)
                .setMinFacePresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .setOutputFaceBlendshapes(false)
                .setOutputFacialTransformationMatrixes(false)
                .setResultListener(object : OutputHandler.ResultListener<FaceLandmarkerResult, MPImage> {
                    override fun run(result: FaceLandmarkerResult, input: MPImage) {
                        handleResult(result)
                    }
                })
                .setErrorListener(object : ErrorListener {
                    override fun onError(e: RuntimeException) {
                        Log.e(TAG, "FaceLandmarker error: ${e.message}", e)
                    }
                })
                .build()

            landmarker = FaceLandmarker.createFromOptions(appContext, options)
        } catch (t: Throwable) {
            Log.e(TAG, "Не удалось создать FaceLandmarker (проверьте assets/$ASSET_NAME)", t)
        }
    }

    private fun handleResult(result: FaceLandmarkerResult) {
        try {
            val face = result.faceLandmarks().firstOrNull() ?: return
            val data = FloatArray(face.size * 3)
            var i = 0
            for (p in face) {
                data[i++] = p.x()
                data[i++] = p.y()
                data[i++] = p.z()
            }
            latestLandmarks = data
            latestTimestampMs = result.timestampMs()
        } catch (t: Throwable) {
            Log.e(TAG, "Не удалось разобрать результат FaceLandmarker", t)
        }
    }

    /**
     * Отправить кадр на асинхронный трекинг.
     * [rotationDegrees] — поворот кадра для приведения к вертикальной ориентации.
     * [timestampMs] должен строго возрастать.
     */
    fun detectAsync(bitmap: Bitmap, rotationDegrees: Int, timestampMs: Long) {
        val lm = landmarker ?: return
        try {
            val mpImage = BitmapImageBuilder(bitmap).build()
            val options = ImageProcessingOptions.builder()
                .setRotationDegrees(rotationDegrees)
                .build()
            lm.detectAsync(mpImage, options, timestampMs)
        } catch (t: Throwable) {
            Log.e(TAG, "detectAsync failed", t)
        }
    }

    override fun close() {
        try {
            landmarker?.close()
        } catch (_: Throwable) {
        }
        landmarker = null
        latestLandmarks = null
    }

    companion object {
        private const val TAG = "FaceLandmarkerHelper"
        const val ASSET_NAME = "face_landmarker.task"
    }
}
