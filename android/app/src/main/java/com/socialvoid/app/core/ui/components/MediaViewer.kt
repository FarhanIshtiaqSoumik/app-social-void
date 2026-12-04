package com.socialvoid.app.core.ui.components

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import com.socialvoid.app.core.network.Media

/** Opens the full-screen viewer from anywhere (provided by the app shell). */
class MediaViewerController {
    var open by mutableStateOf<Pair<List<Media>, Int>?>(null)
        private set
    fun show(media: List<Media>, index: Int) { if (media.isNotEmpty()) open = media to index.coerceIn(0, media.lastIndex) }
    fun close() { open = null }
}

val LocalMediaViewer = staticCompositionLocalOf { MediaViewerController() }

/**
 * Full-screen media viewer with paging, pinch-zoom and download. [resolveDownload] returns a
 * short-lived signed download link from the backend (private media is never exposed publicly).
 */
@Composable
fun MediaViewerHost(controller: MediaViewerController, resolveDownload: suspend (Media) -> String?, onError: (String) -> Unit) {
    val state = controller.open ?: return
    val (media, start) = state
    val pager = rememberPagerState(initialPage = start) { media.size }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Dialog(onDismissRequest = controller::close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                val m = media[page]
                when (m.kind) {
                    "video" -> VideoPlayer(m.url, Modifier.fillMaxSize(), autoPlay = page == pager.currentPage)
                    "file" -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { FileChip(m) }
                    else -> ZoomableImage(m.url)
                }
            }
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = controller::close) { Icon(Icons.Outlined.Close, "Close", tint = Color.White) }
                Spacer(Modifier.weight(1f))
                if (media.size > 1) Text("${pager.currentPage + 1} / ${media.size}", color = Color.White)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = {
                    val m = media[pager.currentPage]
                    scope.launchCatching(onError) {
                        val url = resolveDownload(m) ?: m.url
                        enqueueDownload(context, url, m.filename ?: defaultName(m))
                        onError("Downloading…")
                    }
                }) { Icon(Icons.Outlined.Download, "Download", tint = Color.White) }
            }
        }
    }
}

private fun CoroutineScope.launchCatching(onError: (String) -> Unit, block: suspend () -> Unit) {
    launch {
        try { block() } catch (e: CancellationException) { throw e } catch (e: Throwable) { onError("Download failed. Try again.") }
    }
}

private fun defaultName(m: Media): String {
    val ext = when {
        m.mimeType.contains("png") -> "png"
        m.mimeType.contains("gif") -> "gif"
        m.mimeType.contains("webp") -> "webp"
        m.mimeType.startsWith("video") -> "mp4"
        else -> "jpg"
    }
    return "socialvoid_${m.id.take(8)}.$ext"
}

fun enqueueDownload(context: Context, url: String, filename: String) {
    val safe = filename.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(120)
    val request = DownloadManager.Request(Uri.parse(url))
        .setTitle(safe)
        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Social Void/$safe")
    context.getSystemService(DownloadManager::class.java).enqueue(request)
}

@Composable
private fun ZoomableImage(url: String) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    AsyncImage(
        model = url, contentDescription = "Image", contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    if (scale > 1f) { offsetX += pan.x; offsetY += pan.y } else { offsetX = 0f; offsetY = 0f }
                }
            }
            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offsetX, translationY = offsetY),
    )
}
