package com.socialvoid.app.feature.post

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors

val VISIBILITY_OPTIONS = listOf(
    Triple("public", "Public", Icons.Outlined.Public),
    Triple("followers", "Followers", Icons.Outlined.People),
    Triple("private", "Only me", Icons.Outlined.Lock),
)

/** Wraps the selection in Markdown markers (or inserts them at the cursor). */
fun TextFieldValue.wrapSelection(prefix: String, suffix: String = prefix): TextFieldValue {
    val start = selection.min
    val end = selection.max
    val selected = text.substring(start, end)
    val newText = text.substring(0, start) + prefix + selected + suffix + text.substring(end)
    val cursor = if (selected.isEmpty()) start + prefix.length else start + prefix.length + selected.length + suffix.length
    return copy(text = newText, selection = TextRange(cursor))
}

fun TextFieldValue.prefixLine(prefix: String): TextFieldValue {
    val lineStart = text.lastIndexOf('\n', (selection.min - 1).coerceAtLeast(0)).let { if (it < 0 || selection.min == 0) 0 else it + 1 }
    val newText = text.substring(0, lineStart) + prefix + text.substring(lineStart)
    return copy(text = newText, selection = TextRange(selection.min + prefix.length))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComposerScreen(onClose: () -> Unit, vm: ComposerViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var field by remember { mutableStateOf(TextFieldValue("")) }
    var synced by remember { mutableStateOf(false) }
    var gifDialog by remember { mutableStateOf(false) }
    var linkDialog by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var visibilityMenu by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    // Seed the text field once the draft / post has loaded.
    LaunchedEffect(state.loading, state.content) {
        if (!synced && !state.loading && (state.content.isNotEmpty() || !state.isEdit)) {
            field = TextFieldValue(state.content, TextRange(state.content.length))
            synced = true
            runCatching { focus.requestFocus() }
        }
    }
    LaunchedEffect(state.done) { if (state.done) onClose() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_ATTACHMENTS)) { uris ->
        if (uris.isNotEmpty()) vm.addAttachments(uris)
    }
    val update: (TextFieldValue) -> Unit = { v -> field = v; vm.setContent(v.text) }
    val hasContent = state.content.isNotBlank() || state.attachments.isNotEmpty() || state.gifUrl != null
    val leave = { if (hasContent && !state.isEdit) confirmLeave = true else onClose() }
    BackHandler(enabled = !state.publishing) { leave() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (state.isEdit) "Edit post" else "New post") },
                navigationIcon = { IconButton(onClick = leave, enabled = !state.publishing) { Icon(Icons.Outlined.Close, "Close") } },
                actions = {
                    Button(
                        onClick = vm::publish, enabled = state.canPublish, modifier = Modifier.padding(end = 8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SvColors.Red, contentColor = Color.White),
                    ) {
                        if (state.publishing) CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                        else Text(if (state.isEdit) "Save" else "Post", fontWeight = FontWeight.SemiBold)
                    }
                },
            )
        },
    ) { padding ->
        if (state.loading) { CenteredLoading(Modifier.padding(padding)); return@Scaffold }
        Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                if (state.error != null) {
                    StaleBanner(state.error!! + " Your draft is safe — tap Post to retry.", Modifier.padding(vertical = 4.dp))
                }
                // Visibility selector
                Box {
                    val current = VISIBILITY_OPTIONS.first { it.first == state.visibility }
                    AssistChip(
                        onClick = { visibilityMenu = true }, label = { Text(current.second) },
                        leadingIcon = { Icon(current.third, null, Modifier.size(18.dp)) },
                        trailingIcon = { Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp)) },
                        enabled = !state.publishing,
                    )
                    DropdownMenu(visibilityMenu, { visibilityMenu = false }) {
                        VISIBILITY_OPTIONS.forEach { (key, label, icon) ->
                            DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(icon, null) }, onClick = { visibilityMenu = false; vm.setVisibility(key) })
                        }
                    }
                }
                OutlinedTextField(
                    value = field, onValueChange = update, enabled = !state.publishing,
                    placeholder = { Text("What's on your mind?") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp).focusRequester(focus),
                    textStyle = MaterialTheme.typography.bodyLarge,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent, disabledBorderColor = Color.Transparent, cursorColor = SvColors.Red,
                    ),
                )
                if (state.attachments.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                        items(state.attachments, key = { it.toString() }) { uri ->
                            val index = state.attachments.indexOf(uri)
                            AttachmentThumb(uri, state.progress[index], enabled = !state.publishing) { vm.removeAttachment(uri) }
                        }
                    }
                }
                state.gifUrl?.let { gif ->
                    Box(Modifier.padding(vertical = 8.dp)) {
                        GifView(gif, Modifier.fillMaxWidth().heightIn(max = 260.dp))
                        if (!state.publishing && !state.isEdit) RemoveBadge(Modifier.align(Alignment.TopEnd)) { vm.removeGif() }
                    }
                }
                if (state.content.isNotBlank()) {
                    Text("Preview", style = MaterialTheme.typography.labelMedium, color = Sv.colors.secondaryText, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                    MarkdownText(state.content, Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp))
                }
                Spacer(Modifier.height(16.dp))
            }
            HorizontalDivider(color = Sv.colors.separator)
            // Toolbar
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!state.isEdit) {
                    IconButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }, enabled = !state.publishing && state.gifUrl == null) {
                        Icon(Icons.Outlined.Image, "Add photos or videos")
                    }
                    IconButton(onClick = { gifDialog = true }, enabled = !state.publishing && state.attachments.isEmpty()) { Icon(Icons.Outlined.Gif, "Add GIF") }
                }
                IconButton(onClick = { update(field.wrapSelection("**")) }) { Icon(Icons.Outlined.FormatBold, "Bold") }
                IconButton(onClick = { update(field.wrapSelection("*")) }) { Icon(Icons.Outlined.FormatItalic, "Italic") }
                IconButton(onClick = { update(field.wrapSelection("`")) }) { Icon(Icons.Outlined.Code, "Code") }
                IconButton(onClick = { update(field.prefixLine("> ")) }) { Icon(Icons.Outlined.FormatQuote, "Quote") }
                IconButton(onClick = { linkDialog = true }) { Icon(Icons.Outlined.Link, "Link") }
                Spacer(Modifier.weight(1f))
                val remaining = MAX_POST - state.content.length
                Text(
                    if (remaining < 500) remaining.toString() else "", style = MaterialTheme.typography.labelMedium,
                    color = if (remaining < 0) SvColors.Red else Sv.colors.secondaryText, modifier = Modifier.padding(end = 12.dp),
                )
            }
        }
    }

    if (gifDialog) UrlDialog(
        title = "Add a GIF", label = "GIF link (Giphy, Tenor or a direct .gif URL)", busy = state.resolvingGif,
        onSubmit = { vm.attachGif(it); gifDialog = false }, onDismiss = { gifDialog = false },
    )
    if (linkDialog) UrlDialog(
        title = "Add a link", label = "https://…", busy = false,
        onSubmit = { url ->
            linkDialog = false
            val safe = url.trim().let { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }
            val sel = field.text.substring(field.selection.min, field.selection.max).ifBlank { "link" }
            val text = field.text.substring(0, field.selection.min) + "[$sel]($safe)" + field.text.substring(field.selection.max)
            update(TextFieldValue(text, TextRange(field.selection.min + sel.length + safe.length + 4)))
        },
        onDismiss = { linkDialog = false },
    )
    if (confirmLeave) AlertDialog(
        onDismissRequest = { confirmLeave = false },
        title = { Text("Keep your draft?") },
        text = { Text("You can come back and finish this post later.") },
        confirmButton = { TextButton(onClick = { confirmLeave = false; onClose() }) { Text("Keep draft", color = SvColors.Red) } },
        dismissButton = { TextButton(onClick = { confirmLeave = false; vm.discard() }) { Text("Discard") } },
    )
}

@Composable
private fun AttachmentThumb(uri: Uri, progress: Float?, enabled: Boolean, onRemove: () -> Unit) {
    Box(Modifier.size(110.dp).clip(RoundedCornerShape(12.dp)).background(Sv.colors.skeleton)) {
        AsyncImage(uri, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        if (progress != null && progress < 1f) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000)), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { progress }, color = Color.White, trackColor = Color(0x33FFFFFF))
            }
        }
        if (enabled) RemoveBadge(Modifier.align(Alignment.TopEnd), onRemove)
    }
}

@Composable
fun RemoveBadge(modifier: Modifier, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = modifier.padding(4.dp).size(28.dp).clip(CircleShape).background(Color(0x99000000))) {
        Icon(Icons.Outlined.Close, "Remove", tint = Color.White, modifier = Modifier.size(16.dp))
    }
}

@Composable
fun UrlDialog(title: String, label: String, busy: Boolean, onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var value by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { SvTextField(value, { value = it.take(2000) }, label) },
        confirmButton = {
            TextButton(onClick = { onSubmit(value) }, enabled = value.isNotBlank() && !busy) {
                if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Add", color = SvColors.Red)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
