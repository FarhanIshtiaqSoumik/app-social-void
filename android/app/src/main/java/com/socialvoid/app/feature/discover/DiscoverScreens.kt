package com.socialvoid.app.feature.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.socialvoid.app.core.network.Post
import com.socialvoid.app.core.ui.PagedList
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors
import com.socialvoid.app.feature.post.PostActions
import com.socialvoid.app.feature.post.PostCard
import com.socialvoid.app.feature.post.rememberPostCallbacks
import com.socialvoid.app.feature.profile.UserRow
import com.socialvoid.app.navigation.AppNavigator
import com.socialvoid.app.navigation.Route

private val TRENDING_TYPES = listOf("posts" to "Posts", "hashtags" to "Hashtags", "people" to "People")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrendingScreen(nav: AppNavigator, vm: TrendingViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val callbacks = rememberPostCallbacks(vm.actions)
    val viewer = LocalMediaViewer.current
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Trending") },
                    navigationIcon = { IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                    actions = { IconButton(onClick = { nav.go(Route.Search) }) { Icon(Icons.Outlined.Search, "Search") } },
                )
                SecondaryTabRow(selectedTabIndex = TRENDING_TYPES.indexOfFirst { it.first == state.type }) {
                    TRENDING_TYPES.forEach { (k, l) -> Tab(state.type == k, { vm.select(k) }, text = { Text(l) }) }
                }
            }
        },
    ) { padding ->
        val data = state.data[state.type]
        PullToRefreshBox(state.refreshing, { vm.load(force = true) }, Modifier.padding(padding).fillMaxSize()) {
            when {
                state.loading && data == null -> LazyColumn { items(4) { if (state.type == "posts") PostSkeleton() else ListRowSkeleton() } }
                state.error != null && data == null -> ErrorState(state.error!!, { vm.load() })
                data == null -> {}
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                    item {
                        Text(
                            "Ranked by recent reactions, comments, replies and shares. Updated every few minutes.",
                            style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText, modifier = Modifier.padding(16.dp),
                        )
                    }
                    when (state.type) {
                        "posts" -> if (data.posts.isEmpty()) item { EmptyState(Icons.Outlined.Whatshot, "Nothing trending yet", "Popular public posts from the last few days will show up here.") }
                        else items(data.posts, key = { it.id }) { post ->
                            PostCard(post, callbacks, { nav.go(Route.PostDetail(post.id)) }, { nav.go(Route.Profile(it)) }, { nav.go(Route.Hashtag(it)) }, { p, i -> viewer.show(p.media, i) })
                        }
                        "hashtags" -> if (data.hashtags.isEmpty()) item { EmptyState(Icons.Outlined.Tag, "No trending hashtags", "Use #hashtags in your posts to start a topic.") }
                        else itemsIndexed(data.hashtags, key = { _, h -> h.name }) { i, h ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RankBadge(i + 1)
                                Box(Modifier.weight(1f)) { HashtagRow(h) { nav.go(Route.Hashtag(h.name)) } }
                            }
                        }
                        else -> if (data.people.isEmpty()) item { EmptyState(Icons.Outlined.People, "No trending people", "Accounts gaining followers will appear here.") }
                        else itemsIndexed(data.people, key = { _, p -> p.user.id }) { i, p ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RankBadge(i + 1)
                                Box(Modifier.weight(1f)) { PersonRow(p, extra = if (p.newFollowers > 0) "+${p.newFollowers} this week" else null) { nav.go(Route.Profile(p.user.username)) } }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RankBadge(n: Int) {
    Box(Modifier.padding(start = 16.dp).size(26.dp).clip(CircleShape).background(if (n <= 3) SvColors.Red else Sv.colors.skeleton), contentAlignment = Alignment.Center) {
        Text("$n", style = MaterialTheme.typography.labelMedium, color = if (n <= 3) Color.White else MaterialTheme.colorScheme.onSurface)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PostListScreen(
    title: String, nav: AppNavigator, list: PagedList<Post>, actions: PostActions,
    emptyIcon: androidx.compose.ui.graphics.vector.ImageVector, emptyTitle: String, emptyBody: String,
) {
    val state by list.state.collectAsStateWithLifecycle()
    val callbacks = rememberPostCallbacks(actions)
    val viewer = LocalMediaViewer.current
    Scaffold(
        topBar = { TopAppBar(title = { Text(title) }, navigationIcon = { IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) },
    ) { padding ->
        PullToRefreshBox(state.refreshing, { list.load(refresh = true) }, Modifier.padding(padding).fillMaxSize()) {
            when {
                state.loading && state.items.isEmpty() -> LazyColumn { items(3) { PostSkeleton() } }
                state.error != null && state.items.isEmpty() -> ErrorState(state.error!!, { list.load() })
                state.isEmpty -> EmptyState(emptyIcon, emptyTitle, emptyBody)
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                    items(state.items, key = { it.id }) { post ->
                        PostCard(
                            post, callbacks, { nav.go(Route.PostDetail(post.id)) }, { nav.go(Route.Profile(it)) }, { nav.go(Route.Hashtag(it)) },
                            { p, i -> viewer.show(p.media, i) }, onEdit = { nav.go(Route.Composer(it.id)) },
                        )
                    }
                    item {
                        LaunchedEffect(state.items.size) { list.loadMore() }
                        LoadMoreFooter(state.loadingMore, state.moreError, list::loadMore)
                    }
                }
            }
        }
    }
}

@Composable
fun HashtagScreen(nav: AppNavigator, vm: HashtagViewModel = hiltViewModel()) =
    PostListScreen("#${vm.tag}", nav, vm.list, vm.actions, Icons.Outlined.Tag, "No posts with #${vm.tag}", "Posts you can see that use this hashtag will appear here.")

@Composable
fun SavedScreen(nav: AppNavigator, vm: SavedViewModel = hiltViewModel()) =
    PostListScreen("Saved", nav, vm.list, vm.actions, Icons.Outlined.BookmarkBorder, "No saved posts", "Tap ••• on any post and choose Save to keep it here. Only you can see your saved posts.")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewChatScreen(nav: AppNavigator, vm: NewChatViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    Scaffold(
        topBar = { TopAppBar(title = { Text("New message") }, navigationIcon = { IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            SvTextField(state.query, vm::setQuery, "Search people", Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = SvColors.Red)
            when {
                state.error != null && state.people.isEmpty() -> ErrorState(state.error!!, { vm.setQuery(state.query) })
                state.people.isEmpty() && !state.loading -> EmptyState(
                    Icons.Outlined.PersonSearch,
                    if (state.query.isBlank()) "Find someone to message" else "No people found",
                    if (state.query.isBlank()) "Search by name or @username. Some people only accept messages from followers." else "Try a different name or username.",
                )
                else -> LazyColumn {
                    if (state.query.isBlank() && state.people.isNotEmpty()) item { SectionHeader("People you follow") }
                    items(state.people, key = { it.user.id }) { p ->
                        UserRow(p.user, onClick = { vm.start(p.user.id) { id -> nav.replace(Route.Conversation(id)) } }) {
                            if (state.starting == p.user.id) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = SvColors.Red)
                        }
                    }
                }
            }
        }
    }
}
