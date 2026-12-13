package com.nothingmacrostack

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun BrandIcon() {
    Image(painterResource(R.drawable.brand_mark), null,
        Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF0C0D0F)))
}

@Composable
internal fun TorchButton(camera: FocusCameraView, enabled: Boolean) {
    val on = camera.torchOn
    val color by animateColorAsState(if (on) Paper else Color.Transparent, label = "Torch light")
    IconButton(enabled = enabled, onClick = camera::toggleTorch,
        modifier = Modifier.background(color, CircleShape)) {
        Icon(if (on) Icons.Outlined.FlashlightOn else Icons.Outlined.FlashlightOff,
            if (on) "Turn torch off" else "Turn torch on",
            tint = if (on) Ink else if (enabled) Paper else Muted.copy(alpha = .45f))
    }
}

@Composable
internal fun FrameGrid() {
    Canvas(Modifier.fillMaxSize()) {
        for (n in 1..2) {
            val x = size.width * n / 3f
            val y = size.height * n / 3f
            drawLine(Color.White.copy(.45f), Offset(x,0f), Offset(x,size.height), 1.dp.toPx())
            drawLine(Color.White.copy(.45f), Offset(0f,y), Offset(size.width,y), 1.dp.toPx())
        }
    }
}

@Composable
internal fun StackShutter(progress: Pair<Int, Int>?, ready: Boolean, manual: Boolean, capture: () -> Unit) {
    val fraction by animateFloatAsState(progress?.let { it.first.toFloat() / it.second } ?: 0f, label = "Stack progress")
    val radius by animateFloatAsState(if (progress == null) 33f else 19f, label = "Shutter")
    val color by animateColorAsState(if (ready || progress != null) SignalRed else PanelRaised, label = "Availability")
    Box(Modifier.size(82.dp).clip(CircleShape).clickable(enabled = ready,
        onClickLabel = if (manual) "Capture focus stack" else "Take single photo", onClick = capture),
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(2.dp)) {
            drawCircle(if (progress == null) Paper else PanelRaised, style = Stroke(2.dp.toPx()))
            if (progress != null) drawArc(SignalRed, -90f, 360f * fraction, false, style = Stroke(3.dp.toPx()))
            drawCircle(color, radius.dp.toPx())
        }
        progress?.let { Text("${it.first}", fontFamily = FontFamily.Monospace, color = Paper) }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Panel).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, fontFamily = DotFont, fontSize = 15.sp, color = Paper, letterSpacing = .8.sp)
        content()
    }
}

@Composable
private fun Note(text: String) {
    Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = Color(0xFFAFB2B9))
}

@Composable
private fun LiveReadings(camera: FocusCameraView) {
    val v = camera.sensor
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (camera.connected) Color(0xFF8DE4BE) else SignalRed))
        Text(camera.cameraStatus, Modifier.padding(start = 8.dp).weight(1f), color = Paper, fontSize = 14.sp)
        Text("ID ${v.id}", color = Muted, fontFamily = FontFamily.Monospace)
    }
    DiagnosticLine("JPEG stream", camera.configuredResolution)
    if (camera.actualResolution.isNotBlank()) DiagnosticLine("Last capture", camera.actualResolution)
    if (camera.connected) {
        DiagnosticLine("Sensitivity", v.iso?.let { "ISO $it" } ?: "—")
        DiagnosticLine("Exposure", v.exposureNs?.let { "%.2f ms".format(it / 1e6) } ?: "—")
        DiagnosticLine("Focal length", v.focal?.let { "%.2f mm".format(it) } ?: "—")
        DiagnosticLine("Aperture", v.aperture?.let { "ƒ/%.2f".format(it) } ?: "—")
        DiagnosticLine("Lens position", v.focus?.let { "%.2f D".format(it) + if (v.moving) " · moving" else "" } ?: "—")
        DiagnosticLine("Flash state", v.lamp)
    }
}

@Composable
private fun SensorDetails(report: CameraReport, isCurrent: Boolean) {
    var expanded by remember(report.route, isCurrent) { mutableStateOf(isCurrent) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Panel)) {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("${report.facing}  /  ${report.route}", Modifier.weight(1f),
                color = if (isCurrent) SignalRed else Paper, fontFamily = DotFont, fontSize = 14.sp)
            Text(if (expanded) "−" else "+", color = Paper, fontSize = 22.sp)
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DiagnosticLine("Color filter", report.colorFilter)
            DiagnosticLine("Sensor rotation", report.orientation?.let { "$it°" } ?: "—")
            DiagnosticLine("Flash unit", if (report.flash) "Available" else "Not exposed")
            DiagnosticLine("Optical stabilization", if (report.stabilization) "Available" else "Not exposed")
            DiagnosticLine("Exposure locks", report.locks)
            DiagnosticLine("Apertures", report.apertures.joinToString { "ƒ/$it" }.ifBlank { "—" })
            DiagnosticLine("Digital zoom limit", report.maxZoom?.let { "$it×" } ?: "—")
            DiagnosticLine("Macro autofocus", if (report.macroAf) "Advertised" else "Not reported")
            DiagnosticLine("Manual bracket", if (report.canStack) "Supported" else "Unavailable")
            DiagnosticLine("Hardware level", report.hardwareLevel)
            DiagnosticLine("Sensor pixel array", report.pixelArray)
            DiagnosticLine("Sensor physical size", report.physicalSize)
            DiagnosticLine("Active sensor area", report.activeArray)
            DiagnosticLine("Minimum focus", report.minimumFocusDistance?.let { "$it diopters" } ?: "Not reported")
            DiagnosticLine("Focus calibration", report.focusCalibration)
            DiagnosticLine("Manual sensor", if (report.manualSensor) "SUPPORTED" else "NOT REPORTED")
            DiagnosticLine("Autofocus modes", report.afModes.joinToString {
                when (it) {
                    0 -> "Off"
                    1 -> "Auto"
                    2 -> "Macro"
                    3 -> "Video"
                    4 -> "Continuous"
                    5 -> "Extended depth"
                    else -> it.toString()
                }
            }.ifEmpty { "Not reported" })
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
            DiagnosticLine("Focal lengths", report.focalLengths.joinToString { "$it mm" })
            }
        }
    }
}

