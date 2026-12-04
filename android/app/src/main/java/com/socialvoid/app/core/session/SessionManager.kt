package com.socialvoid.app.core.session

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.firebase.messaging.FirebaseMessaging
import com.socialvoid.app.core.auth.FirebaseAccounts
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.ErrorCode
import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.config.AppConfig
import com.socialvoid.app.core.network.FcmTokenRemoval
import com.socialvoid.app.core.data.AccountContext
import com.socialvoid.app.core.data.Repositories
import com.socialvoid.app.core.media.MediaUploader
import com.socialvoid.app.core.database.AccountDatabase
import com.socialvoid.app.core.database.CacheEntry
import com.socialvoid.app.core.database.DatabaseProvider
import com.socialvoid.app.core.datastore.AppPreferences
import com.socialvoid.app.core.datastore.SavedAccount
import com.socialvoid.app.core.network.Account
import com.socialvoid.app.core.network.ApiFactory
import com.socialvoid.app.core.network.FcmTokenRequest
import com.socialvoid.app.core.network.NetworkJson
import com.socialvoid.app.core.network.NetworkMonitor
import com.socialvoid.app.core.network.apiCall
import com.socialvoid.app.core.network.api.SocialVoidApi
import com.socialvoid.app.core.realtime.RealtimeClient
import com.socialvoid.app.core.sync.SyncScheduler
import com.socialvoid.app.core.ui.ToastManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Everything belonging to the currently active account. Recreated on every account switch. */
class ActiveSession(
    val key: String,
    val userId: String,
    val api: SocialVoidApi,
    val db: AccountDatabase,
    val realtime: RealtimeClient,
    initialAccount: Account,
    /** Cancelled when the session ends, so no work of one account outlives a switch. */
    val scope: CoroutineScope,
    val repos: Repositories,
) {
    private val _account = MutableStateFlow(initialAccount)
    val account: StateFlow<Account> = _account.asStateFlow()
    val offlineStart: Boolean get() = startedOffline
    internal var startedOffline = false

    internal fun setAccount(account: Account) { _account.value = account }
}

sealed interface SessionState {
    data object Loading : SessionState
    data object NotConfigured : SessionState
    data class SignedOut(val accounts: List<SavedAccount>, val addingAccount: Boolean = false) : SessionState
    data class NeedsVerification(val key: String, val email: String) : SessionState
    data class NeedsProfile(val key: String, val email: String?, val suggestedUsername: String?, val suggestedName: String?) : SessionState
    data class Ready(val session: ActiveSession) : SessionState
    data class Failed(val key: String, val error: AppError) : SessionState
}

