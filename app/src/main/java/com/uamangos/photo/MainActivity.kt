package com.uamangos.photo

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.rememberCompositionContext
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import com.uamangos.photo.camera.CameraController
import com.uamangos.photo.ui.ScreenEffects
import com.uamangos.photo.ui.UiCameraStatus
import com.uamangos.photo.ui.UiCameraError
import kotlin.run.catcher

/**
 * Main activity: sets up CameraX via PreviewView, then embeds a Compose
 * UI on top for the effects panel and capture button.
 *
 * The camera preview is shown behind the Compose overlay using an
 * AndroidView holding a PreviewView. Compose controls the effects
 * and capture logic via the CameraController.
 */
class MainActivity : AppCompatActivity() {

    private val cameraController = CameraController()

    private var previewView: PreviewView? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private val cameraPermissionLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                bindCamera()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PhotoComposeScreen(
                cameraController = cameraController,
                onRetry = ::requestCameraPermission,
                onEffectsChanged = cameraController::onEffectsChanged,
                onTakePhoto = cameraController::onTakePhoto,
            )
        }

        // Request camera permission immediately on startup
        requestCameraPermission()
    }

    override fun onStart() {
        super.onStart()
        // Re-bind camera when returning from background
        bindCameraIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        requestCameraPermission()
    }

    private fun requestCameraPermission() {
        when {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA,
            ) == PackageManager.PERMISSION_GRANTED -> bindCamera()
            shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) -> Unit
            else -> cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun bindCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            cameraProvider = provider

            previewView?.let { pv ->
                val preview = Preview.Builder()
                    .setTargetResolution(640, 480)
                    .build()
                pv.setPreview(preview)

                val selector = CameraSelector.Builder()
                    .requireLensFacing(CameraSelector.LENS_FACING_FRONT)
                    .build()

                try {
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
                    cameraController.onCameraActive()
                } catch (e: Exception) {
                    cameraController.onError(e)
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraIfNeeded() {
        previewView?.let { it.requestFocus() }
        bindCamera()
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraProvider?.unbindAll()
        cameraController.close()
    }
}

/**
 * Compose UI placed on top of the camera preview.
 * Uses AndroidView to host the PreviewView behind the Compose layer.
 */
@Composable
fun PhotoComposeScreen(
    cameraController: CameraController,
    onRetry: () -> Unit,
    onEffectsChanged: (smoothing: Float, maskOn: Boolean, flashTriggered: Long) -> Unit,
    onTakePhoto: () -> Unit,
) {
    val compositionContext = rememberCompositionContext
    val context = LocalContext.current

    // State from camera controller
    var smoothing by remember { mutableStateOf(cameraController.screenEffects.smoothing) }
    var maskOn by remember { mutableStateOf(cameraController.screenEffects.maskOn) }
    val cameraStatus = cameraController.uiState

    // PreviewView hosted via AndroidView
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    AndroidView(
        modifier = Modifier
            .fillMaxSize()
            .background(AndroidViewPreviewBackground),
        factory = { cont ->
            val pv = PreviewView(cont)
            previewViewRef = pv
            pv
        },
    ) { ctx ->
        // No-op callback for surface changes
    }

    // Immediately attach camera after preview view is ready
    var attached by remember { mutableStateOf(false) }
    Laffect(Unit) {
        if (!attached && previewViewRef != null) {
            cameraController.attach(context, null, null)
            attached = true
        }
    }

    // Whenever camera status changes, re-bind if ready
    Effect(keys = listOf(cameraStatus)) {
        if (cameraStatus.ready && attached) {
            // Camera already bound in bindCamera() via the lifecycle;
            // just ensure focus.
            previewViewRef?.requestFocus()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Bottom,
        horizontalAlignment = Alignment.Start,
    ) {
        // No explicit preview rendering here - AndroidView handles it full-screen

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

/** Minor helper to expose the AndroidView background trick. */
object AndroidViewPreviewBackground {
    val color = androidx.compose.ui.graphics.Color.Black
}
