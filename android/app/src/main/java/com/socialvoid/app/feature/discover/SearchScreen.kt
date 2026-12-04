package com.socialvoid.app.feature.discover

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.socialvoid.app.core.network.HashtagCount
import com.socialvoid.app.core.network.PersonResult
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors
import com.socialvoid.app.feature.post.PostCard
import com.socialvoid.app.feature.post.rememberPostCallbacks
import com.socialvoid.app.feature.profile.UserRow
import com.socialvoid.app.navigation.AppNavigator
import com.socialvoid.app.navigation.Route

private val SEARCH_TYPES = listOf("all" to "All", "people" to "People", "posts" to "Posts", "hashtags" to "Hashtags")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(nav: AppNavigator, vm: SearchViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val callbacks = rememberPostCallbacks(vm.actions)
    val viewer = LocalMediaViewer.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (state.query.isEmpty()) runCatching { focus.requestFocus() } }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                    title = {
                        TextField(
                            value = state.query, onValueChange = vm::setQuery, singleLine = true,
                            placeholder = { Text("Search people, posts, #hashtags") },
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                            trailingIcon = { if (state.query.isNotEmpty()) IconButton(onClick = { vm.setQuery("") }) { Icon(Icons.Outlined.Close, "Clear") } },
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = SvColors.Red,
                            ),
                        )
                    },
                )
                ScrollableTabRow(selectedTabIndex = SEARCH_TYPES.indexOfFirst { it.first == state.type }, edgePadding = 12.dp) {
                    SEARCH_TYPES.forEach { (key, label) -> Tab(state.type == key, { vm.setType(key) }, text = { Text(label) }) }
                }
                if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = SvColors.Red) else Spacer(Modifier.height(4.dp))
            }
        },
    ) { padding ->
        val r = state.results
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                state.query.isBlank() -> EmptyState(Icons.Outlined.TravelExplore, "Search Social Void", "Find people by name or @username, posts by keyword, or topics by #hashtag.")
                state.error != null && r == null -> ErrorState(state.error!!, { vm.search(immediate = true) })
                r == null -> {}
                r.people.isEmpty() && r.posts.isEmpty() && r.hashtags.isEmpty() && !state.loading ->
                    EmptyState(Icons.Outlined.SearchOff, "No results for \"${state.query}\"", "Check the spelling or try a different word.")
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                    if (r.people.isNotEmpty()) {
                        item { SectionHeader("People") }
                        items(r.people, key = { "u_" + it.user.id }) { p -> PersonRow(p) { nav.go(Route.Profile(p.user.username)) } }
                    }
                    if (r.hashtags.isNotEmpty()) {
                        item { SectionHeader("Hashtags") }
                        items(r.hashtags, key = { "h_" + it.name }) { h -> HashtagRow(h) { nav.go(Route.Hashtag(h.name)) } }
                    }
                    if (r.posts.isNotEmpty()) {
                        item { SectionHeader("Posts") }
                        items(r.posts, key = { "p_" + it.id }) { post ->
                            PostCard(
                                post, callbacks, onOpen = { nav.go(Route.PostDetail(post.id)) }, onOpenProfile = { nav.go(Route.Profile(it)) },
                                onOpenHashtag = { nav.go(Route.Hashtag(it)) }, onOpenMedia = { p, i -> viewer.show(p.media, i) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PersonRow(p: PersonResult, extra: String? = null, onClick: () -> Unit) {
    val subtitle = buildString {
        append("@${p.user.username}")
        if (p.followerCount > 0) append(" · ${com.socialvoid.app.core.common.TimeFormat.compactCount(p.followerCount)} followers")
        if (extra != null) append(" · $extra")
        if (p.myFollowStatus == "accepted") append(" · Following")
    }
    UserRow(p.user, subtitle = subtitle, onClick = onClick)
}

@Composable
fun HashtagRow(h: HashtagCount, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.Tag, null, tint = SvColors.Red)
        Spacer(Modifier.width(12.dp))
        Column {
            Text("#${h.name}", style = MaterialTheme.typography.bodyLarge)
            Text(
                "${h.postCount} posts" + if (h.people > 0) " · ${h.people} people" else "",
                style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText,
            )
        }
    }
}
