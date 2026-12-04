package com.socialvoid.app.feature.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.socialvoid.app.core.common.TimeFormat
import com.socialvoid.app.core.data.ChatMessage
import com.socialvoid.app.core.data.LocalState
import com.socialvoid.app.core.network.Conversation
import com.socialvoid.app.core.realtime.ConnectionState
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors
import com.socialvoid.app.feature.post.RemoveBadge
import com.socialvoid.app.feature.post.UrlDialog
import com.socialvoid.app.navigation.AppNavigator
import com.socialvoid.app.navigation.Route

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationScreen(nav: AppNavigator, vm: ConversationViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val messages by vm.messages.collectAsStateWithLifecycle()
    val draft by vm.draft.collectAsStateWithLifecycle()
    val online by vm.network.online.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val viewer = LocalMediaViewer.current
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    var gifDialog by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed = true; vm.onVisible(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { resumed = false; vm.onVisible(false) }

    // Mark read when the newest message is visible and the app is in the foreground.
    val atBottom by remember { derivedStateOf { listState.firstVisibleItemIndex <= 1 } }
    LaunchedEffect(messages.firstOrNull()?.sequence, atBottom, resumed) {
        if (!resumed || !atBottom) return@LaunchedEffect
        val newestFromPeer = messages.firstOrNull { it.senderId != vm.myUserId && it.sequence != null }?.sequence
        val newest = messages.firstOrNull { it.sequence != null }?.sequence
        if (newestFromPeer != null && newest != null) vm.markReadUpTo(newest)
    }
    // Keep the newest message in view when I send or when already at the bottom.
    LaunchedEffect(messages.firstOrNull()?.clientMessageId) {
        val first = messages.firstOrNull() ?: return@LaunchedEffect
        if (first.senderId == vm.myUserId || listState.firstVisibleItemIndex <= 2) listState.animateScrollToItem(0)
    }
    // Load older messages when scrolled to the top.
    val nearTop by remember { derivedStateOf { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= listState.layoutInfo.totalItemsCount - 5 } }
    LaunchedEffect(nearTop, messages.size) { if (nearTop && messages.size >= 30) vm.loadOlder() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { if (it.isNotEmpty()) vm.addAttachments(it) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { runCatching { context.contentResolver.takePersistableUriPermission(it, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        if (uris.isNotEmpty()) vm.addAttachments(uris)
    }
    val c = state.conversation

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (c != null) Row(
                        Modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled = !c.peer.isDeleted) { nav.go(Route.Profile(c.peer.username)) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        UserAvatar(c.peer, 38.dp, online = state.presence?.state == "online")
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(if (c.peer.isDeleted) "Deleted user" else c.peer.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val sub = when {
                                !online -> "Waiting for network…"
                                connection == ConnectionState.CONNECTING || connection == ConnectionState.RECONNECTING -> "Connecting…"
                                state.peerTyping -> "typing…"
                                state.presence?.state == "online" -> "Online"
                                state.presence?.lastSeenAt != null && state.presence?.state != "hidden" -> TimeFormat.lastSeen(state.presence?.lastSeenAt)
                                else -> "@${c.peer.username}"
                            }
                            Text(sub, style = MaterialTheme.typography.labelSmall, color = if (state.peerTyping) SvColors.Red else Sv.colors.secondaryText)
                        }
                    }
                },
                navigationIcon = { IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (c != null) Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                        DropdownMenu(menu, { menu = false }) {
                            if (!c.peer.isDeleted) DropdownMenuItem(text = { Text("View profile") }, leadingIcon = { Icon(Icons.Outlined.Person, null) }, onClick = { menu = false; nav.go(Route.Profile(c.peer.username)) })
                            DropdownMenuItem(text = { Text(if (c.muted) "Unmute" else "Mute") }, leadingIcon = { Icon(Icons.Outlined.NotificationsOff, null) }, onClick = { menu = false; vm.toggleMute() })
                            DropdownMenuItem(text = { Text(if (c.archived) "Unarchive" else "Archive") }, leadingIcon = { Icon(Icons.Outlined.Archive, null) }, onClick = { menu = false; vm.toggleArchive { nav.back() } })
                            DropdownMenuItem(text = { Text("Clear chat") }, leadingIcon = { Icon(Icons.Outlined.DeleteSweep, null) }, onClick = { menu = false; confirmClear = true })
                            if (!c.peer.isDeleted) {
                                if (c.blockedByMe) DropdownMenuItem(text = { Text("Unblock") }, leadingIcon = { Icon(Icons.Outlined.Block, null) }, onClick = { menu = false; vm.unblock() })
                                else DropdownMenuItem(text = { Text("Block", color = SvColors.Red) }, leadingIcon = { Icon(Icons.Outlined.Block, null, tint = SvColors.Red) }, onClick = { menu = false; confirmBlock = true })
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (c != null) {
                if (!c.canSend) {
                    Surface(shadowElevation = 4.dp) {
                        Text(
                            when {
                                c.blockedByMe -> "You blocked this user. Unblock them to send messages."
                                c.blocksMe || c.peer.isDeleted -> "You can't reply to this conversation."
                                else -> "This person only accepts messages from certain people."
                            },
                            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(20.dp), color = Sv.colors.secondaryText,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                } else {
                    MessageComposer(
                        draft, vm::setDraft, { vm.send() }, state,
                        onPickMedia = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                        onPickFile = { filePicker.launch(arrayOf("*/*")) },
                        onGif = { gifDialog = true },
                        onRemoveAttachment = vm::removeAttachment,
                        onCancelReply = { vm.replyTo(null) }, onCancelEdit = vm::cancelEdit,
                    )
                }
            }
        },
    ) { padding ->
        when {
            state.loading && messages.isEmpty() -> CenteredLoading(Modifier.padding(padding))
            c == null && messages.isEmpty() -> Box(Modifier.padding(padding)) { state.error?.let { ErrorState(it, vm::load) } }
            else -> Column(Modifier.padding(padding).fillMaxSize()) {
                if (state.stale) StaleBanner("Offline — new messages will sync when you reconnect.")
                LazyColumn(
                    state = listState, reverseLayout = true, modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    itemsIndexed(messages, key = { _, m -> m.clientMessageId }) { index, m ->
                        val older = messages.getOrNull(index + 1)
                        val newer = messages.getOrNull(index - 1)
                        val groupedWithNewer = newer != null && newer.senderId == m.senderId && sameDay(newer, m)
                        Column {
                        if (older == null || !sameDay(older, m)) DayHeader(m.createdAt)
                        MessageBubble(
                            m, mine = m.senderId == vm.myUserId, conversation = c, tail = !groupedWithNewer,
                            onReply = { vm.replyTo(m) }, onEdit = { vm.startEdit(m) }, onDelete = { vm.delete(m) },
                            onRetry = { vm.retry(m) }, onDiscard = { vm.discard(m) },
                            onReport = { r, d -> vm.report(m, r, d) },
                            onCopy = { copyText(context, m.content) },
                            onOpenMedia = { i -> viewer.show(m.attachments, i) },
                            onDownload = { mediaId -> vm.download(mediaId) { url, name -> enqueueDownload(context, url, name ?: "socialvoid_file") } },
                            onMention = { nav.go(Route.Profile(it)) },
                        )
                        }
                    }
                    if (state.loadingOlder) item { Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = SvColors.Red) } }
                    if (messages.isEmpty() && !state.loading && c != null) item {
                        EmptyState(Icons.Outlined.WavingHand, "Say hello to ${c.peer.displayName}", "Messages are private between you two.")
                    }
                }
                if (state.peerTyping) {
                    Text("${c?.peer?.displayName ?: "They"} is typing…", style = MaterialTheme.typography.labelMedium, color = Sv.colors.secondaryText, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
                }
            }
        }
    }

    if (gifDialog) UrlDialog("Send a GIF", "GIF link (Giphy, Tenor or a direct .gif URL)", false, { vm.sendGif(it); gifDialog = false }, { gifDialog = false })
    if (confirmClear) ConfirmDialog("Clear this chat?", "Messages will be removed for you only. The other person keeps their copy.", "Clear", { vm.clearHistory() }, { confirmClear = false })
    if (confirmBlock && c != null) ConfirmDialog("Block @${c.peer.username}?", "They won't be able to message you or see your profile.", "Block", { vm.block() }, { confirmBlock = false })
}

private fun sameDay(a: ChatMessage, b: ChatMessage) = TimeFormat.dayHeader(a.createdAt) == TimeFormat.dayHeader(b.createdAt)

private fun copyText(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("message", text))
}

@Composable
private fun DayHeader(iso: String?) {
    Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
        Text(
            TimeFormat.dayHeader(iso), style = MaterialTheme.typography.labelSmall, color = Sv.colors.secondaryText,
            modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    m: ChatMessage, mine: Boolean, conversation: Conversation?, tail: Boolean,
    onReply: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit, onRetry: () -> Unit, onDiscard: () -> Unit,
    onReport: (String, String) -> Unit, onCopy: () -> Unit, onOpenMedia: (Int) -> Unit, onDownload: (String) -> Unit, onMention: (String) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val bg = if (mine) Sv.colors.bubbleOutgoing else Sv.colors.bubbleIncoming
    val fg = if (mine) Sv.colors.onBubbleOutgoing else Sv.colors.onBubbleIncoming
    val shape = RoundedCornerShape(
        topStart = 20.dp, topEnd = 20.dp,
        bottomStart = if (!mine && tail) 6.dp else 20.dp, bottomEnd = if (mine && tail) 6.dp else 20.dp,
    )
    Column(Modifier.fillMaxWidth().padding(top = if (tail) 6.dp else 2.dp), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        Box {
            Column(
                Modifier.widthIn(max = 300.dp).clip(shape).background(if (m.isDeleted) Color.Transparent else bg)
                    .combinedClickable(onClick = { if (m.localState == LocalState.FAILED) menu = true }, onLongClick = { if (!m.isDeleted) menu = true })
                    .padding(if (m.attachments.isNotEmpty() || m.gifUrl != null) 4.dp else 0.dp),
            ) {
                if (m.isDeleted) {
                    Text(
                        "Message deleted", style = MaterialTheme.typography.bodyMedium, color = Sv.colors.secondaryText,
                        modifier = Modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 14.dp, vertical = 9.dp),
                    )
                    return@Column
                }
                m.replyTo?.let { r ->
                    Column(
                        Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp).clip(RoundedCornerShape(10.dp)).background(fg.copy(alpha = 0.12f)).padding(8.dp),
                    ) {
                        Text(if (r.senderId == conversation?.peer?.id) (conversation?.peer?.displayName ?: "Them") else "You", style = MaterialTheme.typography.labelMedium, color = fg)
                        Text(if (r.status != "active") "Message deleted" else messagePreview(r.messageType, r.content), style = MaterialTheme.typography.bodySmall, color = fg.copy(alpha = 0.8f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (m.pendingAttachments.isNotEmpty() && m.attachments.isEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        m.pendingAttachments.take(3).forEach { uri ->
                            Box(Modifier.size(96.dp).clip(RoundedCornerShape(14.dp))) {
                                AsyncImage(Uri.parse(uri), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                if (m.localState == LocalState.UPLOADING || m.localState == LocalState.SENDING) {
                                    Box(Modifier.fillMaxSize().background(Color(0x66000000)), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), color = Color.White, strokeWidth = 2.dp) }
                                }
                            }
                        }
                    }
                }
                val visual = m.attachments.filter { it.kind != "file" }
                val files = m.attachments.filter { it.kind == "file" }
                if (visual.isNotEmpty()) MediaGrid(visual, { i -> onOpenMedia(m.attachments.indexOf(visual[i])) }, Modifier.width(280.dp))
                files.forEach { f -> FileChip(f, Modifier.padding(4.dp).widthIn(min = 200.dp)) { onDownload(f.id) } }
                m.gifUrl?.let { GifView(it, Modifier.width(240.dp)) }
                if (m.content.isNotBlank()) {
                    MarkdownText(
                        m.content, Modifier.padding(horizontal = 14.dp, vertical = 9.dp), style = MaterialTheme.typography.bodyLarge,
                        color = fg, linkColor = if (mine) Color.White else SvColors.Red, onMention = onMention,
                    )
                }
            }
            DropdownMenu(menu, { menu = false }) {
                if (m.localState == LocalState.FAILED) {
                    DropdownMenuItem(text = { Text("Try again") }, leadingIcon = { Icon(Icons.Outlined.Refresh, null) }, onClick = { menu = false; onRetry() })
                    DropdownMenuItem(text = { Text("Delete", color = SvColors.Red) }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = SvColors.Red) }, onClick = { menu = false; onDiscard() })
                } else {
                    if (m.serverId != null) DropdownMenuItem(text = { Text("Reply") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Reply, null) }, onClick = { menu = false; onReply() })
                    if (m.content.isNotBlank()) DropdownMenuItem(text = { Text("Copy") }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) }, onClick = { menu = false; onCopy() })
                    if (mine && m.serverId != null && m.type != "gif" && m.content.isNotBlank()) DropdownMenuItem(text = { Text("Edit") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) }, onClick = { menu = false; onEdit() })
                    if (mine) DropdownMenuItem(text = { Text("Delete", color = SvColors.Red) }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = SvColors.Red) }, onClick = { menu = false; confirmDelete = true })
                    if (!mine && m.serverId != null) DropdownMenuItem(text = { Text("Report") }, leadingIcon = { Icon(Icons.Outlined.Flag, null) }, onClick = { menu = false; reporting = true })
                }
            }
        }
        if (tail || m.localState != LocalState.SENT) {
            Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (m.editedAt != null && !m.isDeleted) Text("edited · ", style = MaterialTheme.typography.labelSmall, color = Sv.colors.secondaryText)
                Text(TimeFormat.clock(m.createdAt), style = MaterialTheme.typography.labelSmall, color = Sv.colors.secondaryText)
                if (mine && !m.isDeleted) {
                    Spacer(Modifier.width(4.dp))
                    DeliveryStatus(m, conversation)
                }
            }
        }
    }
    if (reporting) ReportDialog("Report message", onReport, { reporting = false })
    if (confirmDelete) ConfirmDialog("Delete message?", "It will be deleted for everyone in this chat.", "Delete", onDelete, { confirmDelete = false })
}

