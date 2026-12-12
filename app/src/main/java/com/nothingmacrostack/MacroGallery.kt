package com.nothingmacrostack

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
fun MacroGallery(context: Context, mediaAccessGranted: Boolean) {
    var photos by remember { mutableStateOf<List<GalleryPhoto>>(emptyList()) }
    var selected by remember { mutableStateOf<GalleryPhoto?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("YOUR ON-DEVICE MACRO LIBRARY") }
    val scope = rememberCoroutineScope()

    LaunchedEffect(mediaAccessGranted) {
        photos = withContext(Dispatchers.IO) { loadMacroPhotos(context) }
        if (!mediaAccessGranted) message = "ALLOW PHOTO ACCESS TO PREVIEW AND FUSE FRAMES"
        else message = "YOUR ON-DEVICE MACRO LIBRARY"
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (selected == null) "CAPTURED PROJECTS" else "IMAGE PREVIEW", color = Color.White, fontSize = 15.sp, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.weight(1f))
            Text("${photos.size} FILES", color = Color(0xFF92969E), fontSize = 10.sp)
        }
        Text(message, color = Color(0xFF92969E), fontSize = 10.sp, modifier = Modifier.padding(top = 6.dp, bottom = 12.dp))
        if (selected != null) {
            val photo = selected!!
            val bitmap = remember(photo.uri) { loadBitmap(context, photo.uri, 1800) }
            bitmap?.let {
                Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(14.dp)), contentScale = ContentScale.Fit)
            } ?: Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("Could not load this image.", color = Color.White)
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
                items(photos, key = { it.uri.toString() }) { photo ->
                    val thumb = remember(photo.uri) { loadBitmap(context, photo.uri, 360) }
                    Column(Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xFF15171B)).clickable { selected = photo }.padding(7.dp)) {
                        if (thumb != null) Image(thumb.asImageBitmap(), null, Modifier.fillMaxWidth().aspectRatio(1f), contentScale = ContentScale.Crop)
                        else Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) { Text("IMAGE", color = Color.White) }
                        Text(photo.name, color = Color.White, fontSize = 9.sp, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            Button(
                enabled = !busy && photos.size >= 2,
                onClick = {
                    busy = true
                    message = "ANALYSING SHARPNESS · KEEP ORIGINALS SAFE"
                    scope.launch {
                        val project = photos.firstOrNull { it.project != "Exports" }?.project
                        val sourceFrames = photos.filter { it.project == project && !it.name.startsWith("NMS_STACKED_") }.sortedBy { it.name }
                        val result = StackFusion.fuse(context, sourceFrames.take(20).map { it.uri })
                        busy = false
                        result.onSuccess {
                            message = "STACKED ${it.frameCount} FRAMES · ${it.width} × ${it.height}"
                            photos = withContext(Dispatchers.IO) { loadMacroPhotos(context) }
                        }.onFailure { message = it.message ?: "Fusion failed. Originals are unchanged." }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE5222B), disabledContainerColor = Color(0xFF202329)),
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                else Text("FUSE LATEST FRAMES", color = Color.White, fontFamily = FontFamily.Monospace)
            }
            Text("MVP fusion uses a local sharpness map on downscaled frames; keep the phone still for best results.", color = Color(0xFF92969E), fontSize = 9.sp, modifier = Modifier.padding(top = 7.dp))
        }
    }
}

private fun loadMacroPhotos(context: Context): List<GalleryPhoto> {
    val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val projection = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.RELATIVE_PATH)
    val result = mutableListOf<GalleryPhoto>()
    context.contentResolver.query(collection, projection, null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { cursor ->
        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
        val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
        val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
        val pathCol = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
        while (cursor.moveToNext()) {
            val path = if (pathCol >= 0) cursor.getString(pathCol).orEmpty() else ""
            if (path.contains("Pictures/NothingMacroStack", ignoreCase = true)) {
                val project = path.substringAfter("NothingMacroStack/", "").trimEnd('/')
                val id = cursor.getLong(idCol)
                result += GalleryPhoto(ContentUris.withAppendedId(collection, id), cursor.getString(nameCol) ?: "Macro image", cursor.getLong(dateCol), project.ifBlank { "Legacy" })
            }
        }
    }
    return result
}

private fun loadBitmap(context: Context, uri: Uri, maxSide: Int): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
    var sample = 1
    while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > maxSide) sample *= 2
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}.getOrNull()
