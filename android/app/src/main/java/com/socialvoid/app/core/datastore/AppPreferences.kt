package com.socialvoid.app.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.socialvoid.app.core.network.NetworkJson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "social_void")

/** An account saved on this device. `key` is the name of its isolated Firebase app instance. */
@Serializable
data class SavedAccount(
    val key: String,
    val userId: String? = null,
    val username: String? = null,
    val displayName: String? = null,
    val avatarUrl: String? = null,
    val email: String? = null,
    val needsReauth: Boolean = false,
    val theme: String = "system",
)

/** Small, non-sensitive device preferences. Tokens are kept by Firebase, never here. */
@Singleton
class AppPreferences @Inject constructor(@ApplicationContext private val context: Context) {
    private object Keys {
        val deviceId = stringPreferencesKey("device_id")
        val accounts = stringPreferencesKey("accounts")
        val active = stringPreferencesKey("active_account")
        val pendingUsername = stringPreferencesKey("pending_username")
        val fcmToken = stringPreferencesKey("fcm_token")
    }

    private val store get() = context.dataStore
    private val accountsSerializer = ListSerializer(SavedAccount.serializer())

    @Volatile private var cachedDeviceId: String? = null

    /** Stable random identifier for this installation (identifies the device session server-side). */
    fun deviceId(): String = cachedDeviceId ?: runBlocking {
        val existing = store.data.first()[Keys.deviceId]
        val id = existing ?: UUID.randomUUID().toString().also { new -> store.edit { it[Keys.deviceId] = new } }
        cachedDeviceId = id
        id
    }

    val accounts: Flow<List<SavedAccount>> = store.data.map { decode(it[Keys.accounts]) }
    val activeKey: Flow<String?> = store.data.map { it[Keys.active] }

    suspend fun accountsNow(): List<SavedAccount> = accounts.first()
    suspend fun activeKeyNow(): String? = activeKey.first()

    private fun decode(raw: String?): List<SavedAccount> =
        if (raw.isNullOrBlank()) emptyList() else try { NetworkJson.json.decodeFromString(accountsSerializer, raw) } catch (_: Exception) { emptyList() }

    suspend fun upsertAccount(account: SavedAccount) {
        store.edit { prefs ->
            val list = decode(prefs[Keys.accounts]).filterNot { it.key == account.key || (account.userId != null && it.userId == account.userId) }
            prefs[Keys.accounts] = NetworkJson.json.encodeToString(accountsSerializer, list + account)
        }
    }

    suspend fun updateAccount(key: String, transform: (SavedAccount) -> SavedAccount) {
        store.edit { prefs ->
            val list = decode(prefs[Keys.accounts]).map { if (it.key == key) transform(it) else it }
            prefs[Keys.accounts] = NetworkJson.json.encodeToString(accountsSerializer, list)
        }
    }

    suspend fun removeAccount(key: String) {
        store.edit { prefs ->
            val list = decode(prefs[Keys.accounts]).filterNot { it.key == key }
            prefs[Keys.accounts] = NetworkJson.json.encodeToString(accountsSerializer, list)
            if (prefs[Keys.active] == key) prefs.remove(Keys.active)
        }
    }

    suspend fun setActive(key: String?) {
        store.edit { if (key == null) it.remove(Keys.active) else it[Keys.active] = key }
    }

    suspend fun setPendingUsername(value: String?) {
        store.edit { if (value.isNullOrBlank()) it.remove(Keys.pendingUsername) else it[Keys.pendingUsername] = value }
    }

    suspend fun pendingUsername(): String? = store.data.first()[Keys.pendingUsername]

    suspend fun lastFcmToken(): String? = store.data.first()[Keys.fcmToken]
    suspend fun setLastFcmToken(token: String) { store.edit { it[Keys.fcmToken] = token } }
}
