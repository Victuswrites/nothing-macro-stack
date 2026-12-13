package com.nothingmacrostack

import android.Manifest
import androidx.compose.animation.*
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

internal val Ink = Color(0xFF0E0E10)
internal val Panel = Color(0xFF15171B)
internal val PanelRaised = Color(0xFF202329)
internal val SignalRed = Color(0xFFF12C23)
internal val Paper = Color(0xFFF4F4F1)
internal val Muted = Color(0xFF92969E)
internal val DotFont by lazy { FontFamily(Font(com.nothingmacrostack.R.font.dotgothic16)) }

class MainActivity : ComponentActivity() {
    private var remoteCapture: (() -> Unit)? = null
    private var currentCamera: FocusCameraView? = null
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
            MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(primary = SignalRed, onPrimary = Paper, surface = Ink)) {
                Surface(modifier = Modifier.fillMaxSize().background(Ink).systemBarsPadding(), color = Ink) {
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
                        val prefs = remember { getSharedPreferences("capture", MODE_PRIVATE) }
                        var scan by remember { mutableIntStateOf(0) }
                        val inventory by produceState<List<CameraReport>?>(null, scan) {
                            value = withContext(Dispatchers.IO) {
                                runCatching { CameraDiagnostics.inspect(this@MainActivity) }.getOrDefault(emptyList())
                            }
                        }
                        val reports = inventory.orEmpty()
                        val rearOptions = remember(reports) {
                            reports.filter { it.facing == "Back" && it.jpegSizes.isNotEmpty() }
                                .sortedWith(compareByDescending<CameraReport> { it.canStack }
                                    .thenByDescending { it.parentId == null }.thenByDescending { it.megapixels })
                        }
                        var chosen by remember { mutableStateOf<String?>(null) }
                        var reopen by remember { mutableIntStateOf(0) }
                        val rearReport = rearOptions.firstOrNull { it.id == chosen } ?: rearOptions.firstOrNull()
                        val primary = rearOptions.firstOrNull()
                        var preferredMacro by remember { mutableStateOf(prefs.getString("macro", null)) }
                        val macro = rearOptions.drop(1).firstOrNull { it.id == preferredMacro }
                            ?: rearOptions.filter { it.macroRank(primary) > 0 }
                            .maxByOrNull { it.macroRank(primary) }
                        val maxFocus = if (rearReport?.canStack == true) rearReport.minimumFocusDistance ?: 0f else 0f
                        val focusValue = remember(rearReport?.id) { mutableFloatStateOf(maxFocus) }
                        val previewView = remember(rearReport?.id, reopen, selectedTab) {
                            FocusCameraView(this@MainActivity, rearReport)
                        }
                        androidx.compose.runtime.DisposableEffect(previewView) {
                            currentCamera = previewView
                            onDispose { currentCamera = null }
                        }
                        val bracketStatus = remember(previewView) { mutableStateOf("READY") }
                        var frameCount by remember { mutableIntStateOf(prefs.getInt("frames", 0)) }
                        var settle by remember { mutableIntStateOf(prefs.getInt("settle", 90)) }
                        var grid by remember { mutableStateOf(prefs.getBoolean("grid", false)) }
                        LaunchedEffect(frameCount, settle, grid) {
                            prefs.edit().putInt("frames", frameCount).putInt("settle", settle).putBoolean("grid", grid).apply()
                        }
                        var farFocus by remember(rearReport?.id) { mutableFloatStateOf(0f) }
                        var settings by remember { mutableStateOf(false) }
                        var farMode by remember(rearReport?.id) { mutableStateOf(false) }
                        val progress = previewView.progress
                        var processing by remember { mutableStateOf(false) }
                        val busy = progress != null || processing
                        val available = previewView.connected
                        val ready = available && !busy && rearReport != null && (maxFocus == 0f || focusValue.floatValue > farFocus)
                        val viewFinder = selectedTab == 0
                        androidx.activity.compose.BackHandler(!viewFinder || busy) { if (!busy) selectedTab = 0 }
                        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
                            Row(Modifier.fillMaxWidth().height(58.dp), verticalAlignment = Alignment.CenterVertically) {
                                BrandIcon()
                                Spacer(Modifier.width(10.dp))
                                Text(if (viewFinder) "MACRO STACK" else "GALLERY", Modifier.weight(1f),
                                    color = Paper, fontFamily = DotFont, fontSize = 18.sp, letterSpacing = .5.sp, maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                if (viewFinder) {
                                    if (progress != null) {
                                        androidx.compose.material3.TextButton(enabled = !previewView.stopping, onClick = previewView::stopBracket) {
                                            Text(if (previewView.stopping) "Saving…" else "Stop")
                                        }
                                    } else if (macro != null && primary != null) {
                                        val using = rearReport?.id == macro.id
                                        androidx.compose.material3.TextButton(onClick = { chosen = if (using) primary.id else macro.id }) {
                                            Text(if (using) "Main" else "Macro", color = if (using) SignalRed else Paper)
                                        }
                                    }
                                    TorchButton(previewView, available && !busy && rearReport?.flash == true)
                                    if (!busy) IconButton(onClick = { settings = true }) {
                                        Icon(Icons.Outlined.Settings, "Camera settings", tint = Paper)
                                    }
                                } else IconButton(enabled = !busy, onClick = { selectedTab = 0 }) {
                                    Icon(Icons.Outlined.Close, "Close gallery", tint = Paper)
                                }
                            }
                            when (selectedTab) {
                                0 -> {
                                    Box(
                                        Modifier.fillMaxWidth().weight(1f).wrapContentSize(Alignment.Center).aspectRatio(1f).clip(RoundedCornerShape(14.dp))
                                            .background(Color(0xFF101216)).border(1.dp, PanelRaised, RoundedCornerShape(14.dp))
                                    ) {
                                        if (rearReport != null) {
                                            key(previewView) {
                                                AndroidView(
                                                    factory = { previewView.also { it.setFocusDistance(if (farMode) farFocus else focusValue.floatValue) } },
                                                    modifier = Modifier.fillMaxSize(),
                                                    update = { }
                                                )
                                            }
                                            if (grid) FrameGrid()
                                            Row(Modifier.align(Alignment.TopStart).padding(12.dp),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                LensTag(if (busy) "${progress?.first} / ${progress?.second}"
                                                    else if (rearReport.id == macro?.id) "MACRO · ${rearReport.id}"
                                                    else if (maxFocus == 0f) "SINGLE" else if (frameCount == 0) "AUTO" else "$frameCount FRAMES")
                                                if (previewView.torchOn) LensTag("TORCH")
                                            }
                                            if (!available) Column(Modifier.align(Alignment.Center).padding(20.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text(previewView.cameraStatus, color = Paper, textAlign = TextAlign.Center)
                                                androidx.compose.material3.TextButton(onClick = { reopen++ }) { Text("Retry") }
                                            }
                                            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween) {
                                                LensTag("1:1")
                                                LensTag(previewView.zoomLabel.removePrefix("PINCH  "))
                                            }
                                        } else {
                                            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text(if (inventory == null) "CHECKING CAMERAS" else "CAMERA UNAVAILABLE", color = Paper, fontFamily = DotFont)
                                                if (inventory != null) Text("Check camera permission and try again.", color = Muted, fontSize = 12.sp)
                                            }
                                        }
                                    }
                                    if (maxFocus > 0f) {
                                    val current = if (farMode) farFocus else focusValue.floatValue
                                    FocusScale(farMode, current, maxFocus, !busy && available) { value ->
                                        if (farMode) farFocus = value.coerceAtMost((focusValue.floatValue - .01f).coerceAtLeast(0f))
                                        else focusValue.floatValue = value.coerceAtLeast((farFocus + .01f).coerceAtMost(maxFocus))
                                        previewView.setFocusDistance(if (farMode) farFocus else focusValue.floatValue)
                                    }
                                    } else if (rearReport != null) {
                                        Text("Single photo · Manual focus unavailable on this lens",
                                            color = Muted, modifier = Modifier.padding(vertical = 18.dp), fontSize = 13.sp)
                                    }
                                    val capture: () -> Unit = {
                                        previewView.captureFocusBracket(maxFocus, frameCount, farFocus, focusValue.floatValue, settle.toLong()) {
                                            msg -> bracketStatus.value = msg.uppercase()
                                        }
                                    }
                                    androidx.compose.runtime.SideEffect { remoteCapture = if (ready && !settings) capture else null }
                                    androidx.compose.runtime.DisposableEffect(Unit) {
                                        onDispose { remoteCapture = null }
                                    }
                                    val status = bracketStatus.value
                                    val thumb by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, mediaAccessGranted, status.startsWith("COMPLETE") || status.startsWith("STOPPED")) {
                                        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            runCatching { latestMacroThumbnail(this@MainActivity) }.getOrNull()
                                        }
                                    }
                                    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(92.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).background(PanelRaised)
                                            .clickable(enabled = !busy, onClickLabel = "Open gallery") { selectedTab = 1 }, contentAlignment = Alignment.Center) {
                                            thumb?.let { androidx.compose.foundation.Image(it.asImageBitmap(), "Latest photo",
                                                Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
                                                ?: Text("▧", color = Paper, fontSize = 26.sp)
                                        }
                                        StackShutter(progress, ready, maxFocus > 0f, capture)
                                        Box(Modifier.size(52.dp).clip(CircleShape).clickable(enabled = !busy && maxFocus > 0f, onClickLabel = "Switch focus endpoint") {
                                            farMode = !farMode
                                            previewView.setFocusDistance(if (farMode) farFocus else focusValue.floatValue)
                                        }, contentAlignment = Alignment.Center) {
                                            FocusTarget(if (maxFocus <= 0f) Muted else if (farMode) SignalRed else Paper)
                                        }
                                    }
                                    Text(if (!available || previewView.cameraStatus == "Torch rejected") previewView.cameraStatus else if (status == "READY")
                                        (if (maxFocus > 0f) "%.2f – %.2f D".format(farFocus, focusValue.floatValue) else "SINGLE") +
                                            "   ·   " + previewView.configuredResolution
                                        else status, Modifier.fillMaxWidth().height(36.dp).verticalScroll(rememberScrollState()),
                                        color = Muted, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 14.sp,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                }
                                1 -> {
                                    Box(Modifier.weight(1f).fillMaxWidth()) {
                                        MacroGallery(this@MainActivity, mediaAccessGranted) { processing = it }
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                for ((index, label) in listOf("CAMERA", "GALLERY").withIndex()) {
                                    val tint by animateColorAsState(if (selectedTab == index) SignalRed else Muted, label = "Navigation")
                                    Text(label, Modifier.clickable(enabled = !busy) { selectedTab = index }.padding(horizontal = 22.dp, vertical = 15.dp),
                                        fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = tint)
                                }
                            }
                        }
                        if (settings) androidx.compose.ui.window.Dialog(onDismissRequest = { settings = false },
                            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
                            CameraSettings(previewView, reports, rearOptions, rearReport, macro,
                                frameCount, { frameCount = it }, settle, { settle = it }, grid, { grid = it },
                                farFocus, focusValue.floatValue,
                                onRange = { far, near ->
                                    farMode = false
                                    farFocus = far
                                    focusValue.floatValue = near
                                    previewView.setFocusDistance(near)
                                },
                                onLens = { chosen = it.id; reopen++ },
                                pinnedMacro = preferredMacro,
                                setMacro = { preferredMacro = it; prefs.edit().putString("macro", it).apply() },
                                onRetry = { scan++; reopen++ },
                                close = { settings = false })
                        }
                    }
                }
            }
        }
    }

    override fun onPause() {
        currentCamera?.lightsOut()
        super.onPause()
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
        BrandIcon()
        Spacer(Modifier.width(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy((-3).dp)) {
            Text("NOTHING", color = Paper, fontFamily = DotFont, fontSize = 14.sp, letterSpacing = 1.2.sp)
            Text("MACRO  /  STACK", color = Muted, fontFamily = DotFont, fontSize = 9.sp, letterSpacing = 1.sp)
        }
        Spacer(Modifier.weight(1f))
        Text("V 0.3", color = SignalRed, fontFamily = DotFont, fontSize = 10.sp)
    }
}

