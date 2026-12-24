package com.uamangos.photo.ui

import androidx.compose.runtime.State

/**
 * Status of the camera pipeline as observed by the Compose UI.
 *
 * - ready: true when the camera is streaming and ready for captures.
 * - error: optional message shown when the pipeline failed.
 * - photoSavedAt: timestamp of the most recent successful capture (for UI feedback).
 */
data class UiCameraStatus(
    val ready: Boolean = false,
    val error: String? = null,
    val photoSavedAt: Long = 0L,
)
