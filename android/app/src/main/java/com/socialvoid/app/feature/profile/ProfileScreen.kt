package com.socialvoid.app.feature.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.socialvoid.app.core.common.TimeFormat
import com.socialvoid.app.core.config.AppConfig
import com.socialvoid.app.core.network.Profile
import com.socialvoid.app.core.ui.PagedState
import com.socialvoid.app.core.network.Post
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors
import com.socialvoid.app.feature.post.PostCard
import com.socialvoid.app.feature.post.rememberPostCallbacks
import com.socialvoid.app.feature.post.shareText
import com.socialvoid.app.navigation.AppNavigator
import com.socialvoid.app.navigation.Route

@Composable
fun ProfileRoute(nav: AppNavigator, vm: ProfileViewModel = hiltViewModel()) =
    ProfileContent(vm, nav, isTab = false, onOpenDrawer = null)

@Composable
fun MyProfileRoute(nav: AppNavigator, onOpenDrawer: () -> Unit, vm: MyProfileViewModel = hiltViewModel()) {
    // Reload when the account (e.g. after editing) changes.
    val account by vm.account.collectAsStateWithLifecycle()
    LaunchedEffect(account.profile.version, account.username) { vm.load() }
    ProfileContent(vm, nav, isTab = true, onOpenDrawer = onOpenDrawer)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileContent(vm: ProfileViewModelBase, nav: AppNavigator, isTab: Boolean, onOpenDrawer: (() -> Unit)?) {
    val state by vm.state.collectAsStateWithLifecycle()
    val postsList by vm.posts.collectAsStateWithLifecycle()
    val emptyPosts = remember { kotlinx.coroutines.flow.MutableStateFlow(PagedState<Post>()) }
    val posts by (postsList?.state ?: emptyPosts).collectAsStateWithLifecycle()
    val callbacks = rememberPostCallbacks(vm.actions)
    val viewer = LocalMediaViewer.current
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var reporting by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val p = state.profile

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(p?.let { "@${it.user.username}" } ?: "", style = MaterialTheme.typography.titleMedium) },
                navigationIcon = {
                    if (onOpenDrawer != null) IconButton(onClick = onOpenDrawer) { Icon(Icons.Outlined.Menu, "Menu") }
                    else IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    if (p != null) {
                        IconButton(onClick = { shareText(context, AppConfig.profileLink(p.user.username)) }) { Icon(Icons.Outlined.IosShare, "Share profile") }
                        if (isTab) {
                            IconButton(onClick = { nav.go(Route.Settings) }) { Icon(Icons.Outlined.Settings, "Settings") }
                        } else if (!p.isSelf) {
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                                DropdownMenu(menu, { menu = false }) {
                                    if (p.relationship.followsMe) DropdownMenuItem(text = { Text("Remove follower") }, leadingIcon = { Icon(Icons.Outlined.PersonRemove, null) }, onClick = { menu = false; confirmRemove = true })
                                    DropdownMenuItem(text = { Text("Report") }, leadingIcon = { Icon(Icons.Outlined.Flag, null) }, onClick = { menu = false; reporting = true })
                                    if (p.relationship.blockedByMe) DropdownMenuItem(text = { Text("Unblock") }, leadingIcon = { Icon(Icons.Outlined.Block, null) }, onClick = { menu = false; vm.unblock() })
                                    else DropdownMenuItem(text = { Text("Block", color = SvColors.Red) }, leadingIcon = { Icon(Icons.Outlined.Block, null, tint = SvColors.Red) }, onClick = { menu = false; confirmBlock = true })
                                }
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        floatingActionButton = {
            if (isTab) FloatingActionButton(onClick = { nav.go(Route.Composer()) }, containerColor = SvColors.Red, contentColor = Color.White) { Icon(Icons.Outlined.Edit, "New post") }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        when {
            state.loading -> CenteredLoading(Modifier.padding(padding))
            p == null -> Box(Modifier.padding(padding)) { state.error?.let { ErrorState(it, vm::load) } }
            else -> PullToRefreshBox(isRefreshing = posts.refreshing, onRefresh = vm::load, modifier = Modifier.padding(padding).fillMaxSize()) {
                LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 96.dp)) {
                    if (state.stale) item { StaleBanner("Offline — showing a saved copy of this profile.", onRetry = vm::load) }
                    item(key = "header") {
                        ProfileHeader(
                            p, state, isTab, nav,
                            onFollow = vm::toggleFollow,
                            onMessage = { vm.startChat { id -> nav.go(Route.Conversation(id)) } },
                        )
                    }
                    when {
                        p.relationship.blocksMe -> item { EmptyState(Icons.Outlined.Block, "Profile unavailable", "You can't view this profile.") }
                        p.relationship.blockedByMe -> item {
                            EmptyState(Icons.Outlined.Block, "You blocked @${p.user.username}", "Unblock to see their posts and let them interact with you.", actionLabel = "Unblock", onAction = { vm.unblock() })
                        }
                        !p.canViewContent -> item {
                            EmptyState(Icons.Outlined.Lock, "This account is private", "Follow @${p.user.username} to see their posts.")
                        }
                        posts.loading && posts.items.isEmpty() -> items(2) { PostSkeleton() }
                        posts.error != null && posts.items.isEmpty() -> item { ErrorState(posts.error!!, { postsList?.load() }) }
                        posts.isEmpty -> item {
                            EmptyState(
                                Icons.Outlined.Article, if (p.isSelf) "You haven't posted yet" else "No posts yet",
                                if (p.isSelf) "Share your first post with your followers." else "When @${p.user.username} posts, you'll see it here.",
                                actionLabel = if (p.isSelf) "Create a post" else null, onAction = { nav.go(Route.Composer()) },
                            )
                        }
                        else -> {
                            items(posts.items, key = { it.id }) { post ->
                                PostCard(
                                    post, callbacks, onOpen = { nav.go(Route.PostDetail(post.id)) },
                                    onOpenProfile = { if (it != p.user.username) nav.go(Route.Profile(it)) },
                                    onOpenHashtag = { nav.go(Route.Hashtag(it)) },
                                    onOpenMedia = { pp, i -> viewer.show(pp.media, i) }, onEdit = { nav.go(Route.Composer(it.id)) },
                                )
                            }
                            item { LoadMoreFooter(posts.loadingMore, posts.moreError) { postsList?.loadMore() } }
                        }
                    }
                }
            }
        }
    }
    val shouldLoadMore by remember { derivedStateOf { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= listState.layoutInfo.totalItemsCount - 3 } }
    LaunchedEffect(shouldLoadMore) { if (shouldLoadMore) postsList?.loadMore() }

    if (p != null) {
        if (confirmBlock) ConfirmDialog(
            "Block @${p.user.username}?", "They won't be able to find your profile, see your posts or message you. They won't be notified.",
            "Block", { vm.block() }, { confirmBlock = false },
        )
        if (confirmRemove) ConfirmDialog("Remove follower?", "@${p.user.username} will no longer follow you. They won't be notified.", "Remove", { vm.removeFollower() }, { confirmRemove = false })
        if (reporting) ReportDialog("Report @${p.user.username}", { r, d -> vm.report(r, d) }, { reporting = false })
    }
}

@Composable
private fun ProfileHeader(p: Profile, state: ProfileState, isTab: Boolean, nav: AppNavigator, onFollow: () -> Unit, onMessage: () -> Unit) {
    val accent = parseHexColor(p.user.accentColor)
    val viewer = LocalMediaViewer.current
    Column {
        Box(Modifier.fillMaxWidth().height(190.dp)) {
            Box(
                Modifier.fillMaxWidth().height(140.dp)
                    .background(Brush.linearGradient(listOf(accent, accent.copy(alpha = 0.55f)))),
            ) {
                if (p.bannerUrl != null) AsyncImage(p.bannerUrl, "Profile banner", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Box(
                Modifier.padding(start = 20.dp).align(Alignment.BottomStart).size(96.dp).clip(CircleShape)
                    .border(4.dp, MaterialTheme.colorScheme.background, CircleShape)
                    .clickable(enabled = p.user.avatarUrl != null) {
                        p.user.avatarUrl?.let { url -> viewer.show(listOf(com.socialvoid.app.core.network.Media(id = "avatar_${p.user.id}", url = url, mimeType = "image/jpeg", kind = "image")), 0) }
                    },
            ) {
                UserAvatar(p.user, 96.dp, online = state.presence?.state == "online")
            }
        }
        Column(Modifier.padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(p.user.displayName, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f, fill = false))
                if (p.isPrivate) { Spacer(Modifier.width(6.dp)); Icon(Icons.Outlined.Lock, "Private account", Modifier.size(18.dp), tint = Sv.colors.secondaryText) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("@${p.user.username}", color = Sv.colors.secondaryText)
                if (p.relationship.followsMe && !p.isSelf) {
                    Spacer(Modifier.width(8.dp))
                    Text("Follows you", style = MaterialTheme.typography.labelSmall, modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 6.dp, vertical = 2.dp))
                }
            }
            state.presence?.let { pr ->
                val text = when (pr.state) { "online" -> "Online"; "hidden" -> null; else -> pr.lastSeenAt?.let { TimeFormat.lastSeen(it) } }
                if (text != null) Text(text, style = MaterialTheme.typography.bodySmall, color = if (pr.state == "online") SvColors.Success else Sv.colors.secondaryText)
            }
            if (p.customStatus.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text("💬 ${p.customStatus}", style = MaterialTheme.typography.bodyMedium)
            }
            if (p.bio.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                MarkdownText(p.bio, style = MaterialTheme.typography.bodyMedium, onMention = { nav.go(Route.Profile(it)) }, onHashtag = { nav.go(Route.Hashtag(it)) })
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (p.website.isNotBlank()) {
                    Icon(Icons.Outlined.Link, null, Modifier.size(16.dp), tint = Sv.colors.secondaryText)
                    Spacer(Modifier.width(4.dp))
                    val url = if (p.website.startsWith("http")) p.website else "https://${p.website}"
                    MarkdownText("[${p.website.removePrefix("https://").removePrefix("http://")}]($url)", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(12.dp))
                }
                p.joinedAt?.let {
                    Icon(Icons.Outlined.CalendarMonth, null, Modifier.size(16.dp), tint = Sv.colors.secondaryText)
                    Spacer(Modifier.width(4.dp))
                    Text("Joined ${TimeFormat.monthYear(it)}", style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row {
                Stat(p.postCount, "Posts") {}
                Spacer(Modifier.width(24.dp))
                Stat(p.followerCount, "Followers") { if (p.canViewContent) nav.go(Route.FollowList(p.user.id, false, "Followers")) }
                Spacer(Modifier.width(24.dp))
                Stat(p.followingCount, "Following") { if (p.canViewContent) nav.go(Route.FollowList(p.user.id, true, "Following")) }
            }
            Spacer(Modifier.height(16.dp))
            if (p.isSelf) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SecondaryButton("Edit profile", { nav.go(Route.EditProfile) }, Modifier.weight(1f), icon = Icons.Outlined.Edit)
                    if (isTab) SecondaryButton("Saved", { nav.go(Route.Saved) }, Modifier.weight(1f), icon = Icons.Outlined.BookmarkBorder)
                }
            } else if (!p.relationship.blocksMe && !p.relationship.blockedByMe) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val f = p.relationship.following
                    if (f == "none") PrimaryButton(if (p.relationship.followsMe) "Follow back" else "Follow", onFollow, Modifier.weight(1f), loading = state.followBusy, icon = Icons.Outlined.PersonAdd)
                    else SecondaryButton(if (f == "pending") "Requested" else "Following", onFollow, Modifier.weight(1f), loading = state.followBusy, icon = if (f == "pending") Icons.Outlined.Schedule else Icons.Outlined.Check)
                    SecondaryButton("Message", onMessage, Modifier.weight(1f), icon = Icons.Outlined.ChatBubbleOutline)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        HorizontalDivider(color = Sv.colors.separator)
    }
}

@Composable
private fun Stat(count: Int, label: String, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(4.dp)) {
        Text(TimeFormat.compactCount(count), style = MaterialTheme.typography.titleMedium)
        Text(label, style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
    }
}
