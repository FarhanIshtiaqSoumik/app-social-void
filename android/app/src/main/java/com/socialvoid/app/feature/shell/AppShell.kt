package com.socialvoid.app.feature.shell

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.socialvoid.app.core.datastore.AppPreferences
import com.socialvoid.app.core.datastore.SavedAccount
import com.socialvoid.app.core.network.Account
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.SessionViewModel
import com.socialvoid.app.core.ui.ToastManager
import com.socialvoid.app.core.ui.components.*
import com.socialvoid.app.core.ui.theme.Sv
import com.socialvoid.app.core.ui.theme.SvColors
import com.socialvoid.app.feature.chat.ArchivedChatsRoute
import com.socialvoid.app.feature.chat.ChatListRoute
import com.socialvoid.app.feature.chat.ConversationScreen
import com.socialvoid.app.feature.comments.PostDetailScreen
import com.socialvoid.app.feature.discover.HashtagScreen
import com.socialvoid.app.feature.discover.NewChatScreen
import com.socialvoid.app.feature.discover.SavedScreen
import com.socialvoid.app.feature.discover.SearchScreen
import com.socialvoid.app.feature.discover.TrendingScreen
import com.socialvoid.app.feature.home.HomeScreen
import com.socialvoid.app.feature.legal.CreditsScreen
import com.socialvoid.app.feature.legal.LegalRoute
import com.socialvoid.app.feature.notifications.NotificationsScreen
import com.socialvoid.app.feature.post.ComposerScreen
import com.socialvoid.app.feature.profile.EditProfileScreen
import com.socialvoid.app.feature.profile.FollowListScreen
import com.socialvoid.app.feature.profile.FollowRequestsScreen
import com.socialvoid.app.feature.profile.MyProfileRoute
import com.socialvoid.app.feature.profile.ProfileRoute
import com.socialvoid.app.feature.settings.AccountSettingsScreen
import com.socialvoid.app.feature.settings.BlockedUsersScreen
import com.socialvoid.app.feature.settings.NotificationSettingsScreen
import com.socialvoid.app.feature.settings.PrivacySettingsScreen
import com.socialvoid.app.feature.settings.SessionsScreen
import com.socialvoid.app.feature.settings.SettingsScreen
import com.socialvoid.app.navigation.AppNavigator
import com.socialvoid.app.navigation.DeepLink
import com.socialvoid.app.navigation.DeepLinkRouter
import com.socialvoid.app.navigation.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ShellViewModel @Inject constructor(
    sessions: SessionManager,
    prefs: AppPreferences,
    val deepLinks: DeepLinkRouter,
    val toasts: ToastManager,
) : SessionViewModel(sessions) {
    val account: StateFlow<Account> = session.account
    val currentKey: String get() = session.key
    val savedAccounts: StateFlow<List<SavedAccount>> = prefs.accounts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun switchTo(key: String) { viewModelScope.launch { sessions.switchTo(key) } }
    fun addAccount() { viewModelScope.launch { sessions.startAddAccount() } }

    /** Private media is downloaded through a short-lived signed link from the backend. */
    suspend fun downloadUrl(mediaId: String): String? = try { repos.discovery.downloadLink(mediaId).url } catch (_: Throwable) { null }

    /** Deep links carrying ?account= open only in the matching account (PRD §21.5). */
    fun consumeLinkFor(): DeepLink? {
        val link = deepLinks.pending.value ?: return null
        val target = link.accountUserId
        if (target != null && target != myUserId) {
            val match = savedAccounts.value.firstOrNull { it.userId == target && !it.needsReauth }
            if (match != null) { switchTo(match.key); return null }
            deepLinks.consume()
            toasts.error("That link belongs to an account that isn't signed in on this device.")
            return null
        }
        return deepLinks.consume()
    }
}

private data class Tab(val route: Route, val label: String, val selectedIcon: ImageVector, val icon: ImageVector)

private val TABS = listOf(
    Tab(Route.Home, "Home", Icons.Filled.Home, Icons.Outlined.Home),
    Tab(Route.Chats, "Chats", Icons.Filled.ChatBubble, Icons.Outlined.ChatBubbleOutline),
    Tab(Route.MyProfile, "Profile", Icons.Filled.Person, Icons.Outlined.Person),
)

private const val ANIM_MS = 260