/** PRD §8.4 states: pending → sent → delivered → read, plus failed with retry. */
@Composable
private fun DeliveryStatus(m: ChatMessage, c: Conversation?) {
    val seq = m.sequence
    when (m.localState) {
        LocalState.PENDING, LocalState.SENDING -> Icon(Icons.Outlined.Schedule, "Sending", Modifier.size(13.dp), tint = Sv.colors.secondaryText)
        LocalState.UPLOADING -> Text("Uploading…", style = MaterialTheme.typography.labelSmall, color = Sv.colors.secondaryText)
        LocalState.FAILED -> Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.ErrorOutline, "Failed", Modifier.size(14.dp), tint = SvColors.Red)
            Text(" Not sent · tap to retry", style = MaterialTheme.typography.labelSmall, color = SvColors.Red)
        }
        LocalState.SENT -> {
            val read = seq != null && (c?.peerReadSequence ?: 0L) >= seq
            val delivered = seq != null && (c?.peerDeliveredSequence ?: 0L) >= seq
            when {
                read -> Text("Read", style = MaterialTheme.typography.labelSmall, color = SvColors.Red)
                delivered -> Icon(Icons.Outlined.DoneAll, "Delivered", Modifier.size(14.dp), tint = Sv.colors.secondaryText)
                else -> Icon(Icons.Outlined.Done, "Sent", Modifier.size(14.dp), tint = Sv.colors.secondaryText)
            }
        }
    }
}

