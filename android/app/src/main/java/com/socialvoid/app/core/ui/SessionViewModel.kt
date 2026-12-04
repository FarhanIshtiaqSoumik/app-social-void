package com.socialvoid.app.core.ui

import androidx.lifecycle.ViewModel
import com.socialvoid.app.core.data.Repositories
import com.socialvoid.app.core.session.ActiveSession
import com.socialvoid.app.core.session.SessionManager

/**
 * Base for screens that belong to a signed-in account. The navigation graph is rebuilt on every
 * account switch, so a ViewModel never outlives — or leaks data between — accounts.
 */
abstract class SessionViewModel(protected val sessions: SessionManager) : ViewModel() {
    protected val session: ActiveSession = sessions.requireSession()
    protected val repos: Repositories get() = session.repos
    val myUserId: String get() = session.userId
}
