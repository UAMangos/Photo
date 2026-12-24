package com.uamangos.photo

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.uamangos.photo.camera.CameraController
import com.uamangos.photo.ui.PhotoScreen

class MainActivity : ComponentActivity() {

    private lateinit var controller: CameraController

    private val permissionLauncher: ActivityResultLauncher<Array<String>> =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (hasRequiredPermissions()) {
                controller.bindCamera(this)
            } else {
                val deniedCamera = result[Manifest.permission.CAMERA] == false
                controller.setError(
                    if (deniedCamera || result.isEmpty()) {
                        "Нет разрешения на использование камеры"
                    } else {
                        "Нет разрешения на сохранение фото"
                    },
                )
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = CameraController(applicationContext)
        setContent {
            PhotoScreen(
                controller = controller,
                onRequestPermissions = ::requestPermissions,
            )
        }
        requestPermissions()
    }

    override fun onDestroy() {
        super.onDestroy()
        controller.close()
    }

    private fun requiredPermissions(): Array<String> {
        val permissions = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            permissions += Manifest.permission.WRITE_EXTERNAL_STORAGE
        }
        return permissions.toTypedArray()
    }

    private fun hasRequiredPermissions(): Boolean = requiredPermissions().all { permission ->
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermissions() {
        if (hasRequiredPermissions()) {
            controller.bindCamera(this)
        } else {
            permissionLauncher.launch(requiredPermissions())
        }
    }
}
