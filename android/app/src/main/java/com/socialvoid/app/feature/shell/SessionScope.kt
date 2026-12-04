package com.socialvoid.app.feature.shell

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner

/**
 * Gives everything signed in to one account its own ViewModelStore. When the account changes (switch,
 * sign-out) the store is cleared, so no ViewModel — and no data — survives into another account.
 */
@Composable
fun SessionScope(sessionKey: String, activity: ComponentActivity, content: @Composable () -> Unit) {
    val owner = remember(sessionKey) {
        object : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
            override val viewModelStore = ViewModelStore()
            override val defaultViewModelProviderFactory: ViewModelProvider.Factory get() = activity.defaultViewModelProviderFactory
            override val defaultViewModelCreationExtras: CreationExtras get() = activity.defaultViewModelCreationExtras
        }
    }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { content() }
}
