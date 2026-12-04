package com.socialvoid.app.feature.settings

import android.app.Activity
import android.content.Context
import androidx.lifecycle.viewModelScope
import com.socialvoid.app.core.auth.ProviderAuth
import com.socialvoid.app.core.auth.ProviderCancelled
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.ErrorCode
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.datastore.AppPreferences
import com.socialvoid.app.core.datastore.SavedAccount
import com.socialvoid.app.core.network.Account
import com.socialvoid.app.core.network.BlockedItem
import com.socialvoid.app.core.network.EventPreference
import com.socialvoid.app.core.network.SessionInfo
import com.socialvoid.app.core.network.Settings
import com.socialvoid.app.core.session.SessionManager
import com.socialvoid.app.core.ui.SessionViewModel
import com.socialvoid.app.core.ui.ToastManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.TimeZone
import javax.inject.Inject

/** Settings hub + preference editing (privacy, notifications, theme) with optimistic updates. */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    sessions: SessionManager,
    prefs: AppPreferences,
    private val toasts: ToastManager,
) : SessionViewModel(sessions) {
    val account: StateFlow<Account> = session.account
    val savedAccounts: StateFlow<List<SavedAccount>> = prefs.accounts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val currentKey: String get() = session.key
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    init {
        // Pull the latest settings once (another device may have changed them).
        viewModelScope.launch {
            try {
                val s = repos.account.settings()
                sessions.updateAccount(account.value.copy(settings = s))
            } catch (_: Throwable) { /* cached account settings stay visible */ }
        }
    }

    private fun patch(local: (Settings) -> Settings, body: JsonObject) {
        val before = account.value
        val optimistic = before.copy(settings = local(before.settings))
        viewModelScope.launch {
            sessions.updateAccount(optimistic)
            try {
                val server = repos.account.updateSettings(body)
                sessions.updateAccount(account.value.copy(settings = server))
            } catch (e: Throwable) {
                sessions.updateAccount(account.value.copy(settings = before.settings))
                toasts.error(e.toAppError())
            }
        }
    }

    fun setTheme(v: String) = patch({ it.copy(theme = v) }, buildJsonObject { put("theme", v) })
    fun setMessagePermission(v: String) = patch({ it.copy(messagePermission = v) }, buildJsonObject { put("message_permission", v) })
    fun setMentionPermission(v: String) = patch({ it.copy(mentionPermission = v) }, buildJsonObject { put("mention_permission", v) })
    fun setShowOnline(v: Boolean) = patch({ it.copy(showOnline = v) }, buildJsonObject { put("show_online", v) })
    fun setReadReceipts(v: Boolean) = patch({ it.copy(readReceipts = v) }, buildJsonObject { put("read_receipts", v) })
    fun setMediaAutoDownload(v: String) = patch({ it.copy(mediaAutoDownload = v) }, buildJsonObject { put("media_auto_download", v) })
    fun setPushEnabled(v: Boolean) = patch({ it.copy(pushEnabled = v) }, buildJsonObject { put("push_enabled", v) })
    fun setInAppEnabled(v: Boolean) = patch({ it.copy(inAppEnabled = v) }, buildJsonObject { put("in_app_enabled", v) })
    fun setPreviews(v: Boolean) = patch({ it.copy(notificationPreviews = v) }, buildJsonObject { put("notification_previews", v) })

    fun setQuietHours(enabled: Boolean, start: Int, end: Int) {
        val tz = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
        patch(
            { it.copy(quietHoursEnabled = enabled, quietStartMinute = start, quietEndMinute = end, tzOffsetMinutes = tz) },
            buildJsonObject {
                put("quiet_hours_enabled", enabled); put("quiet_start_minute", start); put("quiet_end_minute", end); put("tz_offset_minutes", tz)
            },
        )
    }

    fun setEvent(eventType: String, push: Boolean, inApp: Boolean) {
        val pref = EventPreference(eventType, push, if (eventType == "security") true else inApp)
        patch(
            { s -> s.copy(events = s.events.filterNot { it.eventType == eventType } + pref) },
            buildJsonObject {
                put("events", buildJsonArray {
                    add(buildJsonObject { put("event_type", eventType); put("push_enabled", pref.pushEnabled); put("in_app_enabled", pref.inAppEnabled) })
                })
            },
        )
    }

    fun eventPref(s: Settings, type: String) = s.events.firstOrNull { it.eventType == type } ?: EventPreference(type)

    /** Private account lives on the profile (versioned) rather than in settings. */
    fun setPrivate(v: Boolean) {
        if (_saving.value) return
        _saving.value = true
        viewModelScope.launch {
            try {
                val p = account.value.profile
                val updated = repos.profiles.rawUpdateProfile(buildJsonObject { put("is_private", v); put("version", p.version) })
                sessions.updateAccount(updated)
                toasts.success(if (v) "Your account is now private" else "Your account is now public")
            } catch (e: Throwable) {
                val err = e.toAppError()
                if (err.code == ErrorCode.RESOURCE_CONFLICT) sessions.refreshAccount()
                toasts.error(err)
            } finally {
                _saving.value = false
            }
        }
    }

    fun switchTo(key: String) { viewModelScope.launch { sessions.switchTo(key) } }
    fun addAccount() { viewModelScope.launch { sessions.startAddAccount() } }
    fun signOut() { viewModelScope.launch { sessions.signOut(session.key) } }
    fun removeSaved(key: String) { viewModelScope.launch { sessions.removeSaved(key) } }
}

