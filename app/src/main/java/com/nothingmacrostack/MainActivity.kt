package com.nothingmacrostack

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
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
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("NOTHING MACRO STACK", style = MaterialTheme.typography.headlineSmall)
                        Text("Manual focus prototype", style = MaterialTheme.typography.titleMedium)
                        Text("Test the rear camera preview and manual lens control. Focus stacking comes next.")

                        if (!cameraGranted) {
                            Button(onClick = { permissionRequest.launch(Manifest.permission.CAMERA) }) {
                                Text("Grant camera permission")
                            }
                        } else {
                            val reports = remember {
                                runCatching { CameraDiagnostics.inspect(this@MainActivity) }
                                    .getOrDefault(emptyList())
                            }
                            val rearReport = reports.firstOrNull { it.facing == "Back" }
                            val maxFocus = rearReport?.minimumFocusDistance ?: 0f
                            val focusValue = remember { mutableFloatStateOf(maxFocus) }
                            val previewView = remember { FocusCameraView(this@MainActivity) }\n                            val bracketStatus = remember { mutableStateOf("No focus bracket captured yet.") }

                            if (rearReport == null) {
                                Text("No rear camera was reported by Android.")
                            } else {
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text("Rear camera live preview", style = MaterialTheme.typography.titleMedium)
                                        AndroidView(
                                            factory = { previewView },
                                            modifier = Modifier.fillMaxWidth().height(360.dp),
                                            update = { it.setFocusDistance(focusValue.floatValue) }
                                        )
                                        Text(
                                            if (maxFocus > 0f) "Manual focus: ${"%.2f".format(focusValue.floatValue)} diopters"
                                            else "Manual focus distance is not available"
                                        )
                                        Slider(
                                            value = focusValue.floatValue.coerceIn(0f, maxFocus.coerceAtLeast(0.01f)),
                                            onValueChange = {
                                                focusValue.floatValue = it
                                                previewView.setFocusDistance(it)
                                            },
                                            valueRange = 0f..maxFocus.coerceAtLeast(0.01f),
                                            enabled = maxFocus > 0f
                                        )
                                        Text("0 = far focus • ${"%.1f".format(maxFocus)} = closest reported focus")\n                                        Button(\n                                            onClick = { previewView.captureFocusBracket(maxFocus, 5) { message -> bracketStatus.value = message } },\n                                            enabled = maxFocus > 0f,\n                                            modifier = Modifier.fillMaxWidth()\n                                        ) { Text("Capture 5 focus frames") }\n                                        Text(bracketStatus.value, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }

                            Text("Camera capability report", style = MaterialTheme.typography.titleMedium)
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(reports) { report ->
                                    Card(modifier = Modifier.fillMaxWidth()) {
                                        Column(
                                            modifier = Modifier.padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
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

    override fun onResume() {
        super.onResume()
        cameraGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }
}