@Composable
private fun MessageComposer(
    draft: String, onChange: (String) -> Unit, onSend: () -> Unit, state: ConversationState,
    onPickMedia: () -> Unit, onPickFile: () -> Unit, onGif: () -> Unit, onRemoveAttachment: (Uri) -> Unit,
    onCancelReply: () -> Unit, onCancelEdit: () -> Unit,
) {
    var attachMenu by remember { mutableStateOf(false) }
    Surface(shadowElevation = 6.dp, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.navigationBarsPadding().imePadding()) {
            val reply = state.replyTo
            if (reply != null || state.editing != null) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (state.editing != null) Icons.Outlined.Edit else Icons.AutoMirrored.Filled.Reply, null, tint = SvColors.Red, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (state.editing != null) "Edit message" else "Replying", style = MaterialTheme.typography.labelMedium, color = SvColors.Red)
                        Text(
                            (state.editing ?: reply)?.let { messagePreview(it.type, it.content) } ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText,
                        )
                    }
                    IconButton(onClick = if (state.editing != null) onCancelEdit else onCancelReply) { Icon(Icons.Outlined.Close, "Cancel", Modifier.size(18.dp)) }
                }
            }
            if (state.attachments.isNotEmpty()) {
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.attachments, key = { it.toString() }) { uri ->
                        Box(Modifier.size(72.dp).clip(RoundedCornerShape(12.dp)).background(Sv.colors.skeleton)) {
                            AsyncImage(uri, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            Icon(Icons.Outlined.InsertDriveFile, null, Modifier.align(Alignment.Center).size(20.dp), tint = Sv.colors.secondaryText)
                            RemoveBadge(Modifier.align(Alignment.TopEnd)) { onRemoveAttachment(uri) }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.Bottom) {
                if (state.editing == null) Box {
                    IconButton(onClick = { attachMenu = true }) { Icon(Icons.Outlined.AddCircleOutline, "Attach", tint = SvColors.Red) }
                    DropdownMenu(attachMenu, { attachMenu = false }) {
                        DropdownMenuItem(text = { Text("Photo or video") }, leadingIcon = { Icon(Icons.Outlined.Image, null) }, onClick = { attachMenu = false; onPickMedia() })
                        DropdownMenuItem(text = { Text("File") }, leadingIcon = { Icon(Icons.Outlined.AttachFile, null) }, onClick = { attachMenu = false; onPickFile() })
                        DropdownMenuItem(text = { Text("GIF link") }, leadingIcon = { Icon(Icons.Outlined.Gif, null) }, onClick = { attachMenu = false; onGif() })
                    }
                }
                OutlinedTextField(
                    value = draft, onValueChange = onChange, modifier = Modifier.weight(1f), maxLines = 6,
                    placeholder = { Text("Message") }, shape = RoundedCornerShape(22.dp),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = SvColors.Red, cursorColor = SvColors.Red, unfocusedBorderColor = Sv.colors.separator),
                )
                val canSend = draft.isNotBlank() || state.attachments.isNotEmpty()
                IconButton(onClick = onSend, enabled = canSend, modifier = Modifier.padding(start = 4.dp).clip(CircleShape).background(if (canSend) SvColors.Red else Color.Transparent)) {
                    Icon(if (state.editing != null) Icons.Outlined.Check else Icons.AutoMirrored.Filled.Send, "Send", tint = if (canSend) Color.White else Sv.colors.secondaryText)
                }
            }
        }
    }
}
