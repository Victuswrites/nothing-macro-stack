package com.nothingmacrostack

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private var cameraGranted by mutableStateOf(false)
    private val permissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> cameraGranted = granted }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("NOTHING MACRO STACK", style = MaterialTheme.typography.headlineSmall)
                        Text("Camera capability check", style = MaterialTheme.typography.titleMedium)
                        Text("Before focus stacking, let's find out what each camera exposes to Android apps.")
                        if (!cameraGranted) {
                            Button(onClick = { permissionRequest.launch(Manifest.permission.CAMERA) }) {
                                Text("Grant camera permission")
                            }
                        } else {
                            val reports = remember { runCatching { CameraDiagnostics.inspect(this@MainActivity) }.getOrDefault(emptyList()) }
                            if (reports.isEmpty()) {
                                Text("No camera characteristics could be read on this device.")
                            } else {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    items(reports) { report ->
                                        Card(modifier = Modifier.fillMaxWidth()) {
                                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                                Text("Camera ${report.id} • ${report.facing}", style = MaterialTheme.typography.titleMedium)
                                                Text("Hardware level: ${report.hardwareLevel}")
                                                Text("Sensor pixels: ${report.pixelArray}")
                                                Text("Minimum focus distance: ${report.minimumFocusDistance?.let { "$it diopters" } ?: "Not reported"}")
                                                Text("Manual sensor: ${if (report.manualSensor) "Supported" else "Not reported"}")
                                                Text("RAW capture: ${if (report.rawCapability) "Supported" else "Not reported"}")
                                                Text("Largest JPEG: ${report.jpegSizes.firstOrNull()?.let { "${it.width} × ${it.height}" } ?: "Not reported"}")
                                                Text("Largest RAW: ${report.rawSizes.firstOrNull()?.let { "${it.width} × ${it.height}" } ?: "Unavailable"}")
                                                Text("Focal lengths: ${report.focalLengths.joinToString()}")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        cameraGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }
}
