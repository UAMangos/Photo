package com.uamangos.photo.ui

import androidx.compose.foundation.layout.align
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScopeConstructor
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
fun UiCameraError(
    status: UiCameraStatus,
    onRetry: () -> Unit,
) {
    if (status.error != null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xff202020)),
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .width(280.dp)
                    .padding(16.dp),
                horizontalAlignment = androidx.compose.ui.graphics.HorizontalAlignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Failed,
                    tint = Color.Red,
                    contentDescription = null,
                    modifier = Modifier.size(48.dp),
                )
                Text(
                    text = "Camera error",
                    style = MaterialTypography.h6,
                    color = Color.White,
                    modifier = Modifier.padding(8.dp),
                )
                Text(
                    text = status.error ?: "Unknown error",
                    style = MaterialTypography.body2,
                    color = Color.Gray,
                )
                Button(
                    onClick = onRetry,
                    modifier = Modifier.padding(Top = 8.dp),
                    backgroundColor = Color(0xff0066ff),
                ) {
                    Text("Retry", color = Color.White)
                }
            }
        }
    }
}
