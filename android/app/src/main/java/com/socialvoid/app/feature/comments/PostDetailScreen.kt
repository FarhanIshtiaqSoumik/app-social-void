package com.socialvoid.app.feature.comments

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.socialvoid.app.core.common.TimeFormat
import com.socialvoid.app.core.network.Comment
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors
import com.socialvoid.app.feature.post.PostCard
import com.socialvoid.app.feature.post.REACTION_EMOJI
import com.socialvoid.app.feature.post.rememberPostCallbacks
import com.socialvoid.app.navigation.AppNavigator
import com.socialvoid.app.navigation.Route

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PostDetailScreen(nav: AppNavigator, vm: PostDetailViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val draft by vm.draft.collectAsStateWithLifecycle()
    val callbacks = rememberPostCallbacks(vm.actions)
    val viewer = LocalMediaViewer.current
    LaunchedEffect(state.removed) { if (state.removed) nav.back() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Post") },
                navigationIcon = { IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = {
            if (state.post != null) CommentComposer(
                draft, vm::setDraft, vm::send, state.sending, state.replyingTo, state.editing,
                onCancelReply = { vm.replyTo(null) }, onCancelEdit = vm::cancelEdit,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        val post = state.post
        when {
            state.loading -> CenteredLoading(Modifier.padding(padding))
            post == null -> Box(Modifier.padding(padding)) {
                state.error?.let { ErrorState(it, vm::load) }
            }
            else -> LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                item(key = "post") {
                    PostCard(
                        post, callbacks, onOpen = null,
                        onOpenProfile = { nav.go(Route.Profile(it)) }, onOpenHashtag = { nav.go(Route.Hashtag(it)) },
                        onOpenMedia = { p, i -> viewer.show(p.media, i) }, onEdit = { nav.go(Route.Composer(it.id)) },
                        onShowReactions = { vm.showReactions() }, expanded = true,
                    )
                }
                item(key = "comments_header") {
                    Text("Comments", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                }
                state.pinned?.let { pinned ->
                    item(key = "pinned_${pinned.id}") {
                        CommentThread(pinned, state, vm, nav, pinnedSlot = true)
                    }
                }
                items(state.comments, key = { it.id }) { c -> CommentThread(c, state, vm, nav, pinnedSlot = false) }
                item(key = "comments_footer") {
                    when {
                        state.commentsLoading -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), color = SvColors.Red, strokeWidth = 2.dp) }
                        state.commentsError != null -> LoadMoreFooter(false, state.commentsError, { vm.loadComments(state.comments.isEmpty()) })
                        state.comments.isEmpty() && state.pinned == null -> Text(
                            "No comments yet. Start the conversation.", color = Sv.colors.secondaryText,
                            modifier = Modifier.fillMaxWidth().padding(24.dp), style = MaterialTheme.typography.bodyMedium,
                        )
                        state.commentsCursor != null -> TextButton(onClick = { vm.loadComments() }, modifier = Modifier.fillMaxWidth()) { Text("Load more comments", color = SvColors.Red) }
                    }
                }
            }
        }
    }

    state.reactions?.let { list ->
        ModalBottomSheet(onDismissRequest = vm::hideReactions) {
            Text("Reactions", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                items(list, key = { it.user.id }) { r ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.hideReactions(); nav.go(Route.Profile(r.user.username)) }.padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        UserAvatar(r.user, 40.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.user.displayName, style = MaterialTheme.typography.bodyLarge)
                            Text("@${r.user.username}", style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
                        }
                        Text(REACTION_EMOJI[r.reaction] ?: "👍", fontSize = 22.sp)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun CommentThread(c: Comment, state: PostDetailState, vm: PostDetailViewModel, nav: AppNavigator, pinnedSlot: Boolean) {
    Column {
        CommentRow(c, vm, nav, isReply = false, pinned = pinnedSlot)
        val replies = state.replies[c.id]
        replies?.items?.forEach { r -> CommentRow(r, vm, nav, isReply = true, pinned = false) }
        if (c.replyCount > 0 && (replies == null || replies.nextCursor != null || !replies.loaded)) {
            val remaining = c.replyCount - (replies?.items?.size ?: 0)
            TextButton(onClick = { vm.toggleReplies(c) }, modifier = Modifier.padding(start = 64.dp)) {
                if (replies?.loading == true) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                else Text(if (replies == null) "View ${c.replyCount} ${if (c.replyCount == 1) "reply" else "replies"}" else "View ${remaining.coerceAtLeast(1)} more", color = SvColors.Red)
            }
        } else if (replies?.loaded == true && replies.items.isNotEmpty()) {
            TextButton(onClick = { vm.toggleReplies(c) }, modifier = Modifier.padding(start = 64.dp)) { Text("Hide replies", color = Sv.colors.secondaryText) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CommentRow(c: Comment, vm: PostDetailViewModel, nav: AppNavigator, isReply: Boolean, pinned: Boolean) {
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { if (!c.isDeleted) menu = true })
            .padding(start = if (isReply) 64.dp else 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
    ) {
        UserAvatar(c.author, if (isReply) 30.dp else 36.dp, Modifier.clip(CircleShape).clickable(enabled = !c.author.isDeleted) { nav.go(Route.Profile(c.author.username)) })
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Column(Modifier.clip(RoundedCornerShape(16.dp)).background(Sv.colors.card).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (c.author.isDeleted) "Deleted user" else c.author.displayName, style = MaterialTheme.typography.titleSmall, color = if (c.author.isDeleted) SvColors.Grey else Color.Unspecified)
                    if (pinned || c.isPinned) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Filled.PushPin, "Pinned", tint = SvColors.Red, modifier = Modifier.size(13.dp))
                        Text(" Pinned", style = MaterialTheme.typography.labelSmall, color = SvColors.Red)
                    }
                }
                if (c.isDeleted) {
                    Text("This comment was deleted", style = MaterialTheme.typography.bodyMedium, color = Sv.colors.secondaryText)
                } else {
                    MarkdownText(
                        (c.replyToUser?.let { "@${it.username} " } ?: "") + c.content, style = MaterialTheme.typography.bodyMedium,
                        onMention = { nav.go(Route.Profile(it)) }, onHashtag = { nav.go(Route.Hashtag(it)) },
                    )
                }
            }
            if (!c.isDeleted) {
                Row(Modifier.padding(start = 8.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(TimeFormat.relative(c.createdAt) + if (c.editedAt != null) " · edited" else "", style = MaterialTheme.typography.labelSmall, color = Sv.colors.secondaryText)
                    Spacer(Modifier.width(14.dp))
                    Text(
                        if (c.myReaction != null) "${REACTION_EMOJI[c.myReaction]} Liked" else "Like",
                        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                        color = if (c.myReaction != null) SvColors.Red else Sv.colors.secondaryText,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { vm.react(c, if (c.myReaction == null) "like" else null) }.padding(4.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Reply", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = Sv.colors.secondaryText,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { vm.replyTo(c) }.padding(4.dp),
                    )
                    if (c.reactionCount > 0) {
                        Spacer(Modifier.weight(1f))
                        Text("❤ ${c.reactionCount}", style = MaterialTheme.typography.labelSmall, color = Sv.colors.secondaryText)
                    }
                }
            }
        }
        Box {
            DropdownMenu(menu, { menu = false }) {
                if (c.isOwn) DropdownMenuItem(text = { Text("Edit") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) }, onClick = { menu = false; vm.startEdit(c) })
                if (c.canPin) {
                    if (pinned || c.isPinned) DropdownMenuItem(text = { Text("Unpin") }, leadingIcon = { Icon(Icons.Outlined.PushPin, null) }, onClick = { menu = false; vm.unpin() })
                    else DropdownMenuItem(text = { Text("Pin to top") }, leadingIcon = { Icon(Icons.Outlined.PushPin, null) }, onClick = { menu = false; vm.pin(c) })
                }
                if (c.canDelete) DropdownMenuItem(text = { Text("Delete", color = SvColors.Red) }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = SvColors.Red) }, onClick = { menu = false; confirmDelete = true })
                if (!c.isOwn) DropdownMenuItem(text = { Text("Report") }, leadingIcon = { Icon(Icons.Outlined.Flag, null) }, onClick = { menu = false; reporting = true })
            }
        }
    }
    if (confirmDelete) ConfirmDialog("Delete comment?", "This can't be undone.", "Delete", { vm.delete(c) }, { confirmDelete = false })
    if (reporting) ReportDialog("Report comment", { r, d -> vm.report(c, r, d) }, { reporting = false })
}

@Composable
private fun CommentComposer(
    draft: String, onChange: (String) -> Unit, onSend: () -> Unit, sending: Boolean,
    replyingTo: Comment?, editing: Comment?, onCancelReply: () -> Unit, onCancelEdit: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 6.dp) {
        Column(Modifier.navigationBarsPadding().imePadding()) {
            if (replyingTo != null || editing != null) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (editing != null) "Editing comment" else "Replying to @${replyingTo!!.author.username}",
                        style = MaterialTheme.typography.labelMedium, color = Sv.colors.secondaryText, modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = if (editing != null) onCancelEdit else onCancelReply) { Icon(Icons.Outlined.Close, "Cancel", Modifier.size(18.dp)) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = draft, onValueChange = onChange, modifier = Modifier.weight(1f), maxLines = 5,
                    placeholder = { Text(if (replyingTo != null) "Write a reply…" else "Write a comment…") },
                    shape = RoundedCornerShape(22.dp),
                    supportingText = if (draft.length > 1800) ({ Text("${draft.length}/2000") }) else null,
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = SvColors.Red, cursorColor = SvColors.Red),
                )
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = onSend, enabled = draft.isNotBlank() && !sending) {
                    if (sending) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = SvColors.Red)
                    else Icon(Icons.AutoMirrored.Filled.Send, "Send", tint = if (draft.isNotBlank()) SvColors.Red else Sv.colors.secondaryText)
                }
            }
        }
    }
}
