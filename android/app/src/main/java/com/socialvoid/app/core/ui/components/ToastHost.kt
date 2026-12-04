package com.socialvoid.app.core.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.socialvoid.app.core.ui.Toast
import com.socialvoid.app.core.ui.ToastKind
import com.socialvoid.app.core.ui.ToastManager
import com.socialvoid.app.core.ui.theme.SvColors
import kotlinx.coroutines.delay

/** Global toast host (PRD §15.4): one toast at a time, deduplicated, auto-dismissed. */
@Composable
fun ToastHost(manager: ToastManager, modifier: Modifier = Modifier) {
    var current by remember { mutableStateOf<Toast?>(null) }
    var visible by remember { mutableStateOf(false) }
    val queue = remember { ArrayDeque<Toast>() }
    LaunchedEffect(manager) {
        manager.toasts.collect { t ->
            if (t.dedupeKey != null && (current?.dedupeKey == t.dedupeKey || queue.any { it.dedupeKey == t.dedupeKey })) return@collect
            queue.addLast(t)
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            val next = queue.removeFirstOrNull()
            if (next == null) { delay(150); continue }
            current = next
            visible = true
            delay(if (next.actionLabel != null) 5_000 else 3_000)
            visible = false
            delay(250)
            current = null
        }
    }
    Box(modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(visible && current != null, enter = slideInVertically { -it } + fadeIn(), exit = slideOutVertically { -it } + fadeOut()) {
            val t = current ?: return@AnimatedVisibility
            val (icon, tint) = when (t.kind) {
                ToastKind.SUCCESS -> Icons.Outlined.CheckCircle to SvColors.Success
                ToastKind.ERROR -> Icons.Outlined.ErrorOutline to SvColors.Red
                ToastKind.WARNING -> Icons.Outlined.WarningAmber to SvColors.Warning
                ToastKind.INFO -> Icons.Outlined.Info to Color.White
            }
            Row(
                Modifier.widthIn(max = 520.dp).shadow(12.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp))
                    .background(Color(0xF01C1C1E)).padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(t.message, color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false))
                if (t.actionLabel != null && t.onAction != null) {
                    TextButton(onClick = { t.onAction.invoke(); visible = false }) { Text(t.actionLabel, color = SvColors.Red) }
                } else {
                    Spacer(Modifier.width(8.dp))
                }
            }
        }
    }
}
