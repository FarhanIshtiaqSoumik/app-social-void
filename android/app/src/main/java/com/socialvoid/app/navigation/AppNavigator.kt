package com.socialvoid.app.navigation

import androidx.compose.runtime.Stable
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController

/** Thin wrapper over the NavController so screens depend on intent ("go", "back"), not on navigation APIs. */
@Stable
class AppNavigator(val controller: NavHostController) {
    fun go(route: Route) {
        when (route) {
            Route.Home, Route.Chats, Route.MyProfile -> switchTab(route)
            else -> controller.navigate(route) { launchSingleTop = true }
        }
    }

    /** Replaces the current screen (e.g. New chat → Conversation) so Back skips it. */
    fun replace(route: Route) {
        val current = controller.currentBackStackEntry?.destination?.id
        controller.navigate(route) {
            if (current != null) popUpTo(current) { inclusive = true }
            launchSingleTop = true
        }
    }

    fun back() {
        if (!controller.popBackStack()) switchTab(Route.Home)
    }

    fun switchTab(route: Route) {
        controller.navigate(route) {
            popUpTo(controller.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
}