@Composable
fun AppShell(vm: ShellViewModel = hiltViewModel()) {
    val controller = rememberNavController()
    val nav = remember(controller) { AppNavigator(controller) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val account by vm.account.collectAsStateWithLifecycle()
    val saved by vm.savedAccounts.collectAsStateWithLifecycle()
    val pendingLink by vm.deepLinks.pending.collectAsStateWithLifecycle()
    val backStack by controller.currentBackStackEntryAsState()
    val viewer = remember { MediaViewerController() }
    val openDrawer: () -> Unit = { scope.launch { drawerState.open() } }
    val dest = backStack?.destination
    val topLevel = TABS.firstOrNull { tab -> dest?.hasRoute(tab.route::class) == true }

    LaunchedEffect(pendingLink, backStack != null) {
        if (pendingLink == null || backStack == null) return@LaunchedEffect
        when (val link = vm.consumeLinkFor()) {
            is DeepLink.PostLink -> nav.go(Route.PostDetail(link.postId))
            is DeepLink.ProfileLink -> nav.go(Route.Profile(link.handle))
            is DeepLink.ConversationLink -> nav.go(Route.Conversation(link.conversationId))
            is DeepLink.NotificationsLink -> nav.go(Route.Notifications)
            else -> {}
        }
    }

    CompositionLocalProvider(LocalMediaViewer provides viewer) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = topLevel != null || drawerState.isOpen,
            drawerContent = {
                AppDrawer(account, saved.filter { it.key != vm.currentKey },
                    onNavigate = { r -> scope.launch { drawerState.close() }; nav.go(r) },
                    onSwitch = { k -> scope.launch { drawerState.close() }; vm.switchTo(k) },
                    onAddAccount = { scope.launch { drawerState.close() }; vm.addAccount() })
            },
        ) {
            Scaffold(
                contentWindowInsets = WindowInsets(0),
                bottomBar = {
                    if (topLevel != null) NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                        TABS.forEach { tab ->
                            val selected = tab == topLevel
                            NavigationBarItem(
                                selected = selected, onClick = { nav.switchTab(tab.route) },
                                icon = {
                                    BadgedBox(badge = {
                                        if (tab.route == Route.MyProfile && account.pendingFollowRequests > 0) Badge(containerColor = SvColors.Red) { Text("${account.pendingFollowRequests}") }
                                    }) { Icon(if (selected) tab.selectedIcon else tab.icon, tab.label) }
                                },
                                label = { Text(tab.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = SvColors.Red, selectedTextColor = SvColors.Red, indicatorColor = SvColors.Red.copy(alpha = 0.10f),
                                    unselectedIconColor = Sv.colors.secondaryText, unselectedTextColor = Sv.colors.secondaryText,
                                ),
                            )
                        }
                    }
                },
            ) { padding ->
                NavHost(
                    controller, startDestination = Route.Home, modifier = Modifier.padding(padding),
                    enterTransition = { slideInHorizontally(initialOffsetX = { it / 4 }, animationSpec = androidx.compose.animation.core.tween(ANIM_MS)) + fadeIn(androidx.compose.animation.core.tween(ANIM_MS)) },
                    exitTransition = { fadeOut(androidx.compose.animation.core.tween(ANIM_MS / 2)) },
                    popEnterTransition = { fadeIn(androidx.compose.animation.core.tween(ANIM_MS)) },
                    popExitTransition = { slideOutHorizontally(targetOffsetX = { it / 4 }, animationSpec = androidx.compose.animation.core.tween(ANIM_MS)) + fadeOut(androidx.compose.animation.core.tween(ANIM_MS)) },
                ) {
                    composable<Route.Home>(enterTransition = { EnterTransition.None }, exitTransition = { ExitTransition.None }) { HomeScreen(nav, openDrawer) }
                    composable<Route.Chats>(enterTransition = { EnterTransition.None }, exitTransition = { ExitTransition.None }) { ChatListRoute(nav, openDrawer) }
                    composable<Route.MyProfile>(enterTransition = { EnterTransition.None }, exitTransition = { ExitTransition.None }) { MyProfileRoute(nav, openDrawer) }
                    composable<Route.PostDetail> { PostDetailScreen(nav) }
                    composable<Route.Composer> { ComposerScreen(onClose = nav::back) }
                    composable<Route.Profile> { ProfileRoute(nav) }
                    composable<Route.EditProfile> { EditProfileScreen(onClose = nav::back) }
                    composable<Route.FollowList> { FollowListScreen(nav) }
                    composable<Route.FollowRequests> { FollowRequestsScreen(nav) }
                    composable<Route.Conversation> { ConversationScreen(nav) }
                    composable<Route.NewChat> { NewChatScreen(nav) }
                    composable<Route.ArchivedChats> { ArchivedChatsRoute(nav) }
                    composable<Route.Search> { SearchScreen(nav) }
                    composable<Route.Hashtag> { HashtagScreen(nav) }
                    composable<Route.Trending> { TrendingScreen(nav) }
                    composable<Route.Notifications> { NotificationsScreen(nav) }
                    composable<Route.Saved> { SavedScreen(nav) }
                    composable<Route.Settings> { SettingsScreen(nav) }
                    composable<Route.AccountSettings> { AccountSettingsScreen(nav) }
                    composable<Route.PrivacySettings> { PrivacySettingsScreen(nav) }
                    composable<Route.NotificationSettings> { NotificationSettingsScreen(nav) }
                    composable<Route.Sessions> { SessionsScreen(nav) }
                    composable<Route.BlockedUsers> { BlockedUsersScreen(nav) }
                    composable<Route.Legal> { entry -> LegalRoute(entry.toRoute<Route.Legal>().document, nav) }
                    composable<Route.Credits> { CreditsScreen(onBack = nav::back) }
                }
            }
        }
        MediaViewerHost(viewer, resolveDownload = { m -> vm.downloadUrl(m.id) }, onError = { vm.toasts.info(it) })
    }
}

