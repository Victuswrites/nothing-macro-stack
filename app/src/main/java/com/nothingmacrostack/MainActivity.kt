package com.nothingmacrostack

import android.Manifest
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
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

private val Ink = Color(0xFF0E0E10)
private val Panel = Color(0xFF15171B)
private val PanelRaised = Color(0xFF202329)
private val SignalRed = Color(0xFFF12C23)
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
                            Modifier.fillMaxSize().background(Ink).padding(horizontal = 14.dp)
                        ) {
                            var settings by remember { mutableStateOf(false) }
                            var farMode by remember(rearReport?.id) { mutableStateOf(false) }
                            androidx.activity.compose.BackHandler(selectedTab != 0) { selectedTab = 0 }
                            Row(Modifier.fillMaxWidth().height(62.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (selectedTab == 2) "CAMERA SYSTEM" else "MACRO STACK",
                                    Modifier.weight(1f), color = Paper, fontFamily = DotFont, fontSize = 22.sp, letterSpacing = 1.sp)
                                Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = "Camera settings") {
                                    if (selectedTab == 2) selectedTab = 0 else settings = true
                                }, contentAlignment = Alignment.Center) {
                                    Text(if (selectedTab == 2) "×" else "⚙\uFE0E", color = Paper, fontSize = 26.sp)
                                }
                            }
                            if (settings) androidx.compose.ui.window.Dialog(onDismissRequest = { settings = false }) {
                                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Panel)
                                    .verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    Text("STACK SETTINGS", color = Paper, fontFamily = DotFont, fontSize = 18.sp)
                                    Text("Focus bracket", color = Muted)
                                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        PresetChip("QUICK", "12 FRAMES", frameCount == 12, Modifier.weight(1f)) { frameCount = 12 }
                                        PresetChip("AUTO", "OPTICAL", frameCount == 0, Modifier.weight(1f)) { frameCount = 0 }
                                        PresetChip("DETAIL", "40 FRAMES", frameCount == 40, Modifier.weight(1f)) { frameCount = 40 }
                                    }
                                    if (rearOptions.size > 1) {
                                        Button(onClick = { rearIndex = (rearIndex + 1) % rearOptions.size },
                                            colors = ButtonDefaults.buttonColors(containerColor = PanelRaised),
                                            modifier = Modifier.fillMaxWidth().height(38.dp)) {
                                            Text("SWITCH REAR CAMERA · ID ${rearReport?.id ?: "-"}", color = Paper, fontFamily = DotFont, fontSize = 10.sp)
                                        }
                                    }
                                    Text("Use the focus target to switch between near and far. Pinch the preview to zoom.", color = Muted, fontSize = 13.sp)
                                    Text("Camera diagnostics  →", Modifier.clickable { settings = false; selectedTab = 2 }.padding(vertical = 12.dp), color = Paper)
                                    Button(onClick = { settings = false }, modifier = Modifier.fillMaxWidth(),
                                        colors = ButtonDefaults.buttonColors(containerColor = SignalRed)) { Text("Done") }
                                }
                            }
                            when (selectedTab) {
                                0 -> {
                                    Box(
                                        Modifier.fillMaxWidth().weight(1f).wrapContentSize(Alignment.Center).aspectRatio(1f).clip(RoundedCornerShape(14.dp))
                                            .background(Color(0xFF101216)).border(1.dp, PanelRaised, RoundedCornerShape(14.dp))
                                    ) {
                                        if (rearReport != null) {
                                            key(rearReport.id) {
                                                AndroidView(
                                                    factory = { previewView.also { it.setFocusDistance(focusValue.floatValue) } },
                                                    modifier = Modifier.fillMaxSize(),
                                                    update = { }
                                                )
                                            }
                                            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween) {
                                                LensTag("1:1")
                                                LensTag(previewView.zoomLabel.removePrefix("PINCH  "))
                                            }
                                        } else {
                                            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text("CAMERA UNAVAILABLE", color = Paper, fontFamily = DotFont)
                                                Text("Check camera permission and try again.", color = Muted, fontSize = 12.sp)
                                            }
                                        }
                                    }
                                    val current = if (farMode) farFocus else focusValue.floatValue
                                    FocusScale(farMode, current, maxFocus) { value ->
                                        if (farMode) farFocus = value.coerceAtMost((focusValue.floatValue - .01f).coerceAtLeast(0f))
                                        else focusValue.floatValue = value.coerceAtLeast((farFocus + .01f).coerceAtMost(maxFocus))
                                        previewView.setFocusDistance(if (farMode) farFocus else focusValue.floatValue)
                                    }
                                    val ready = maxFocus > 0f && rearReport != null && focusValue.floatValue > farFocus
                                    val capture: () -> Unit = {
                                        previewView.captureFocusBracket(maxFocus, frameCount, farFocus, focusValue.floatValue) {
                                            msg -> bracketStatus.value = msg.uppercase()
                                        }
                                    }
                                    androidx.compose.runtime.SideEffect { remoteCapture = if (ready && !settings) capture else null }
                                    androidx.compose.runtime.DisposableEffect(Unit) {
                                        onDispose { remoteCapture = null }
                                    }
                                    val status = bracketStatus.value
                                    val thumb by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, mediaAccessGranted, status.startsWith("COMPLETE")) {
                                        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            runCatching { latestMacroThumbnail(this@MainActivity) }.getOrNull()
                                        }
                                    }
                                    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(92.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).background(PanelRaised)
                                            .clickable(onClickLabel = "Open gallery") { selectedTab = 1 }, contentAlignment = Alignment.Center) {
                                            thumb?.let { androidx.compose.foundation.Image(it.asImageBitmap(), "Latest photo",
                                                Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
                                                ?: Text("▧", color = Paper, fontSize = 26.sp)
                                        }
                                        Box(Modifier.size(84.dp).clip(CircleShape).border(2.dp, Paper, CircleShape)
                                            .clickable(enabled = ready, onClickLabel = "Capture focus stack", onClick = capture)
                                            .padding(8.dp).background(if (ready) SignalRed else PanelRaised, CircleShape))
                                        Box(Modifier.size(52.dp).clip(CircleShape).clickable(onClickLabel = "Switch focus endpoint") {
                                            farMode = !farMode
                                            previewView.setFocusDistance(if (farMode) farFocus else focusValue.floatValue)
                                        }, contentAlignment = Alignment.Center) {
                                            FocusTarget(if (farMode) SignalRed else Paper)
                                        }
                                    }
                                    Text(if (!ready) "Manual focus unavailable" else if (status.startsWith("READY"))
                                        (if (frameCount == 0) "AUTO" else "$frameCount FRAMES") + "   ·   CAMERA ${rearReport?.id}"
                                        else status, Modifier.fillMaxWidth().height(36.dp).verticalScroll(rememberScrollState()),
                                        color = Muted, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 14.sp,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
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
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                for ((index, label) in listOf("CAMERA", "GALLERY").withIndex()) {
                                    Text(label, Modifier.clickable { selectedTab = index }.padding(horizontal = 18.dp, vertical = 15.dp),
                                        fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                                        color = if (selectedTab == index) SignalRed else Paper)
                                }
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


@Composable
private fun LensTag(text: String) {
    Text(text, Modifier.clip(CircleShape).background(Color.Black.copy(alpha = .63f))
        .padding(horizontal = 12.dp, vertical = 6.dp), fontFamily = FontFamily.Monospace,
        color = Paper, fontSize = 12.sp)
}

@Composable
private fun FocusScale(far: Boolean, value: Float, limit: Float, change: (Float) -> Unit) {
    val end = limit.coerceAtLeast(.01f)
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 14.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (far) "FAR FOCUS" else "NEAR FOCUS", color = Paper, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
            Text("%.2f D".format(value), color = Paper, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        }
        Box(Modifier.fillMaxWidth().height(52.dp)) {
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
                for (i in 0..40) {
                    val x = size.width * i / 40f
                    val half = if (i % 5 == 0) 14.dp.toPx() else 10.dp.toPx()
                    drawLine(if (i % 5 == 0) Paper else Muted, Offset(x, center.y-half), Offset(x, center.y+half), 1.dp.toPx())
                }
                val x = size.width * (value / end).coerceIn(0f,1f)
                drawLine(SignalRed, Offset(x,center.y-19.dp.toPx()), Offset(x,center.y+19.dp.toPx()), 3.dp.toPx())
            }
            Slider(value = value.coerceIn(0f,end), onValueChange = change, valueRange = 0f..end,
                enabled = limit > 0f, modifier = Modifier.fillMaxSize().alpha(0f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("∞", color = Muted, fontSize = 14.sp)
            Text("NEAR", color = Muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun FocusTarget(tint: Color) {
    androidx.compose.foundation.Canvas(Modifier.size(36.dp)) {
        val stroke = 2.dp.toPx()
        drawCircle(tint, size.width * .24f, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
        for (x in listOf(0f, size.width)) for (y in listOf(0f, size.height)) {
            val p = Offset(x,y)
            drawLine(tint, p, Offset(x + (center.x-x)*.57f,y), stroke)
            drawLine(tint, p, Offset(x,y+(center.y-y)*.57f), stroke)
        }
    }
}