@Singleton
class SessionManager @Inject constructor(
    private val firebase: FirebaseAccounts,
    private val prefs: AppPreferences,
    private val databases: DatabaseProvider,
    private val apiFactory: ApiFactory,
    private val network: NetworkMonitor,
    private val toasts: ToastManager,
    private val syncScheduler: SyncScheduler,
    private val uploader: MediaUploader,
) {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private val _state = MutableStateFlow<SessionState>(SessionState.Loading)
    val state: StateFlow<SessionState> = _state.asStateFlow()
    private var previousKey: String? = null
    private var foreground = false
    private val apis = mutableMapOf<String, SocialVoidApi>()

    val current: ActiveSession? get() = (state.value as? SessionState.Ready)?.session
    fun requireSession(): ActiveSession = current ?: throw AppError.of(ErrorCode.AUTH_REQUIRED)

    init {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                foreground = true
                current?.realtime?.start()
            }
            override fun onStop(owner: LifecycleOwner) {
                foreground = false
                current?.realtime?.stop()
            }
        })
        appScope.launch {
            network.online.drop(1).collectLatest { online ->
                val s = current ?: return@collectLatest
                if (online) {
                    s.realtime.onNetworkAvailable()
                    syncScheduler.runNow(s.userId)
                    if (s.startedOffline) refreshAccount()
                } else {
                    s.realtime.onNetworkLost()
                }
            }
        }
    }

    fun api(key: String): SocialVoidApi = synchronized(apis) {
        apis.getOrPut(key) { apiFactory.create(apiFactory.authenticatedClient(prefs::deviceId, firebase.tokenSource(key))) }
    }

    fun firebaseAuth(key: String) = firebase.auth(key)
    fun newAccountKey() = firebase.newAccountKey()

    /** Called once at app start. */
    private var bootstrapped = false

    fun bootstrap() {
        if (bootstrapped) return
        bootstrapped = true
        appScope.launch {
            if (!firebase.isConfigured || !AppConfig.isBackendConfigured) {
                _state.value = SessionState.NotConfigured
                return@launch
            }
            val active = prefs.activeKeyNow()
            if (active != null) activate(active) else showSignedOut()
        }
    }

    private suspend fun showSignedOut(adding: Boolean = false) {
        _state.value = SessionState.SignedOut(prefs.accountsNow(), adding)
    }

    /** Called by the auth screens after Firebase sign-in succeeded on [key]. */
    suspend fun onFirebaseSignedIn(key: String) {
        val uid = firebase.user(key)?.uid
        // If this identity is already saved under another key, keep the new instance only.
        for (saved in prefs.accountsNow()) {
            if (saved.key != key && firebase.user(saved.key)?.uid == uid) {
                firebase.signOut(saved.key)
                prefs.removeAccount(saved.key)
            }
        }
        prefs.upsertAccount(SavedAccount(key = key, email = firebase.user(key)?.email))
        activate(key)
    }

    /** Resolves the state of [key]: verification, registration, or a ready session. */
    suspend fun activate(key: String) = mutex.withLock {
        teardown()
        _state.value = SessionState.Loading
        val user = firebase.user(key)
        if (user == null) {
            prefs.updateAccount(key) { it.copy(needsReauth = true) }
            prefs.setActive(null)
            showSignedOut()
            return@withLock
        }
        val passwordOnly = user.providerData.none { it.providerId == "google.com" || it.providerId == "github.com" }
        if (passwordOnly && !user.isEmailVerified) {
            prefs.setActive(key)
            _state.value = SessionState.NeedsVerification(key, user.email ?: "")
            return@withLock
        }
        val saved = prefs.accountsNow().firstOrNull { it.key == key }
        try {
            val me = withContext(Dispatchers.IO) { apiCall { api(key).me() } }
            val account = me.account
            if (!me.registered || account == null) {
                prefs.setActive(key)
                _state.value = SessionState.NeedsProfile(
                    key, user.email,
                    suggestedUsername = prefs.pendingUsername() ?: user.email?.substringBefore('@'),
                    suggestedName = user.displayName,
                )
                return@withLock
            }
            startSession(key, account, offline = false)
        } catch (e: Throwable) {
            val err = e.toAppError()
            when (err.code) {
                ErrorCode.SESSION_REVOKED, ErrorCode.AUTH_INVALID, ErrorCode.AUTH_EXPIRED -> {
                    firebase.signOut(key)
                    prefs.updateAccount(key) { it.copy(needsReauth = true) }
                    prefs.setActive(null)
                    toasts.error(err.message)
                    showSignedOut()
                }
                ErrorCode.EMAIL_NOT_VERIFIED -> _state.value = SessionState.NeedsVerification(key, user.email ?: "")
                ErrorCode.NETWORK_ERROR, ErrorCode.NETWORK_TIMEOUT, ErrorCode.SERVER_UNAVAILABLE, ErrorCode.DATABASE_UNAVAILABLE -> {
                    // Offline-first: open the cached account if we have one.
                    val cached = saved?.userId?.let { cachedAccount(it) }
                    if (cached != null) startSession(key, cached, offline = true)
                    else _state.value = SessionState.Failed(key, err)
                }
                else -> _state.value = SessionState.Failed(key, err)
            }
        }
    }

    private suspend fun cachedAccount(userId: String): Account? = withContext(Dispatchers.IO) {
        val entry = databases.get(userId).cache().get(ACCOUNT_CACHE_KEY) ?: return@withContext null
        try { NetworkJson.json.decodeFromString(Account.serializer(), entry.json) } catch (_: Exception) { null }
    }

    private suspend fun startSession(key: String, account: Account, offline: Boolean) {
        val db = databases.get(account.id)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val realtime = RealtimeClient(apiFactory.baseClient, firebase.tokenSource(key), prefs::deviceId, scope)
        val repos = Repositories(AccountContext(key, account.id, api(key), db), uploader)
        val session = ActiveSession(key, account.id, api(key), db, realtime, account, scope, repos)
        session.startedOffline = offline
        persistAccount(key, account, db)
        prefs.setActive(key)
        prefs.setPendingUsername(null)
        _state.value = SessionState.Ready(session)
        if (foreground || ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            foreground = true
            realtime.start()
        }
        scope.launch {
            realtime.events.collect { event ->
                when (event.type) {
                    "session.revoked" -> {
                        toasts.error("This device was signed out of @${account.username}.")
                        signOut(key, remote = false)
                    }
                    "notification.new" -> session.setAccount(session.account.value.let { it.copy(unreadNotifications = it.unreadNotifications + 1) })
                    // Keep the local message store current even when no chat screen is open.
                    "message.new", "message.updated" -> launch(Dispatchers.IO) {
                        try {
                            val message = repos.chat.applyEvent(event.body)
                            if (event.type == "message.new" && message != null && message.senderId != account.id) {
                                runCatching { repos.chat.markDelivered(message.conversationId, message.sequence) }
                            }
                        } catch (_: Throwable) {}
                    }
                }
            }
        }
        if (!offline) scope.launch(Dispatchers.IO) { registerPushToken(session) }
        scope.launch(Dispatchers.IO) {
            if (repos.pending.count() > 0) syncScheduler.runNow(account.id)
        }
    }

    private suspend fun persistAccount(key: String, account: Account, db: AccountDatabase) {
        withContext(Dispatchers.IO) {
            db.cache().put(CacheEntry(ACCOUNT_CACHE_KEY, NetworkJson.json.encodeToString(Account.serializer(), account)))
        }
        prefs.upsertAccount(
            SavedAccount(
                key = key, userId = account.id, username = account.username, displayName = account.profile.displayName,
                avatarUrl = account.profile.avatarUrl, email = account.email, needsReauth = false, theme = account.settings.theme,
            ),
        )
    }

    /** Re-reads the account from the server (after profile/settings edits). */
    suspend fun refreshAccount(): Result<Account> {
        val s = current ?: return Result.failure(AppError.of(ErrorCode.AUTH_REQUIRED))
        return try {
            val me = withContext(Dispatchers.IO) { apiCall { s.api.me() } }
            val account = me.account ?: return Result.failure(AppError.of(ErrorCode.REGISTRATION_REQUIRED))
            updateAccount(account)
            s.startedOffline = false
            Result.success(account)
        } catch (e: Throwable) {
            Result.failure(e.toAppError())
        }
    }

    suspend fun updateAccount(account: Account) {
        val s = current ?: return
        if (account.id != s.userId) return
        s.setAccount(account)
        persistAccount(s.key, account, s.db)
    }

    fun adjustUnreadNotifications(count: Int) {
        val s = current ?: return
        s.setAccount(s.account.value.copy(unreadNotifications = count.coerceAtLeast(0)))
    }

    private suspend fun registerPushToken(session: ActiveSession) {
        try {
            val token = FirebaseMessaging.getInstance().token.await()
            prefs.setLastFcmToken(token)
            apiCall { session.api.registerFcmToken(FcmTokenRequest(token, AppConfig.versionName)) }
        } catch (_: Throwable) {
            // Push is optional; the app works fully without it.
        }
    }

    /** Called by the messaging service when FCM rotates the token. */
    fun onNewPushToken(token: String) {
        appScope.launch(Dispatchers.IO) {
            prefs.setLastFcmToken(token)
            val s = current ?: return@launch
            try { apiCall { s.api.registerFcmToken(FcmTokenRequest(token, AppConfig.versionName)) } } catch (_: Throwable) {}
        }
    }

    private fun teardown() {
        val s = current ?: return
        previousKey = s.key
        s.realtime.stop()
        s.scope.cancel()
    }

    suspend fun switchTo(key: String) {
        if (current?.key == key) return
        activate(key)
    }

    /** Shows the sign-in screens without losing the saved accounts. */
    suspend fun startAddAccount() = mutex.withLock {
        teardown()
        showSignedOut(adding = true)
    }

    /** Returns to the previously active account when "add account" is cancelled. */
    suspend fun cancelAddAccount() {
        val back = previousKey ?: prefs.accountsNow().firstOrNull { !it.needsReauth }?.key
        if (back != null) activate(back) else showSignedOut()
    }

    /** Signs out [key], wiping its local data. Activates another saved account if there is one. */
    suspend fun signOut(key: String, remote: Boolean = true) {
        val saved = prefs.accountsNow().firstOrNull { it.key == key }
        val wasActive = current?.key == key || prefs.activeKeyNow() == key
        if (remote) {
            prefs.lastFcmToken()?.let { token ->
                try { withContext(Dispatchers.IO) { apiCall { api(key).unregisterFcmToken(FcmTokenRemoval(token)) } } } catch (_: Throwable) {}
            }
        }
        mutex.withLock {
            if (current?.key == key) teardown()
            firebase.signOut(key)
            synchronized(apis) { apis.remove(key) }
            saved?.userId?.let { userId ->
                syncScheduler.cancel(userId)
                withContext(Dispatchers.IO) { databases.delete(userId) }
            }
            prefs.removeAccount(key)
        }
        if (wasActive) {
            val next = prefs.accountsNow().firstOrNull { !it.needsReauth && firebase.user(it.key) != null }
            if (next != null) activate(next.key) else { prefs.setActive(null); showSignedOut() }
        } else if (state.value is SessionState.SignedOut) {
            showSignedOut()
        }
    }

    /** Removes the saved account entry (used for accounts that need re-authentication). */
    suspend fun removeSaved(key: String) = signOut(key, remote = false)

    /** Called after the account was deleted on the server. */
    suspend fun onAccountDeleted() {
        val s = current ?: return
        signOut(s.key, remote = false)
        toasts.success("Your account was deleted.")
    }

    suspend fun abandonPending(key: String) {
        firebase.signOut(key)
        prefs.removeAccount(key)
        prefs.setActive(null)
        val other = prefs.accountsNow().firstOrNull { !it.needsReauth && firebase.user(it.key) != null }
        if (other != null) activate(other.key) else showSignedOut()
    }

    fun retry(key: String) { appScope.launch { activate(key) } }

    companion object {
        const val ACCOUNT_CACHE_KEY = "account:me"
    }
}