data class AccountSettingsState(
    val username: String = "",
    val usernameError: String? = null,
    val savingUsername: Boolean = false,
    val busy: String? = null,
    /** Set when a sensitive action needs a fresh sign-in; value = the pending action. */
    val reauthFor: String? = null,
    val firebaseProviders: List<String> = emptyList(),
)

@HiltViewModel
class AccountSettingsViewModel @Inject constructor(
    sessions: SessionManager,
    private val toasts: ToastManager,
    @ApplicationContext private val context: Context,
) : SessionViewModel(sessions) {
    val account: StateFlow<Account> = session.account
    private val _state = MutableStateFlow(AccountSettingsState(username = session.account.value.username))
    val state: StateFlow<AccountSettingsState> = _state.asStateFlow()
    private val firebaseUser get() = sessions.firebaseAuth(session.key).currentUser

    init { refreshProviders() }

    private fun refreshProviders() = _state.update { it.copy(firebaseProviders = firebaseUser?.let(ProviderAuth::providersOf) ?: emptyList()) }

    fun setUsername(v: String) = _state.update { it.copy(username = v.trim().removePrefix("@").lowercase().take(40), usernameError = null) }

    fun saveUsername() {
        val name = _state.value.username
        com.socialvoid.app.feature.auth.AuthValidation.username(name)?.let { msg -> _state.update { it.copy(usernameError = msg) }; return }
        if (name == account.value.username) return
        _state.update { it.copy(savingUsername = true) }
        viewModelScope.launch {
            try {
                sessions.updateAccount(repos.account.changeUsername(name))
                toasts.success("Username changed to @$name")
            } catch (e: Throwable) {
                val err = e.toAppError()
                _state.update { it.copy(usernameError = err.fieldErrors()["username"] ?: if (err.code == ErrorCode.USERNAME_TAKEN) err.message else null) }
                if (_state.value.usernameError == null) toasts.error(err)
            } finally {
                _state.update { it.copy(savingUsername = false) }
            }
        }
    }

    private fun busy(tag: String, block: suspend () -> Unit) {
        if (_state.value.busy != null) return
        _state.update { it.copy(busy = tag) }
        viewModelScope.launch {
            try {
                block()
            } catch (_: ProviderCancelled) {
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val err = e.toAppError()
                if (err.code == ErrorCode.AUTH_RECENT_LOGIN_REQUIRED) _state.update { it.copy(reauthFor = tag) }
                else toasts.error(err)
            } finally {
                _state.update { it.copy(busy = null) }
                refreshProviders()
            }
        }
    }

    fun link(activity: Activity, provider: String) = busy("link:$provider") {
        val user = firebaseUser ?: throw AppError.of(ErrorCode.AUTH_REQUIRED)
        if (provider !in ProviderAuth.providersOf(user)) ProviderAuth.link(activity, user, provider)
        sessions.updateAccount(repos.account.linkProvider())
        toasts.success("Sign-in method added")
    }

    fun unlink(id: String, provider: String) {
        busy("unlink:$id:$provider") {
            sessions.updateAccount(repos.account.unlinkProvider(id))
            firebaseUser?.let { ProviderAuth.unlinkLocal(it, provider) }
            toasts.success("Sign-in method removed")
        }
    }

    fun deleteAccount() = busy("delete") {
        repos.account.deleteAccount()
        sessions.onAccountDeleted()
    }

    /** Exports the user's data (PRD §21) as a JSON file and returns it for sharing. */
    fun export(onReady: (File) -> Unit) = busy("export") {
        val data = repos.account.export()
        val file = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            File(dir, "social-void-export-${account.value.username}.json").apply { writeText(data.toString()) }
        }
        onReady(file)
    }

    fun dismissReauth() = _state.update { it.copy(reauthFor = null) }

    /** Re-authenticates, then retries the action that needed it. */
    fun reauthenticate(activity: Activity, provider: String, password: String?) {
        val action = _state.value.reauthFor ?: return
        _state.update { it.copy(reauthFor = null, busy = "reauth") }
        viewModelScope.launch {
            try {
                val user = firebaseUser ?: throw AppError.of(ErrorCode.AUTH_REQUIRED)
                ProviderAuth.reauthenticate(activity, user, password, provider)
            } catch (_: ProviderCancelled) {
                _state.update { it.copy(busy = null) }
                return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val err = e.toAppError()
                _state.update { it.copy(busy = null, reauthFor = if (err.code == ErrorCode.AUTH_INVALID) action else null) }
                toasts.error(err)
                return@launch
            }
            _state.update { it.copy(busy = null) }
            when {
                action == "delete" -> deleteAccount()
                action.startsWith("unlink:") -> action.split(":").let { if (it.size >= 3) unlink(it[1], it[2]) }
            }
        }
    }
}

