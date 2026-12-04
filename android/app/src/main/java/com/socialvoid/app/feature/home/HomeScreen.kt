package com.socialvoid.app.feature.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.SvColors
import com.socialvoid.app.feature.post.PostCard
import com.socialvoid.app.feature.post.rememberPostCallbacks
import com.socialvoid.app.navigation.AppNavigator
import com.socialvoid.app.navigation.Route

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(nav: AppNavigator, onOpenDrawer: () -> Unit, vm: HomeViewModel = hiltViewModel()) {
    val scope by vm.scope.collectAsStateWithLifecycle()
    val state by vm.list(scope).state.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    val online by vm.network.online.collectAsStateWithLifecycle()
    val callbacks = rememberPostCallbacks(vm.actions)
    val viewer = LocalMediaViewer.current
    val listState = rememberLazyListState()

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Social Void", style = MaterialTheme.typography.titleLarge) },
                    navigationIcon = { IconButton(onClick = onOpenDrawer) { Icon(Icons.Outlined.Menu, "Menu") } },
                    actions = {
                        IconButton(onClick = { nav.go(Route.Search) }) { Icon(Icons.Outlined.Search, "Search") }
                        IconButton(onClick = { nav.go(Route.Notifications) }) {
                            BadgedBox(badge = { if (account.unreadNotifications > 0) Badge(containerColor = SvColors.Red) { Text(badgeText(account.unreadNotifications)) } }) {
                                Icon(Icons.Outlined.Notifications, "Notifications")
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
                SecondaryTabRow(selectedTabIndex = if (scope == "all") 0 else 1, containerColor = MaterialTheme.colorScheme.background) {
                    Tab(scope == "all", { vm.selectScope("all") }, text = { Text("For you") })
                    Tab(scope == "following", { vm.selectScope("following") }, text = { Text("Following") })
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { nav.go(Route.Composer()) }, containerColor = SvColors.Red, contentColor = Color.White) {
                Icon(Icons.Outlined.Edit, "New post")
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = vm::refresh, modifier = Modifier.padding(padding).fillMaxSize()) {
            when {
                state.loading && state.items.isEmpty() -> LazyColumn { items(4) { PostSkeleton() } }
                state.error != null && state.items.isEmpty() -> ErrorState(state.error!!, vm::refresh)
                state.isEmpty -> EmptyState(
                    if (scope == "following") Icons.Outlined.People else Icons.Outlined.DynamicFeed,
                    if (scope == "following") "Nothing from people you follow" else "No posts yet",
                    if (scope == "following") "Follow people to see their posts here. Try Trending or Search to discover accounts." else "Be the first to share something.",
                    actionLabel = if (scope == "following") "Discover people" else "Create a post",
                    onAction = { if (scope == "following") nav.go(Route.Trending) else nav.go(Route.Composer()) },
                )
                else -> LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 96.dp)) {
                    if (!online || state.stale) item { StaleBanner(if (!online) "You're offline. Showing saved posts." else "Couldn't refresh. Showing saved posts.", onRetry = vm::refresh) }
                    items(state.items, key = { it.id }) { post ->
                        PostCard(
                            post, callbacks,
                            onOpen = { nav.go(Route.PostDetail(post.id)) },
                            onOpenProfile = { nav.go(Route.Profile(it)) },
                            onOpenHashtag = { nav.go(Route.Hashtag(it)) },
                            onOpenMedia = { p, i -> viewer.show(p.media, i) },
                            onEdit = { nav.go(Route.Composer(it.id)) },
                        )
                    }
                    item { LoadMoreFooter(state.loadingMore, state.moreError, vm.list(scope)::loadMore) }
                }
            }
        }
    }
    // Infinite scroll
    val shouldLoadMore by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 4
        }
    }
    LaunchedEffect(shouldLoadMore, scope) { if (shouldLoadMore) vm.list(scope).loadMore() }
}

fun badgeText(n: Int) = if (n > 99) "99+" else n.toString()
