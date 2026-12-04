package com.socialvoid.app.feature.notifications

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.socialvoid.app.core.common.TimeFormat
import com.socialvoid.app.core.network.AppNotification
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors
import com.socialvoid.app.navigation.AppNavigator
import com.socialvoid.app.navigation.Route
import kotlinx.serialization.json.JsonPrimitive

private fun AppNotification.str(key: String): String? = (data[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** Human text for a notification, derived from its type and data (no message content is stored server-side). */
fun AppNotification.describe(): String {
    val who = actor?.let { if (it.isDeleted) "Deleted user" else it.displayName } ?: "Someone"
    return when (eventType) {
        "new_follower" -> "$who started following you"
        "follow_request" -> "$who requested to follow you"
        "follow_accepted" -> "$who accepted your follow request"
        "post_reaction" -> "$who reacted ${str("reaction")?.let { reactionEmoji(it) } ?: ""} to your post".replace("  ", " ")
        "comment" -> "$who commented on your post"
        "reply" -> "$who replied to your comment"
        "mention" -> "$who mentioned you"
        "new_message" -> "$who sent you a message"
        "moderation" -> when (str("action")) {
            "warn" -> "Your account received a warning for violating the Terms"
            else -> "A moderation action was applied to your account"
        }
        "security" -> when (str("change")) {
            "username" -> "Your username was changed"
            "provider_linked" -> "A sign-in method (${str("provider") ?: "provider"}) was linked to your account"
            "provider_unlinked" -> "A sign-in method was removed from your account"
            "session_revoked" -> "A device was signed out of your account"
            else -> "Security update for your account"
        }
        else -> "New activity"
    }
}

private fun reactionEmoji(r: String) = when (r) {
    "like" -> "👍"; "love" -> "❤️"; "haha" -> "😂"; "wow" -> "😮"; "sad" -> "😢"; "angry" -> "😠"; else -> ""
}

private fun iconFor(type: String): Pair<ImageVector, Color> = when (type) {
    "new_follower", "follow_request", "follow_accepted" -> Icons.Outlined.PersonAdd to Color(0xFF007AFF)
    "post_reaction" -> Icons.Outlined.Favorite to SvColors.Red
    "comment", "reply" -> Icons.Outlined.ChatBubbleOutline to Color(0xFF34C759)
    "mention" -> Icons.Outlined.AlternateEmail to Color(0xFFFF9500)
    "new_message" -> Icons.Outlined.Mail to SvColors.Red
    "security", "moderation" -> Icons.Outlined.Shield to Color(0xFF8E8E93)
    else -> Icons.Outlined.Notifications to SvColors.Red
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(nav: AppNavigator, vm: NotificationsViewModel = hiltViewModel()) {
    val state by vm.list.state.collectAsStateWithLifecycle()
    val unread by vm.unread.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Notifications") },
                navigationIcon = { IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { if (unread > 0) TextButton(onClick = vm::markAllRead) { Text("Mark all read", color = SvColors.Red) } },
            )
        },
    ) { padding ->
        PullToRefreshBox(state.refreshing, { vm.list.load(refresh = true) }, Modifier.padding(padding).fillMaxSize()) {
            when {
                state.loading && state.items.isEmpty() -> LazyColumn { items(6) { ListRowSkeleton() } }
                state.error != null && state.items.isEmpty() -> ErrorState(state.error!!, { vm.list.load() })
                state.isEmpty -> EmptyState(Icons.Outlined.NotificationsNone, "No notifications yet", "Follows, reactions, comments and mentions will show up here.")
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                    if (state.stale) item { StaleBanner("Showing saved notifications. Pull to refresh.") }
                    items(state.items, key = { it.id }) { n ->
                        NotificationRow(n) {
                            vm.open(n)
                            val postId = n.str("post_id") ?: n.targetId.takeIf { n.targetType == "post" }
                            when {
                                n.eventType == "follow_request" -> nav.go(Route.FollowRequests)
                                n.eventType == "new_message" && n.targetId != null -> nav.go(Route.Conversation(n.targetId))
                                postId != null -> nav.go(Route.PostDetail(postId, commentId = n.targetId.takeIf { n.targetType == "comment" }))
                                n.actor != null && !n.actor.isDeleted -> nav.go(Route.Profile(n.actor.username))
                                n.eventType == "security" -> nav.go(Route.Sessions)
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

@Composable
private fun NotificationRow(n: AppNotification, onClick: () -> Unit) {
    val unread = n.readAt == null
    val (icon, tint) = iconFor(n.eventType)
    Row(
        Modifier.fillMaxWidth().background(if (unread) SvColors.Red.copy(alpha = 0.06f) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            if (n.actor != null) UserAvatar(n.actor, 44.dp)
            else Box(Modifier.size(44.dp).clip(CircleShape).background(tint.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) { Icon(icon, null, tint = tint) }
            if (n.actor != null) Box(
                Modifier.align(Alignment.BottomEnd).size(20.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface).padding(2.dp)
                    .clip(CircleShape).background(tint),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(11.dp)) }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(n.describe(), style = MaterialTheme.typography.bodyMedium, fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal)
            Text(TimeFormat.relative(n.createdAt), style = MaterialTheme.typography.labelSmall, color = Sv.colors.secondaryText)
        }
        if (unread) Box(Modifier.padding(start = 8.dp).size(8.dp).clip(CircleShape).background(SvColors.Red))
    }
}