data class SessionsState(val loading: Boolean = true, val items: List<SessionInfo> = emptyList(), val error: AppError? = null, val busy: String? = null)

@HiltViewModel
class SessionsViewModel @Inject constructor(sessions: SessionManager, private val toasts: ToastManager) : SessionViewModel(sessions) {
    private val _state = MutableStateFlow(SessionsState())
    val state: StateFlow<SessionsState> = _state.asStateFlow()

    init { load() }

    fun load() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                _state.update { it.copy(loading = false, items = repos.account.sessions().sortedByDescending { s -> s.current }) }
            } catch (e: Throwable) {
                _state.update { it.copy(loading = false, error = e.toAppError()) }
            }
        }
    }

    fun revoke(id: String) {
        _state.update { it.copy(busy = id) }
        viewModelScope.launch {
            try {
                repos.account.revokeSession(id)
                _state.update { it.copy(items = it.items.filterNot { s -> s.id == id }) }
                toasts.success("Device signed out")
            } catch (e: Throwable) { toasts.error(e.toAppError()) } finally { _state.update { it.copy(busy = null) } }
        }
    }

    fun revokeOthers() {
        _state.update { it.copy(busy = "others") }
        viewModelScope.launch {
            try {
                val n = repos.account.revokeOthers()
                _state.update { it.copy(items = it.items.filter { s -> s.current }) }
                toasts.success(if (n == 1) "Signed out 1 device" else "Signed out $n devices")
            } catch (e: Throwable) { toasts.error(e.toAppError()) } finally { _state.update { it.copy(busy = null) } }
        }
    }
}

data class BlockedState(val loading: Boolean = true, val items: List<BlockedItem> = emptyList(), val error: AppError? = null, val busy: String? = null)

@HiltViewModel
class BlockedUsersViewModel @Inject constructor(sessions: SessionManager, private val toasts: ToastManager) : SessionViewModel(sessions) {
    private val _state = MutableStateFlow(BlockedState())
    val state: StateFlow<BlockedState> = _state.asStateFlow()

    init { load() }

    fun load() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try { _state.update { it.copy(loading = false, items = repos.profiles.blocked()) } } catch (e: Throwable) { _state.update { it.copy(loading = false, error = e.toAppError()) } }
        }
    }

    fun unblock(item: BlockedItem) {
        _state.update { it.copy(busy = item.user.id) }
        viewModelScope.launch {
            try {
                repos.profiles.unblock(item.user.id)
                _state.update { it.copy(items = it.items.filterNot { b -> b.user.id == item.user.id }) }
                toasts.success("Unblocked @${item.user.username}")
            } catch (e: Throwable) { toasts.error(e.toAppError()) } finally { _state.update { it.copy(busy = null) } }
        }
    }
}
