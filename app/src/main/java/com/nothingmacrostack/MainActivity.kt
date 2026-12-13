package com.nothingmacrostack

import android.Manifest
import android.view.KeyEvent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat

private val Ink = Color(0xFF090A0C)
private val Panel = Color(0xFF15171B)
private val PanelRaised = Color(0xFF202329)
private val SignalRed = Color(0xFFE5222B)
private val Paper = Color(0xFFF4F4F1)
private val Muted = Color(0xFF92969E)
private val DotFont by lazy { FontFamily(Font(com.nothingmacrostack.R.font.dotgothic16)) }

class MainActivity : ComponentActivity() {
    private var remoteCapture: (() -> Unit)? = null
    private val shutter = RemoteShutter()

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val capture = remoteCapture
        val input = event.device
        if (capture == null || input == null || input.isVirtual ||
            Build.VERSION.SDK_INT < 29 || !input.isExternal || !hasWindowFocus() ||
            !shutter.accepts(event.keyCode)) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN &&
            shutter.shouldTrigger(event.repeatCount, event.eventTime)) capture()
        return true
    }

    private var cameraGranted by mutableStateOf(false)
    private var mediaAccessGranted by mutableStateOf(false)
    private val mediaPermissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> mediaAccessGranted = granted }
    private val permissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> cameraGranted = granted }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val mediaPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
            else Manifest.permission.READ_EXTERNAL_STORAGE
        mediaAccessGranted = ContextCompat.checkSelfPermission(this, mediaPermission) ==
            PackageManager.PERMISSION_GRANTED
        if (!mediaAccessGranted) window.decorView.post { mediaPermissionRequest.launch(mediaPermission) }
        window.statusBarColor = android.graphics.Color.rgb(9, 10, 12)
        window.navigationBarColor = android.graphics.Color.rgb(9, 10, 12)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = Ink) {
                    var selectedTab by remember { mutableIntStateOf(0) }
                    if (!cameraGranted) {
                        Column(
                            Modifier.fillMaxSize().background(Ink).padding(26.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.Start
                        ) {
                            BrandHeader()
                            Spacer(Modifier.height(34.dp))
                            Text("CAMERA ACCESS REQUIRED", color = Paper, fontFamily = DotFont, fontSize = 20.sp)
                            Spacer(Modifier.height(10.dp))
                            Text("Nothing Macro Stack needs camera access to show the live view and capture focus frames.", color = Muted)
                            Spacer(Modifier.height(22.dp))
                            Button(
                                onClick = { permissionRequest.launch(Manifest.permission.CAMERA) },
                                colors = ButtonDefaults.buttonColors(containerColor = SignalRed),
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("ENABLE CAMERA", fontFamily = DotFont, color = Paper) }
                        }
                    } else {
                        val reports = remember {
                            runCatching { CameraDiagnostics.inspect(this@MainActivity) }.getOrDefault(emptyList())
                        }
                        val rearOptions = remember(reports) { reports.filter { it.facing == "Back" }
                            .sortedWith(compareByDescending<CameraReport> { (it.minimumFocusDistance ?: 0f) > 0f }
                                .thenByDescending { it.jpegSizes.firstOrNull()?.let { s -> s.width.toLong() * s.height } ?: 0L }) }
                        var rearIndex by remember(rearOptions) { mutableIntStateOf(0) }
                        val rearReport = rearOptions.getOrNull(rearIndex)
                        val maxFocus = rearReport?.minimumFocusDistance ?: 0f
                        val focusValue = remember(maxFocus) { mutableFloatStateOf(maxFocus) }
                        val previewView = remember(rearReport?.id) { FocusCameraView(this@MainActivity, rearReport?.id ?: "") }
                        val bracketStatus = remember(rearReport?.id) { mutableStateOf("READY · BUTTON OR BLUETOOTH SHUTTER") }
                        var frameCount by remember { mutableIntStateOf(0) }
                        var farFocus by remember(maxFocus) { mutableFloatStateOf(0f) }

                        Column(
                            Modifier.fillMaxSize().background(Ink).padding(horizontal = 18.dp)
                        ) {
                            Spacer(Modifier.height(12.dp))
                            BrandHeader()
                            Spacer(Modifier.height(18.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    when (selectedTab) { 1 -> "YOUR CAPTURES"; 2 -> "CAMERA SYSTEM"; else -> "MACRO STUDIO" },
                                    color = Paper, fontFamily = DotFont, fontSize = 21.sp
                                )
                                Spacer(Modifier.weight(1f))
                                Row(
                                    Modifier.clip(CircleShape).background(Panel).padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(Modifier.size(6.dp).clip(CircleShape).background(if (rearReport != null) SignalRed else Muted))
                                    Spacer(Modifier.width(7.dp))
                                    Text(if (rearReport != null) "CAM READY" else "NO CAMERA", color = Muted, fontSize = 10.sp, fontFamily = DotFont)
                                }
                            }
                            Spacer(Modifier.height(14.dp))

                            when (selectedTab) {
                                0 -> {
                                    Box(
                                        Modifier.fillMaxWidth().weight(1f).wrapContentSize(Alignment.Center).aspectRatio(1f).clip(RoundedCornerShape(22.dp))
                                            .background(Color(0xFF101216)).border(1.dp, PanelRaised, RoundedCornerShape(22.dp))
                                    ) {
                                        if (rearReport != null) {
                                            key(rearReport.id) {
                                                AndroidView(
                                                    factory = { previewView.also { it.setFocusDistance(focusValue.floatValue) } },
                                                    modifier = Modifier.fillMaxSize(),
                                                    update = { }
                                                )
                                            }
                                            // Simple framing overlay, intentionally non-interactive.
                                            Box(Modifier.align(Alignment.Center).size(112.dp).border(1.dp, Color.White.copy(alpha = .65f), RoundedCornerShape(4.dp)))
                                            Box(Modifier.align(Alignment.Center).size(5.dp).clip(CircleShape).background(SignalRed))
                                            Row(Modifier.align(Alignment.TopStart).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Text("●", color = SignalRed, fontSize = 10.sp)
                                                Spacer(Modifier.width(6.dp))
                                                Text("1:1  /  ${previewView.zoomLabel}", color = Paper, fontFamily = DotFont, fontSize = 10.sp)
                                            }
                                            Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
                                                Text("REAR CAMERA  /  ID ${rearReport.id}", color = Paper, fontFamily = DotFont, fontSize = 10.sp)
                                                Text(rearReport.jpegSizes.firstOrNull()?.let { "SENSOR: ${it.width} × ${it.height}" } ?: "STILL SIZE UNKNOWN", color = Muted, fontSize = 10.sp)
                                            }
                                        } else {
                                            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text("CAMERA UNAVAILABLE", color = Paper, fontFamily = DotFont)
                                                Text("Check camera permission and try again.", color = Muted, fontSize = 12.sp)
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(13.dp))
                                    if (rearOptions.size > 1) {
                                        Button(onClick = { rearIndex = (rearIndex + 1) % rearOptions.size },
                                            colors = ButtonDefaults.buttonColors(containerColor = PanelRaised),
                                            modifier = Modifier.fillMaxWidth().height(38.dp)) {
                                            Text("SWITCH REAR CAMERA · ID ${rearReport?.id ?: "-"}", color = Paper, fontFamily = DotFont, fontSize = 10.sp)
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("NEAR FOCUS / PREVIEW", color = Muted, fontFamily = DotFont, fontSize = 10.sp)
                                        Spacer(Modifier.weight(1f))
                                        Text("${"%.2f".format(focusValue.floatValue)} D", color = Paper, fontFamily = DotFont, fontSize = 12.sp)
                                    }
                                    Slider(
                                        value = focusValue.floatValue.coerceIn(0f, maxFocus.coerceAtLeast(0.01f)),
                                        onValueChange = { focusValue.floatValue = it; farFocus = farFocus.coerceAtMost(it); previewView.setFocusDistance(it) },
                                        valueRange = 0f..maxFocus.coerceAtLeast(0.01f),
                                        enabled = maxFocus > 0f
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("INFINITY", color = Muted, fontSize = 9.sp, fontFamily = DotFont)
                                        Spacer(Modifier.weight(1f))
                                        Text("CLOSE", color = Muted, fontSize = 9.sp, fontFamily = DotFont)
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Text("FAR FOCUS · ${"%.2f".format(farFocus)} D", color = Muted, fontFamily = DotFont, fontSize = 10.sp)
                                    Slider(value = farFocus.coerceIn(0f, focusValue.floatValue.coerceAtLeast(0.001f)),
                                        onValueChange = { farFocus = it; previewView.setFocusDistance(it) },
                                        valueRange = 0f..focusValue.floatValue.coerceAtLeast(0.001f),
                                        enabled = focusValue.floatValue > 0f)
                                    Text("STACK PRESET", color = Muted, fontFamily = DotFont, fontSize = 10.sp)
                                    Spacer(Modifier.height(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                        PresetChip("QUICK", "12 FRAMES", frameCount == 12, Modifier.weight(1f)) { frameCount = 12 }
                                        PresetChip("AUTO", "OPTICAL", frameCount == 0, Modifier.weight(1f)) { frameCount = 0 }
                                        PresetChip("DETAIL", "40 FRAMES", frameCount == 40, Modifier.weight(1f)) { frameCount = 40 }
                                    }
                                    Spacer(Modifier.height(12.dp))
                                    val ready = maxFocus > 0f && rearReport != null && focusValue.floatValue > farFocus
                                    val capture: () -> Unit = {
                                        previewView.captureFocusBracket(maxFocus, frameCount, farFocus, focusValue.floatValue) {
                                            msg -> bracketStatus.value = msg.uppercase()
                                        }
                                    }
                                    androidx.compose.runtime.SideEffect { remoteCapture = if (ready) capture else null }
                                    androidx.compose.runtime.DisposableEffect(Unit) {
                                        onDispose { remoteCapture = null }
                                    }
                                    Button(
                                        onClick = capture,
                                        enabled = ready,
                                        colors = ButtonDefaults.buttonColors(containerColor = SignalRed, disabledContainerColor = PanelRaised),
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier.fillMaxWidth().height(54.dp)
                                    ) {
                                        Text(if (frameCount == 0) "●   CAPTURE AUTO STACK" else "●   CAPTURE $frameCount FRAMES", color = Paper, fontFamily = DotFont, fontSize = 14.sp)
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Text(bracketStatus.value, color = Muted, fontSize = 10.sp, fontFamily = DotFont)
                                }
                                1 -> {
                                    Box(Modifier.weight(1f).fillMaxWidth()) {
                                        MacroGallery(this@MainActivity, mediaAccessGranted)
                                    }
                                }
                                else -> {
                                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        if (reports.isEmpty()) InfoPanel("NO CAMERA REPORT", "Android did not return camera capability information.")
                                        reports.forEach { report ->
                                            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Panel).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text("CAMERA ${report.id}  /  ${report.facing.uppercase()}", color = Paper, fontFamily = DotFont, fontSize = 13.sp)
                                                DiagnosticLine("Hardware level", report.hardwareLevel)
                                                DiagnosticLine("Sensor pixel array", report.pixelArray)
                                                DiagnosticLine("Sensor physical size", report.physicalSize)
                                                DiagnosticLine("Active sensor area", report.activeArray)
                                                DiagnosticLine("Minimum focus", report.minimumFocusDistance?.let { "$it diopters" } ?: "Not reported")
                                                DiagnosticLine("Focus calibration", report.focusCalibration)
                                                DiagnosticLine("Manual sensor", if (report.manualSensor) "SUPPORTED" else "NOT REPORTED")
                                                DiagnosticLine("AF modes", report.afModes.joinToString())
                                                DiagnosticLine("Exposure time range", report.exposureTimeRange)
                                                DiagnosticLine("ISO range", report.sensitivityRange)
                                                DiagnosticLine("Logical multi-camera", if (report.logicalMultiCamera) "YES" else "NO")
                                                DiagnosticLine("Physical camera IDs", report.physicalCameraIds.joinToString().ifBlank { "Not exposed" })
                                                DiagnosticLine("RAW capture", if (report.rawCapability) "SUPPORTED" else "NOT REPORTED")
                                                DiagnosticLine("Largest JPEG", report.jpegSizes.firstOrNull()?.let { it.width.toString() + " × " + it.height } ?: "Not reported")
                                                DiagnosticLine("High-resolution JPEG modes", report.highResolutionJpegSizes.joinToString { it.width.toString() + "×" + it.height }.ifBlank { "None exposed" })
                                                DiagnosticLine("Largest RAW", report.rawSizes.maxByOrNull { it.width.toLong() * it.height }?.let { "${it.width} × ${it.height}" } ?: "Unavailable")
                                                DiagnosticLine("Max sensor array", report.maximumPixelArray)
                                                DiagnosticLine("Maximum-mode JPEG", report.maximumModeJpeg.joinToString { "${it.width}×${it.height}" }.ifBlank { "Not exposed" })
                                                DiagnosticLine("Maximum-mode RAW", report.maximumModeRaw.joinToString { "${it.width}×${it.height}" }.ifBlank { "Not exposed" })
                                                DiagnosticLine("Maximum-mode YUV", report.maximumModeYuv.joinToString { "${it.width}×${it.height}" }.ifBlank { "Not exposed" })
                                                DiagnosticLine("Standard YUV", report.normalYuv.maxByOrNull { it.width.toLong()*it.height }?.let { "${it.width}×${it.height}" } ?: "Not exposed")
                                                report.physicalModes.forEach { DiagnosticLine("Physical lens", it) }
                                                DiagnosticLine("Focal lengths", report.focalLengths.joinToString())
                                            }
                                        }
                                        InfoPanel("CAPTURE NOTE", "This screen reports Android Camera2 capabilities. A listed sensor pixel array does not guarantee that every resolution is available to third-party apps.")
                                    }
                                }
                            }

                            Spacer(Modifier.height(12.dp))
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Panel).padding(6.dp),
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                NavItem("CAPTURE", selectedTab == 0, Modifier.weight(1f)) { selectedTab = 0 }
                                NavItem("GALLERY", selectedTab == 1, Modifier.weight(1f)) { selectedTab = 1 }
                                NavItem("DIAGNOSTICS", selectedTab == 2, Modifier.weight(1f)) { selectedTab = 2 }
                            }
                            Spacer(Modifier.height(8.dp))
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
        val mediaPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
            else Manifest.permission.READ_EXTERNAL_STORAGE
        mediaAccessGranted = ContextCompat.checkSelfPermission(this, mediaPermission) ==
            PackageManager.PERMISSION_GRANTED
    }
}

@androidx.compose.runtime.Composable
private fun BrandHeader() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(SignalRed), contentAlignment = Alignment.Center) {
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(R.drawable.brand_mark),
                contentDescription = null,
                modifier = Modifier.size(34.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy((-3).dp)) {
            Text("NOTHING", color = Paper, fontFamily = DotFont, fontSize = 14.sp, letterSpacing = 1.2.sp)
            Text("MACRO  /  STACK", color = Muted, fontFamily = DotFont, fontSize = 9.sp, letterSpacing = 1.sp)
        }
        Spacer(Modifier.weight(1f))
        Text("V 0.2", color = SignalRed, fontFamily = DotFont, fontSize = 10.sp)
    }
}

@androidx.compose.runtime.Composable
private fun PresetChip(title: String, sub: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.height(58.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (selected) SignalRed.copy(alpha = .18f) else Panel, contentColor = Paper),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(5.dp)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(title, fontFamily = DotFont, fontSize = 10.sp, color = if (selected) SignalRed else Paper)
            Text(sub, fontSize = 8.sp, color = Muted)
        }
    }
}

@androidx.compose.runtime.Composable
private fun NavItem(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.height(42.dp),
        shape = RoundedCornerShape(11.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (selected) SignalRed else Panel, contentColor = Paper),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 3.dp, vertical = 2.dp)
    ) { Text(label, fontFamily = DotFont, fontSize = 9.sp, color = if (selected) Paper else Muted) }
}

@androidx.compose.runtime.Composable
private fun InfoPanel(title: String, body: String) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Panel).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, color = SignalRed, fontFamily = DotFont, fontSize = 11.sp)
        Text(body, color = Paper, fontSize = 13.sp, lineHeight = 19.sp)
    }
}

@androidx.compose.runtime.Composable
private fun DiagnosticLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
        Text(value, color = Paper, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}