@Composable
internal fun CameraSettings(camera: FocusCameraView, reports: List<CameraReport>, options: List<CameraReport>,
    lens: CameraReport?, macro: CameraReport?, frames: Int, setFrames: (Int) -> Unit,
    settle: Int, setSettle: (Int) -> Unit, grid: Boolean, setGrid: (Boolean) -> Unit,
    far: Float, near: Float, onRange: (Float, Float) -> Unit, onLens: (CameraReport) -> Unit,
    pinnedMacro: String?, setMacro: (String?) -> Unit,
    onRetry: () -> Unit, close: () -> Unit) {
    val max = lens?.minimumFocusDistance ?: 0f
    Column(Modifier.fillMaxSize().background(Ink).systemBarsPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().height(62.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = close) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back to camera", tint = Paper) }
            Text("SETTINGS", Modifier.weight(1f), color = Paper, fontFamily = DotFont, fontSize = 21.sp)
            IconButton(onClick = onRetry) { Icon(Icons.Outlined.Refresh, "Rescan and reconnect camera", tint = Paper) }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Section("CAMERA STATUS") {
                LiveReadings(camera)
                HorizontalDivider(color = PanelRaised)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (lens?.flash == true) "Continuous torch" else "Torch unavailable", Modifier.weight(1f), color = Paper)
                    TorchButton(camera, lens?.flash == true && camera.connected)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Framing grid", Modifier.weight(1f), color = Paper)
                    Switch(checked = grid, onCheckedChange = setGrid)
                }
            }
            Section("REAR LENSES") {
                if (macro != null) {
                    val using = lens?.id == macro.id
                    Button(onClick = { onLens(if (using) options.first() else macro) }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (using) "Return to main camera" else "Try macro · Camera ${macro.id}")
                    }
                    Note(when {
                        macro.id == pinnedMacro -> if (macro.canStack) "Your macro shortcut. Manual bracketing is available."
                            else "Your macro shortcut. This lens is limited to single photos."
                        !macro.canStack -> "Macro AF is reported. This lens is limited to single photos."
                        macro.macroRank(options.first()) >= 3 -> "This camera reports closer focus than the main lens. Compare a test shot before stacking."
                        else -> "Android reports macro autofocus and manual focus. This may be a shared physical lens."
                    })
                } else Note("No separate close-focus lens identified. You can test any rear camera below.")
                for (option in options) {
                    val selected = option.id == lens?.id
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
                        .background(if (selected) PanelRaised else Color.Transparent)
                        .clickable { if (!selected) onLens(option) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Camera ${option.route}   ·   %.1f MP".format(option.megapixels), color = Paper, fontSize = 14.sp)
                            Note(if (option.canStack) "Manual stack · %.2f D".format(option.minimumFocusDistance)
                                else "Single photo only")
                        }
                        if (selected) Icon(Icons.Outlined.Check, "Selected", tint = SignalRed)
                    }
                }
                if (lens != null && lens.id != options.firstOrNull()?.id) {
                    val pinned = lens.id == pinnedMacro
                    TextButton(enabled = pinned || camera.connected, onClick = { setMacro(if (pinned) null else lens.id) }) {
                        Text(if (pinned) "Reset macro shortcut" else "Use camera ${lens.id} for Macro")
                    }
                }
                if (options.any { it.parentId != null }) Note("An arrow indicates a physical stream. Android may reject some stream combinations.")
            }
            if (lens?.canStack == true) Section("FOCUS BRACKETING") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PresetChip("QUICK", "12 frames", frames == 12, Modifier.weight(1f)) { setFrames(12) }
                    PresetChip("AUTO", "Optical", frames == 0, Modifier.weight(1f)) { setFrames(0) }
                    PresetChip("DETAIL", "40 frames", frames == 40, Modifier.weight(1f)) { setFrames(40) }
                }
                DiagnosticLine("Far → near", "%.2f → %.2f D".format(far,near))
                Row {
                    TextButton(onClick = { onRange(0f, max) }) { Text("Full range") }
                    TextButton(onClick = { onRange(max * .75f, max) }) { Text("Closest 25%") }
                }
                Note("For a small subject, use the closest quarter or set both endpoints with the focus target. A narrow range puts more frames on nearby details.")
                Text("Lens settling", color = Paper, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((title, ms) in listOf("FAST" to 35, "NORMAL" to 90, "STEADY" to 180)) {
                        PresetChip(title, "$ms ms", settle == ms, Modifier.weight(1f)) { setSettle(ms) }
                    }
                }
                Note("Steady waits longer after the lens stops moving. Use a stand to limit motion between frames.")
            }
            Text("SENSOR DIAGNOSTICS", fontFamily = DotFont, color = Paper, fontSize = 17.sp,
                modifier = Modifier.padding(top = 12.dp))
            Note("Capabilities reported by Android. Actual output depends on the camera session. Tap a sensor to expand.")
            reports.sortedByDescending { it.id == lens?.id }.forEach { SensorDetails(it, it.id == lens?.id) }
            Spacer(Modifier.height(20.dp))
        }
    }
}
