package com.socialvoid.app.feature.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.PersonAddDisabled
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.socialvoid.app.core.common.TimeFormat
import com.socialvoid.app.core.network.UserSummary
import com.socialvoid.app.core.ui.PagedState
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors
import com.socialvoid.app.navigation.AppNavigator
import com.socialvoid.app.navigation.Route

@Composable
fun UserRow(user: UserSummary, subtitle: String? = null, onClick: () -> Unit, trailing: @Composable (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        UserAvatar(user, 46.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(if (user.isDeleted) "Deleted user" else user.displayName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle ?: "@${user.username}", style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
    }
}

@Composable
fun FollowButton(status: String, busy: Boolean, onClick: () -> Unit) {
    val label = when (status) { "accepted" -> "Following"; "pending" -> "Requested"; else -> "Follow" }
    if (status == "none") {
        Button(onClick = onClick, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = SvColors.Red), contentPadding = PaddingValues(horizontal = 16.dp)) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick, enabled = !busy, contentPadding = PaddingValues(horizontal = 16.dp)) { Text(label) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> PagedListScreen(
    title: String, onBack: () -> Unit, state: PagedState<T>, onRefresh: () -> Unit, onLoadMore: () -> Unit,
    key: (T) -> Any, empty: @Composable () -> Unit, row: @Composable (T) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(title) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
        },
    ) { padding ->
        PullToRefreshBox(state.refreshing, onRefresh, Modifier.padding(padding).fillMaxSize()) {
            when {
                state.loading && state.items.isEmpty() -> LazyColumn { items(6) { ListRowSkeleton() } }
                state.error != null && state.items.isEmpty() -> ErrorState(state.error, onRefresh)
                state.isEmpty -> empty()
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(state.items, key = key) { row(it) }
                    item {
                        LaunchedEffect(state.items.size) { onLoadMore() }
                        LoadMoreFooter(state.loadingMore, state.moreError, onLoadMore)
                    }
                }
            }
        }
    }
}

@Composable
fun FollowListScreen(nav: AppNavigator, vm: FollowListViewModel = hiltViewModel()) {
    val state by vm.list.state.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    PagedListScreen(
        vm.route.title, nav::back, state, { vm.list.load(refresh = true) }, vm.list::loadMore, { it.user.id },
        empty = { EmptyState(Icons.Outlined.People, if (vm.route.following) "Not following anyone yet" else "No followers yet", "People will appear here.") },
    ) { item ->
        UserRow(item.user, onClick = { nav.go(Route.Profile(item.user.username)) }) {
            if (!item.isSelf && !item.user.isDeleted) FollowButton(item.myFollowStatus, item.user.id in busy) { vm.toggleFollow(item) }
        }
    }
}

@Composable
fun FollowRequestsScreen(nav: AppNavigator, vm: FollowRequestsViewModel = hiltViewModel()) {
    val state by vm.list.state.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    PagedListScreen(
        "Follow requests", nav::back, state, { vm.list.load(refresh = true) }, vm.list::loadMore, { it.id },
        empty = { EmptyState(Icons.Outlined.PersonAddDisabled, "No pending requests", "When someone asks to follow your private account, you'll see it here.") },
    ) { item ->
        UserRow(item.user, subtitle = "@${item.user.username} · ${TimeFormat.relative(item.createdAt)}", onClick = { nav.go(Route.Profile(item.user.username)) }) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { vm.respond(item, true) }, enabled = item.id !in busy, colors = ButtonDefaults.buttonColors(containerColor = SvColors.Red), contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Accept") }
                OutlinedButton(onClick = { vm.respond(item, false) }, enabled = item.id !in busy, contentPadding = PaddingValues(horizontal = 14.dp)) { Text("Decline") }
            }
        }
    }
}
