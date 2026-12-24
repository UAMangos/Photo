package com.uamangos.photo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

@Composable
fun MainPreview(
    cameraStatus: androidx.compose.runtime.State<UiCameraStatus> = remember { UiCameraStatus(ready = true) },
    effects: CameraController.ScreenEffects = remember { ScreenEffects() },
    onRetry: () -> Unit = {},
    onEffectsChanged: (smoothing: Float, maskOn: Boolean, flashTriggered: Long) -> Unit = {},
    onTakePhoto: () -> Unit = {},
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        PhotoScreen(
            effects = effects,
            cameraStatus = cameraStatus,
            onRetry = onRetry,
            onEffectsChanged = onEffectsChanged,
            onTakePhoto = onTakePhoto,
        )
        UiCameraError(
            status = cameraStatus,
            onRetry = onRetry,
        )
    }
}
