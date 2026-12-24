package com.uamangos.photo.ui

import android.content.Context
import android.content.pm.PackageManager
import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.slider
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.takeFileResult
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.uamangos.photo.camera.CameraController
import com.uamangos.photo.ui.ScreenEffects
import com.uamangos.photo.ui.UiCameraStatus
import com.uamangos.photo.ui.UiCameraError
import kotlin.math.floor

@Composable
fun PhotoScreen(
    cameraController: CameraController,
    onRetry: () -> Unit,
    onEffectsChanged: (smoothing: Float, maskOn: Boolean, flashTriggered: Long) -> Unit,
    onTakePhoto: () -> Unit,
) {
    var smoothing by remember { mutableStateOf(cameraController.screenEffects.smoothing) }
    var maskOn by remember { mutableStateOf(cameraController.screenEffects.maskOn) }

    val context = LocalContext.current
    val cameraStatus = cameraController.uiState

    // Permission launcher
    var cameraPermission by remember { mutableStateOf(false) }
    val cameraPermissionLauncher: ActivityResultLauncher<String> = remember {
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            cameraPermission = granted
            if (granted) {
                // Bind camera after permission is granted
                cameraController.attach(context, /* camera */ null, /* torch */ null)
            }
        }
    }

    // Attach camera when UI becomes ready
    Effect(keys = listOf(cameraStatus)) {
        if (cameraStatus.ready && !cameraPermission) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(color = androidx.compose.ui.graphics.Color.Black),
    ) {
        // Camera preview area using PreviewView
        Box(
            modifier = Modifier
                .fillMaxSize()
                .weight(1f)
                .background(Color.Black),
        ) {
            val previewView = PreviewView(context).apply {
                setPreferredModel(PreviewView.PreferredModel.LEGACY)
                // Set camera resolution
                val preview = Preview.Builder()
                    .setTargetResolution(640, 480)
                    .build()
                setPreview(preview)

                val selector = CameraSelector.Builder()
                    .requireLensFacing(CameraSelector.LENS_FACING_FRONT)
                    .build()

                ProcessCameraProvider.getInstance(context)
                    .addListener({
                        val provider = it.get()
                        provider.unbindAll()
                        provider.bindToLifecycle(
                            this,
                            selector,
                            preview,
                            ImageAnalysis.Builder()
                                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                        )
                    }, ContextCompat.getMainExecutor(context))
            }

            // Pass the previewView to the camera controller so it can bind
            // and forward frames. We do this via a side-effect.
            var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
            previewViewRef = previewView

            // Re-attach when view changes
            cameraController.attach(context, null, null)

            // The camera controller will bind on its own via onStart/onResume
        }

        // Bottom effects panel
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(80.dp)
                .background(
                    androidx.compose.ui.graphics.Color(0xff1e1e1e.copyAlpha(0.9)),
                ),
        ) {
            // AR Mask toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
            ) {
                Text(
                    text = "AR Mask",
                    style = MaterialTypography.h6,
                    color = androidx.compose.ui.graphics.Color.White,
                )
                Spacer(Modifier.width(8.dp))
                Slider(
                    value = if (maskOn) 1f else 0f,
                    onValueChange = { maskOn = it },
                    enabled = cameraStatus.ready,
                    modifier = Modifier.width(100.dp),
                )
                Chip(
                    selected = maskOn,
                    onSelected = { maskOn = !maskOn },
                    label = { Text("On") },
                )
            }

            // Skin smoothing slider
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp)
                    .align(Alignment.End.Center),
            ) {
                Text(
                    text = "Smoothness",
                    style = MaterialTypography.h6,
                    color = androidx.compose.ui.graphics.Color.White,
                )
                Spacer(Modifier.width(8.dp))
                Slider(
                    value = smoothing,
                    onValueChange = { smoothing = it },
                    enabled = cameraStatus.ready,
                    modifier = Modifier.width(150.dp),
                )
                Text(
                    text = "${smoothing.toInt()}",
                    style = MaterialTypography.h6,
                    color = androidx.compose.ui.graphics.Color.White,
                    modifier = Modifier.width(30.dp),
                )
            }

            // Capture button
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(24.dp),
            ) {
                FloatingActionButton(
                    onClick = {
                        onTakePhoto()
                    },
                    modifier = Modifier.size(64.dp),
                    backgroundColor = androidx.compose.ui.graphics.Color(0xff0066ff),
                ) {
                    Icon(
                        imageVector = Icons.Filled.CloudDownload,
                        contentDescription = null,
                        tint = androidx.compose.ui.graphics.Color.White,
                    )
                }
            }
        }
    }
}
