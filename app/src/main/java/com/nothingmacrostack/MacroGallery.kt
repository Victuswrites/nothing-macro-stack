package com.nothingmacrostack

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Job
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class GalleryPhoto(val uri: Uri, val name: String, val date: Long, val project: String)

@Composable
fun MacroGallery(context: Context, mediaAccessGranted: Boolean, onBusy: (Boolean) -> Unit) {
    var photos by remember { mutableStateOf<List<GalleryPhoto>>(emptyList()) }
    var selected by remember { mutableStateOf<GalleryPhoto?>(null) }
    var message by remember { mutableStateOf("Loading photos…") }
    var project by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(0f) }
    var job by remember { mutableStateOf<Job?>(null) }
    val busy = job != null
    val scope = rememberCoroutineScope()
    val groups = remember(photos) { photos.groupBy { it.project } }
    val shown = groups[project].orEmpty()
    val frames = remember(shown) {
        fullBracket(shown.filterNot { it.name.startsWith("NMS_STACKED_") }.sortedBy { it.name })
    }
    androidx.activity.compose.BackHandler(selected != null || busy) {
        if (!busy) selected = null
    }
    LaunchedEffect(mediaAccessGranted) {
        photos = withContext(Dispatchers.IO) { loadMacroPhotos(context) }
        project = photos.firstOrNull { it.project != "Exports" }?.project ?: photos.firstOrNull()?.project
        message = if (!mediaAccessGranted && photos.isEmpty()) "Allow photo access to view earlier captures." else ""
    }
    Column(Modifier.fillMaxSize()) {
        if (selected == null && groups.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((id, group) in groups) {
                    val label = remember(id) { if (id == "Exports") "Stacked" else
                        java.text.SimpleDateFormat("MMM d · HH:mm:ss", java.util.Locale.getDefault())
                            .format(java.util.Date(group.first().date * 1000L)) }
                    FilterChip(selected = project == id, enabled = !busy,
                        onClick = { project = id; message = "" },
                        label = { Text("$label  /  ${group.size}") })
                }
            }
        }
        if (message.isNotEmpty()) Text(message, color = Paper, fontSize = 12.sp,
            modifier = Modifier.padding(vertical = 8.dp))
        if (selected != null) {
            val photo = selected!!
            val bitmap = asyncBitmap(context, photo.uri, 1800)
            bitmap?.let {
                Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(14.dp)), contentScale = ContentScale.Fit)
            } ?: Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("Preview unavailable or loading…", color = Muted)
            }
            Text(photo.name, color = Color.White, fontSize = 10.sp, modifier = Modifier.padding(vertical = 8.dp))
            Button(onClick = { selected = null }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF202329)), modifier = Modifier.fillMaxWidth()) {
                Text("BACK TO GALLERY", color = Color.White)
            }
        } else if (photos.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("NO MACRO PHOTOS YET", color = Color.White, fontFamily = FontFamily.Monospace)
                    Text("Capture a focus sequence to see its frames here.", color = Color(0xFF92969E), fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
                }
            }
        } else {
            LazyVerticalGrid(columns = GridCells.Fixed(2), modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                items(shown, key = { it.uri.toString() }) { photo ->
                    val thumb = asyncBitmap(context, photo.uri, 360)
                    Column(Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xFF15171B)).clickable(enabled = !busy) { selected = photo }.padding(7.dp)) {
                        if (thumb != null) Image(thumb.asImageBitmap(), null, Modifier.fillMaxWidth().aspectRatio(1f), contentScale = ContentScale.Crop)
                        else Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) { Text("IMAGE", color = Color.White) }
                        Text(if (photo.project == "Exports") "Stacked photo" else "Frame " + photo.name.substringAfterLast("_F").substringBefore("."), color = Color.White, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            if (busy) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
                TextButton(onClick = { job?.cancel() }, modifier = Modifier.fillMaxWidth()) { Text("Cancel fusion") }
            } else if (frames.size >= 2) {
                Button(onClick = {
                    val inputs = frames.map { it.uri }
                    progress = 0f
                    onBusy(true)
                    job = scope.launch {
                        try {
                            val result = StackFusion.fuse(context, inputs) { phase, fraction ->
                                message = phase
                                progress = fraction
                            }
                            result.onSuccess { merged ->
                                photos = withContext(Dispatchers.IO) { loadMacroPhotos(context) }
                                project = "Exports"
                                selected = photos.firstOrNull { it.uri == merged.uri }
                                message = "Used ${merged.frameCount} of ${inputs.size} frames · ${merged.width} × ${merged.height}"
                            }.onFailure { message = it.message ?: "Fusion failed. Originals are unchanged." }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            message = "Fusion cancelled. Originals are unchanged."
                            throw e
                        } finally {
                            onBusy(false)
                            job = null
                        }
                    }
                }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    Text("Stack ${frames.size} frames", color = Paper)
                }
            } else if (project != "Exports") {
                Text("At least two frames from one bracket are needed.", color = Muted, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun asyncBitmap(context: Context, uri: Uri, side: Int): Bitmap? =
    androidx.compose.runtime.key(uri, side) {
        produceState<Bitmap?>(null, uri, side) {
            value = withContext(Dispatchers.IO) { loadBitmap(context, uri, side) }
        }.value
    }

private fun loadMacroPhotos(context: Context): List<GalleryPhoto> {
    val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val modern = android.os.Build.VERSION.SDK_INT >= 29
    val projection = mutableListOf("_id", "_display_name", "date_added")
    if (modern) projection.add("relative_path")
    val result = mutableListOf<GalleryPhoto>()
    val filter = if (modern) "relative_path LIKE ?" else "_display_name LIKE ?"
    val args = if (modern) arrayOf("Pictures/NothingMacroStack/%") else arrayOf("NMS_%")
    val cursorResult = try {
        context.contentResolver.query(collection, projection.toTypedArray(), filter, args, "date_added DESC, _id DESC")
    } catch (_: SecurityException) { null }
    cursorResult?.use { cursor ->
        while (cursor.moveToNext()) {
            val name = cursor.getString(1) ?: continue
            if (!name.startsWith("NMS_")) continue
            val project = if (name.startsWith("NMS_STACKED_")) "Exports" else name.substringBeforeLast("_F")
            result += GalleryPhoto(ContentUris.withAppendedId(collection, cursor.getLong(0)), name, cursor.getLong(2), project)
        }
    }
    return result
}

private fun loadBitmap(context: Context, uri: Uri, maxSide: Int): Bitmap? =
    PhotoDecoder.decode(context, uri, maxSide)

internal fun latestMacroThumbnail(context: Context): Bitmap? =
    loadMacroPhotos(context).firstOrNull()?.let { loadBitmap(context, it.uri, 200) }
