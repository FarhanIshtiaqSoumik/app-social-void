package com.socialvoid.app.feature.post

import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import com.socialvoid.app.core.common.TimeFormat
import com.socialvoid.app.core.network.Post
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors

val REACTION_EMOJI = linkedMapOf(
    "like" to "👍", "love" to "❤️", "haha" to "😂", "wow" to "😮", "sad" to "😢", "angry" to "😡",
)

fun shareText(context: android.content.Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }
    context.startActivity(Intent.createChooser(intent, "Share via"))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PostCard(
    post: Post,
    callbacks: PostCallbacks,
    onOpen: (() -> Unit)?,
    onOpenProfile: (String) -> Unit,
    onOpenHashtag: (String) -> Unit,
    onOpenMedia: (Post, Int) -> Unit,
    onEdit: ((Post) -> Unit)? = null,
    onShowReactions: ((Post) -> Unit)? = null,
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
) {
    var menu by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf(false) }

    SvCard(modifier.padding(horizontal = 12.dp, vertical = 6.dp), onClick = onOpen) {
        // Header
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            UserAvatar(post.author, 42.dp, Modifier.clip(CircleShape).clickable(enabled = !post.author.isDeleted) { onOpenProfile(post.author.username) })
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (post.author.isDeleted) "Deleted user" else post.author.displayName,
                        style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (post.author.isDeleted) SvColors.Grey else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (post.pinned) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Filled.PushPin, "Pinned", tint = SvColors.Red, modifier = Modifier.size(14.dp))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!post.author.isDeleted) {
                        Text("@${post.author.username} · ", style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText, maxLines = 1)
                    }
                    Text(TimeFormat.relative(post.createdAt), style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
                    if (post.editedAt != null) Text(" · edited", style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
                    if (post.visibility != "public") {
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            if (post.visibility == "private") Icons.Outlined.Lock else Icons.Outlined.People,
                            if (post.visibility == "private") "Only me" else "Followers only",
                            tint = Sv.colors.secondaryText, modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreHoriz, "More options") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (post.saved) "Remove from saved" else "Save") },
                        leadingIcon = { Icon(if (post.saved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, null) },
                        onClick = { menu = false; callbacks.onSave(post) },
                    )
                    DropdownMenuItem(text = { Text("Share") }, leadingIcon = { Icon(Icons.Outlined.IosShare, null) }, onClick = { menu = false; callbacks.onShare(post) })
                    if (post.isOwn) {
                        if (onEdit != null) DropdownMenuItem(text = { Text("Edit") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) }, onClick = { menu = false; onEdit(post) })
                        DropdownMenuItem(
                            text = { Text("Delete", color = SvColors.Red) }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = SvColors.Red) },
                            onClick = { menu = false; confirmDelete = true },
                        )
                    } else {
                        DropdownMenuItem(text = { Text("Not interested") }, leadingIcon = { Icon(Icons.Outlined.VisibilityOff, null) }, onClick = { menu = false; callbacks.onHide(post) })
                        DropdownMenuItem(text = { Text("Report") }, leadingIcon = { Icon(Icons.Outlined.Flag, null) }, onClick = { menu = false; reporting = true })
                        if (!post.author.isDeleted) {
                            DropdownMenuItem(
                                text = { Text("Block @${post.author.username}", color = SvColors.Red) },
                                leadingIcon = { Icon(Icons.Outlined.Block, null, tint = SvColors.Red) },
                                onClick = { menu = false; confirmBlock = true },
                            )
                        }
                    }
                }
            }
        }
        // Content
        if (post.content.isNotBlank()) {
            MarkdownText(
                post.content, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                maxLines = if (expanded) Int.MAX_VALUE else 12, onMention = onOpenProfile, onHashtag = onOpenHashtag,
            )
        } else Spacer(Modifier.height(8.dp))
        if (post.media.isNotEmpty()) {
            MediaGrid(post.media, { onOpenMedia(post, it) }, Modifier.padding(horizontal = 12.dp))
            Spacer(Modifier.height(4.dp))
        }
        post.gifUrl?.let { GifView(it, Modifier.padding(horizontal = 12.dp).fillMaxWidth().heightIn(max = 320.dp)) }
        // Counts
        if (post.reactionCount > 0 || post.commentCount > 0) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (post.reactionCount > 0) {
                    Row(
                        Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = onShowReactions != null) { onShowReactions?.invoke(post) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        post.reactionSummary.sortedByDescending { it.count }.take(3).forEach { Text(REACTION_EMOJI[it.reaction] ?: "👍", fontSize = 13.sp) }
                        Spacer(Modifier.width(4.dp))
                        Text(TimeFormat.compactCount(post.reactionCount), style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
                    }
                }
                Spacer(Modifier.weight(1f))
                if (post.commentCount > 0) Text("${TimeFormat.compactCount(post.commentCount)} comments", style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
                if (post.shareCount > 0) Text(" · ${TimeFormat.compactCount(post.shareCount)} shares", style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Sv.colors.separator)
        // Actions
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp)) {
            Box(Modifier.weight(1f)) {
                val my = post.myReaction
                ActionButton(
                    label = if (my != null) my.replaceFirstChar { it.uppercase() } else "React",
                    emoji = my?.let { REACTION_EMOJI[it] },
                    icon = Icons.Outlined.FavoriteBorder,
                    active = my != null,
                    onClick = { callbacks.onReact(post, if (my == null) "like" else null) },
                    onLongClick = { picker = true },
                )
                if (picker) {
                    Popup(alignment = Alignment.TopStart, offset = androidx.compose.ui.unit.IntOffset(0, -150), onDismissRequest = { picker = false }) {
                        Surface(shape = RoundedCornerShape(28.dp), shadowElevation = 8.dp, color = MaterialTheme.colorScheme.surface) {
                            Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                                REACTION_EMOJI.forEach { (key, emoji) ->
                                    Box(
                                        Modifier.size(44.dp).clip(CircleShape)
                                            .background(if (post.myReaction == key) SvColors.Red.copy(alpha = 0.15f) else androidx.compose.ui.graphics.Color.Transparent)
                                            .clickable { picker = false; callbacks.onReact(post, if (post.myReaction == key) null else key) },
                                        contentAlignment = Alignment.Center,
                                    ) { Text(emoji, fontSize = 26.sp) }
                                }
                            }
                        }
                    }
                }
            }
            ActionButton("Comment", null, Icons.Outlined.ChatBubbleOutline, false, Modifier.weight(1f), onClick = { onOpen?.invoke() })
            ActionButton("Share", null, Icons.Outlined.IosShare, false, Modifier.weight(1f), onClick = { callbacks.onShare(post) })
        }
    }

    if (confirmDelete) ConfirmDialog("Delete post?", "This can't be undone.", "Delete", { callbacks.onDelete(post) }, { confirmDelete = false })
    if (confirmBlock) ConfirmDialog(
        "Block @${post.author.username}?", "They won't be able to see your content or message you, and you won't see theirs.",
        "Block", { callbacks.onBlock(post) }, { confirmBlock = false },
    )
    if (reporting) ReportDialog("Report post", { r, d -> callbacks.onReport(post, r, d) }, { reporting = false })
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ActionButton(
    label: String, emoji: String?, icon: androidx.compose.ui.graphics.vector.ImageVector, active: Boolean,
    modifier: Modifier = Modifier, onClick: () -> Unit, onLongClick: (() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (emoji != null) Text(emoji, fontSize = 17.sp)
        else Icon(if (active) Icons.Filled.Favorite else icon, null, tint = if (active) SvColors.Red else Sv.colors.secondaryText, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = if (active) SvColors.Red else Sv.colors.secondaryText, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium)
    }
}

/** Standard callbacks for a screen: share opens the system sheet. */
@Composable
fun rememberPostCallbacks(actions: PostActions): PostCallbacks {
    val context = LocalContext.current
    return remember(actions) { actions.callbacks { post -> actions.share(post) { url -> shareText(context, url) } } }
}