@Composable
private fun AppDrawer(
    account: Account, otherAccounts: List<SavedAccount>,
    onNavigate: (Route) -> Unit, onSwitch: (String) -> Unit, onAddAccount: () -> Unit,
) {
    ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                UserAvatar(account.summary, 56.dp)
                Spacer(Modifier.height(10.dp))
                Text(account.summary.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("@${account.username}", style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
                Spacer(Modifier.height(6.dp))
                Text(
                    "${account.profile.followingCount} following · ${account.profile.followerCount} followers",
                    style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText,
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Sv.colors.separator)
            DrawerItem("Trending", Icons.Outlined.Whatshot) { onNavigate(Route.Trending) }
            DrawerItem("Search", Icons.Outlined.Search) { onNavigate(Route.Search) }
            DrawerItem("Notifications", Icons.Outlined.Notifications, badge = account.unreadNotifications) { onNavigate(Route.Notifications) }
            if (account.profile.isPrivate || account.pendingFollowRequests > 0) {
                DrawerItem("Follow requests", Icons.Outlined.PersonAdd, badge = account.pendingFollowRequests) { onNavigate(Route.FollowRequests) }
            }
            DrawerItem("Saved", Icons.Outlined.BookmarkBorder) { onNavigate(Route.Saved) }
            DrawerItem("Archived chats", Icons.Outlined.Archive) { onNavigate(Route.ArchivedChats) }
            DrawerItem("Settings", Icons.Outlined.Settings) { onNavigate(Route.Settings) }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Sv.colors.separator)
            DrawerItem("Privacy Policy", Icons.Outlined.PrivacyTip) { onNavigate(Route.Legal("privacy")) }
            DrawerItem("Terms of Service", Icons.Outlined.Gavel) { onNavigate(Route.Legal("terms")) }
            DrawerItem("Credits", Icons.Outlined.Info) { onNavigate(Route.Credits) }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Sv.colors.separator)
            Text("ACCOUNTS", style = MaterialTheme.typography.labelMedium, color = Sv.colors.secondaryText, modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp))
            otherAccounts.forEach { a ->
                NavigationDrawerItem(
                    label = {
                        Column {
                            Text(a.displayName?.takeIf { it.isNotBlank() } ?: a.username ?: a.email ?: "Account")
                            Text(if (a.needsReauth) "Sign in again" else "@${a.username ?: ""}", style = MaterialTheme.typography.bodySmall, color = Sv.colors.secondaryText)
                        }
                    },
                    icon = { Avatar(a.avatarUrl, a.displayName ?: a.username ?: "?", 32.dp, "#E53935") },
                    selected = false, onClick = { if (a.needsReauth) onAddAccount() else onSwitch(a.key) },
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
            DrawerItem("Add account", Icons.Outlined.PersonAddAlt, onClick = onAddAccount)
        }
    }
}

@Composable
private fun DrawerItem(label: String, icon: ImageVector, badge: Int = 0, onClick: () -> Unit) {
    NavigationDrawerItem(
        label = { Text(label) }, icon = { Icon(icon, null) }, selected = false, onClick = onClick,
        badge = { if (badge > 0) Badge(containerColor = SvColors.Red) { Text(if (badge > 99) "99+" else "$badge") } },
        modifier = Modifier.padding(horizontal = 12.dp),
    )
}
