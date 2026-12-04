package com.socialvoid.app.feature.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.socialvoid.app.core.common.TimeFormat
import com.socialvoid.app.core.network.Conversation
import com.socialvoid.app.core.realtime.ConnectionState
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors
import com.socialvoid.app.navigation.AppNavigator
import com.socialvoid.app.navigation.Route

@Composable
fun ChatListRoute(nav: AppNavigator, onOpenDrawer: () -> Unit, vm: ChatListViewModel = hiltViewModel()) =
    ChatListContent(vm, nav, onOpenDrawer)

@Composable
fun ArchivedChatsRoute(nav: AppNavigator, vm: ArchivedChatsViewModel = hiltViewModel()) =
    ChatListContent(vm, nav, null)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun ChatListContent(vm: ChatListViewModelBase, nav: AppNavigator, onOpenDrawer: (() -> Unit)?) {
    val state by vm.list.state.collectAsStateWithLifecycle()
    val online by vm.network.online.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    var menuFor by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(if (vm.archived) "Archived" else "Chats", style = MaterialTheme.typography.titleLarge)
                        val status = when {
                            !online -> "Waiting for network…"
                            connection == ConnectionState.CONNECTING || connection == ConnectionState.RECONNECTING -> "Connecting…"
                            else -> null
                        }
                        if (status != null) Text(status, style = MaterialTheme.typography.labelSmall, color = Sv.colors.secondaryText)
                    }
                },
                navigationIcon = {
                    if (onOpenDrawer != null) IconButton(onClick = onOpenDrawer) { Icon(Icons.Outlined.Menu, "Menu") }
                    else IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = { if (!vm.archived) IconButton(onClick = { nav.go(Route.ArchivedChats) }) { Icon(Icons.Outlined.Archive, "Archived chats") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        floatingActionButton = {
            if (!vm.archived) FloatingActionButton(onClick = { nav.go(Route.NewChat) }, containerColor = SvColors.Red, contentColor = Color.White) {
                Icon(Icons.Outlined.AddComment, "New message")
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        PullToRefreshBox(state.refreshing, vm::refresh, Modifier.padding(padding).fillMaxSize()) {
            when {
                state.loading && state.items.isEmpty() -> LazyColumn { items(8) { ListRowSkeleton() } }
                state.error != null && state.items.isEmpty() -> ErrorState(state.error!!, vm::refresh)
                state.isEmpty -> EmptyState(
                    if (vm.archived) Icons.Outlined.Archive else Icons.Outlined.ChatBubbleOutline,
                    if (vm.archived) "No archived chats" else "No conversations yet",
                    if (vm.archived) "Chats you archive will appear here." else "Start a private conversation with someone you follow or who follows you.",
                    actionLabel = if (vm.archived) null else "New message", onAction = { nav.go(Route.NewChat) },
                )
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                    if (state.stale) item { StaleBanner("Offline — showing saved chats.", onRetry = vm::refresh) }
                    items(state.items, key = { it.id }) { c ->
                        Box {
                            ConversationRow(c, vm.myUserId, onClick = { nav.go(Route.Conversation(c.id)) }, onLongClick = { menuFor = c.id })
                            DropdownMenu(menuFor == c.id, { menuFor = null }) {
                                DropdownMenuItem(text = { Text(if (c.pinned) "Unpin" else "Pin") }, leadingIcon = { Icon(Icons.Outlined.PushPin, null) }, onClick = { menuFor = null; vm.togglePin(c) })
                                DropdownMenuItem(text = { Text(if (c.muted) "Unmute" else "Mute") }, leadingIcon = { Icon(if (c.muted) Icons.Outlined.NotificationsActive else Icons.Outlined.NotificationsOff, null) }, onClick = { menuFor = null; vm.toggleMute(c) })
                                if (c.unreadCount > 0) DropdownMenuItem(text = { Text("Mark as read") }, leadingIcon = { Icon(Icons.Outlined.DoneAll, null) }, onClick = { menuFor = null; vm.markRead(c) })
                                DropdownMenuItem(text = { Text(if (c.archived) "Unarchive" else "Archive") }, leadingIcon = { Icon(Icons.Outlined.Archive, null) }, onClick = { menuFor = null; vm.toggleArchive(c) })
                            }
                        }
                    }
                    item {
                        LaunchedEffect(state.items.size) { vm.list.loadMore() }
                        LoadMoreFooter(state.loadingMore, state.moreError, vm.list::loadMore)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(c: Conversation, myId: String, onClick: () -> Unit, onLongClick: () -> Unit) {
    val unread = c.unreadCount > 0
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        UserAvatar(c.peer, 54.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (c.peer.isDeleted) "Deleted user" else c.peer.displayName, style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    color = if (c.peer.isDeleted) SvColors.Grey else Color.Unspecified,
                )
                if (c.muted) { Spacer(Modifier.width(4.dp)); Icon(Icons.Outlined.NotificationsOff, "Muted", Modifier.size(14.dp), tint = Sv.colors.secondaryText) }
                if (c.pinned) { Spacer(Modifier.width(4.dp)); Icon(Icons.Filled.PushPin, "Pinned", Modifier.size(14.dp), tint = Sv.colors.secondaryText) }
                Spacer(Modifier.weight(1f))
                Text(TimeFormat.relative(c.lastMessage?.createdAt ?: c.lastActivityAt), style = MaterialTheme.typography.labelSmall, color = if (unread) SvColors.Red else Sv.colors.secondaryText)
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val last = c.lastMessage
                if (last != null && last.senderId == myId) {
                    val read = c.peerReadSequence?.let { it >= last.sequence } == true
                    val delivered = c.peerDeliveredSequence >= last.sequence
                    Icon(
                        if (read || delivered) Icons.Outlined.DoneAll else Icons.Outlined.Done, null, Modifier.size(15.dp),
                        tint = if (read) SvColors.Red else Sv.colors.secondaryText,
                    )
                    Spacer(Modifier.width(3.dp))
                }
                Text(
                    when {
                        c.blockedByMe -> "You blocked this user"
                        last == null -> "Say hello 👋"
                        else -> last.preview
                    },
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    color = if (unread) MaterialTheme.colorScheme.onSurface else Sv.colors.secondaryText,
                    fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
                )
                if (unread) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier.clip(CircleShape).background(if (c.muted) SvColors.Grey else SvColors.Red).padding(horizontal = 7.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(if (c.unreadCount > 99) "99+" else c.unreadCount.toString(), color = Color.White, style = MaterialTheme.typography.labelSmall) }
                }
            }
        }
    }
}
