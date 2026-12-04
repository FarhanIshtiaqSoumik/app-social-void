package com.socialvoid.app.feature.profile

import androidx.lifecycle.SavedStateHandle
import androidx.navigation.toRoute
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.ToastManager
import com.socialvoid.app.navigation.Route
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class ProfileViewModel @Inject constructor(
    sessions: SessionManager,
    toasts: ToastManager,
    savedState: SavedStateHandle,
) : ProfileViewModelBase(sessions, toasts, { savedState.toRoute<Route.Profile>().handle })

@HiltViewModel
class MyProfileViewModel @Inject constructor(
    sessions: SessionManager,
    toasts: ToastManager,
) : ProfileViewModelBase(sessions, toasts, { sessions.requireSession().userId }) {
    val account = session.account
}