@androidx.compose.runtime.Composable
internal fun PresetChip(title: String, sub: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.height(58.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (selected) SignalRed.copy(alpha = .18f) else PanelRaised, contentColor = Paper),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(5.dp)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(title, fontFamily = DotFont, fontSize = 10.sp, color = if (selected) SignalRed else Paper)
            Text(sub, fontSize = 10.sp, color = Muted)
        }
    }
}

@androidx.compose.runtime.Composable
internal fun DiagnosticLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
        Text(value, color = Paper, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1.3f), textAlign = TextAlign.End)
    }
}


@Composable
private fun LensTag(text: String) {
    Text(text, Modifier.clip(CircleShape).background(Color.Black.copy(alpha = .63f))
        .padding(horizontal = 12.dp, vertical = 6.dp), fontFamily = FontFamily.Monospace,
        color = Paper, fontSize = 12.sp)
}

@Composable
private fun FocusScale(far: Boolean, value: Float, limit: Float, enabled: Boolean, change: (Float) -> Unit) {
    val end = limit.coerceAtLeast(.01f)
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 9.dp)) {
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
                enabled = enabled && limit > 0f, modifier = Modifier.fillMaxSize().semantics { contentDescription = if (far) "Far focus" else "Near focus" }.alpha(0f))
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
