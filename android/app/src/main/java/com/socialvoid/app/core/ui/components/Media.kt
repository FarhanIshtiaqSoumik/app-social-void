package com.socialvoid.app.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Gif
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import com.socialvoid.app.core.network.Media
import com.socialvoid.app.core.ui.theme.Sv

/** Post media layout: 1 full, 2 side-by-side, 3–4+ grid. Tapping opens the viewer. */
@Composable
fun MediaGrid(media: List<Media>, onOpen: (index: Int) -> Unit, modifier: Modifier = Modifier) {
    if (media.isEmpty()) return
    val shape = RoundedCornerShape(14.dp)
    when (media.size) {
        1 -> {
            val m = media.first()
            val ratio = if ((m.width ?: 0) > 0 && (m.height ?: 0) > 0) (m.width!!.toFloat() / m.height!!).coerceIn(0.6f, 1.9f) else 1.4f
            MediaTile(m, modifier.fillMaxWidth().aspectRatio(ratio).clip(shape)) { onOpen(0) }
        }
        2 -> Row(modifier.fillMaxWidth().aspectRatio(1.8f).clip(shape), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            media.forEachIndexed { i, m -> MediaTile(m, Modifier.weight(1f).fillMaxHeight()) { onOpen(i) } }
        }
        else -> Column(modifier.fillMaxWidth().aspectRatio(1.3f).clip(shape), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                media.take(2).forEachIndexed { i, m -> MediaTile(m, Modifier.weight(1f).fillMaxHeight()) { onOpen(i) } }
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                media.drop(2).take(2).forEachIndexed { i, m ->
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        MediaTile(m, Modifier.fillMaxSize()) { onOpen(i + 2) }
                        if (i == 1 && media.size > 4) {
                            Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                                Text("+${media.size - 4}", color = Color.White, style = MaterialTheme.typography.headlineSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MediaTile(media: Media, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.background(Sv.colors.skeleton).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        when (media.kind) {
            "video" -> {
                if (media.thumbnailUrl != null) AsyncImage(media.thumbnailUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else AsyncImage(media.url, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(Modifier.size(48.dp).clip(CircleShape).background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.PlayArrow, "Play video", tint = Color.White)
                }
            }
            "file" -> FileChip(media, Modifier.padding(8.dp))
            else -> {
                SubcomposeAsyncImage(
                    model = media.url, contentDescription = "Image", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                    loading = { SkeletonBlock(Modifier.fillMaxSize()) },
                )
                if (media.kind == "gif") {
                    Icon(Icons.Outlined.Gif, "GIF", tint = Color.White, modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Color(0x99000000)))
                }
            }
        }
    }
}

@Composable
fun FileChip(media: Media, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Row(
        modifier.clip(RoundedCornerShape(12.dp)).background(Color(0x14888888)).let { if (onClick != null) it.clickable(onClick = onClick) else it }.padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Description, null)
        Spacer(Modifier.width(8.dp))
        Column {
            Text(media.filename ?: "File", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            media.sizeBytes?.let { Text(humanSize(it), style = MaterialTheme.typography.labelSmall, color = Sv.colors.secondaryText) }
        }
    }
}

fun humanSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

/** GIF from a trusted provider URL (validated by the backend). */
@Composable
fun GifView(url: String, modifier: Modifier = Modifier) {
    SubcomposeAsyncImage(
        model = url, contentDescription = "GIF", contentScale = ContentScale.Fit, modifier = modifier.clip(RoundedCornerShape(14.dp)),
        loading = { SkeletonBlock(Modifier.fillMaxWidth().height(180.dp)) },
    )
}

@Composable
fun VideoPlayer(url: String, modifier: Modifier = Modifier, autoPlay: Boolean = true) {
    val context = LocalContext.current
    val player = remember(url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            playWhenReady = autoPlay
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(factory = { PlayerView(it).apply { this.player = player } }, modifier = modifier)
}
