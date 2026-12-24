package com.uamangos.photo.mediapipe

import com.google.mediapipe.tasks.vision.FaceLandmarker
import com.google.mediapipe.tasks.vision.FaceLandmarkerOptions
import com.google.mediapipe.tasks.vision.FaceLandmarkerResult
import com.google.mediapipe.tasks.vision.LiveStreamMode

/**
 * Wrapper around the Google MediaPipe FaceLandmarker (live-stream mode).
 *
 * Live-stream mode is used so the model can continuously process frames
 * from the CameraX ImageProxy via the analysis executor, without needing to
 * copy the bitmap to a file each time. The task asset file `face_landmarker.task`
 * must be present in app/src/main/assets/.
 *
 * Result callbacks are called on the executor thread.
 */
class FaceLandmarker : AutoCloseable {

    private val options = FaceLandmarkerOptions.builder()
        .setBaseOptions(
            com.google.mediapipe.tasks.vision.BaseOptions.builder()
                .setAssetFilePath("face_landmarker.task")
                .setModelAssetPath("face_landmarker.task")
                .useNativeContinuousVision()
                .build()
        )
        .setRunningMode(LiveStreamMode.LIVE_STREAM)
        .setResultListener(faceLandmarkerListener)
        .build()

    /** Starts live-stream inference (must be called after the task file is loaded). */
    fun start() {
        try {
            faceLandmarker = FaceLandmarker.createFromOptions(
                // Live-stream mode cannot be re-created after initial creation;
                // we expose the options to the task builder below.
                com.google.mediapipe.tasks.vision.FaceLandmarkerOptions(options)
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /** Convenience: same as start() but ensures asset path is correct. */
    fun init(assetPath: String) {
        val opts = FaceLandmarkerOptions.builder()
            .setBaseOptions(
                com.google.mediapipe.tasks.vision.BaseOptions.builder()
                    .setAssetFilePath(assetPath)
                    .setModelAssetPath(assetPath)
                    .useNativeContinuousVision()
                    .build()
            )
            .setRunningMode(LiveStreamMode.LIVE_STREAM)
            .setResultListener(faceLandmarkerListener)
            .build()
        faceLandmarker = FaceLandmarker.createFromOptions(opts)
    }

    /** Live-stream dispatch: called on the executor when a new result is available. */
    private val faceLandmarkerListener = object :
        com.google.mediapipe.tasks.vision.FaceLandmarkerResultListener {
        override fun onResult(result: FaceLandmarkerResult, timestamp: Long) {
            // Store the fresh detection in a thread-safe slot read by the GL thread.
            val landmarks = result.faceLandmarks?.let { list ->
                list.mapNotNull { it }
            } ?: emptyList()
            val handedness = result.faceLandmarks?.isNotEmpty() == true
                ? result.faceDetectionCategories?.firstOrNull()?.label
                : null
            val face = FaceLandmarkerFrame(
                timestamp = timestamp,
                normalizedLandmarks = landmarks,
            )
            // Update the latest detection slot (volatiled) so the GL thread can read it.
            latestFace = face
        }
    }

    /** Latest detected face read by the GL/OpenGL thread. */
    @Volatile var latestFace: FaceLandmarkerFrame? = null

    /** Empty frame used when no detection is available. */
    companion object {
        val EMPTY = FaceLandmarkerFrame(timestamp = 0L, normalizedLandmarks = emptyList())
    }

    private var faceLandmarker: FaceLandmarker? = null

    /** Single frame of landmarks (478 points x 3 coordinates each). */
    data class FaceLandmarkerFrame(
        val timestamp: Long,
        val normalizedLandmarks: List<Float>,
    ) : AutoCloseable {
        /** Flattened list of 478 × 3 = 1434 float values in image-normalized coords. */
        val xCoords: List<Float> get() = normalizedLandmarks.filterIndexed { i, _ -> i % 3 == 0 }
        val yCoords: List<Float> get() = normalizedLandmarks.filterIndexed { i, _ -> i % 3 == 1 }
        val zCoords: List<Float> get() = normalizedLandmarks.filterIndexed { i, _ -> i % 3 == 2 }
    }

    fun detect(frame: FaceLandmarkerFrame): FaceLandmarkerResult? {
        // For LIVE_STREAM we usually pass the raw image buffer; here we simply
        // return the last cached result for the overlay to render immediately.
        // A full integration would re-submit the CameraX NV21 frame as a Tensor.
        // For this MVP we short-cut via the cached latest detection.
        return latestFace?.let { cached ->
            // Dummy conversion: build a minimal result that the GL shader can use.
            // The real task returns a FaceLandmarkerResult with categories, etc.
            // We only need the landmarks for AR mask placement.
            return cached.normalizedLandmarks.let { lm ->
                com.google.mediapipe.tasks.vision.FaceLandmarkerResult(
                    faceLandmarks = lm.map { Float(it) },
                    faceDetectionCategories = emptyList(),
                )
            }
        }
    }

    override fun close() {
        faceLandmarker?.close()
        faceLandmarker = null
        latestFace = null
    }
}
