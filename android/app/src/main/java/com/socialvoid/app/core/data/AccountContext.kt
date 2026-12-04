package com.socialvoid.app.core.data

import com.socialvoid.app.core.database.AccountDatabase
import com.socialvoid.app.core.database.CacheEntry
import com.socialvoid.app.core.network.NetworkJson
import com.socialvoid.app.core.network.api.SocialVoidApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer

/** The API client and local database of exactly one account. */
class AccountContext(
    val key: String,
    val userId: String,
    val api: SocialVoidApi,
    val db: AccountDatabase,
) {
    suspend fun <T> readCache(key: String, serializer: KSerializer<T>, maxAgeMs: Long = Long.MAX_VALUE): T? = withContext(Dispatchers.IO) {
        val entry = db.cache().get(key) ?: return@withContext null
        if (System.currentTimeMillis() - entry.updatedAt > maxAgeMs) return@withContext null
        try { NetworkJson.json.decodeFromString(serializer, entry.json) } catch (_: Exception) { null }
    }

    suspend fun <T> writeCache(key: String, serializer: KSerializer<T>, value: T) = withContext(Dispatchers.IO) {
        db.cache().put(CacheEntry(key, NetworkJson.json.encodeToString(serializer, value)))
    }

    suspend fun cacheAge(key: String): Long? = withContext(Dispatchers.IO) {
        db.cache().get(key)?.let { System.currentTimeMillis() - it.updatedAt }
    }

    suspend fun dropCache(prefix: String) = withContext(Dispatchers.IO) { db.cache().deletePrefix(prefix) }
}

/** Value loaded from the network, or from the local cache when the network failed. */
data class Loaded<T>(val value: T, val fromCache: Boolean, val error: com.socialvoid.app.core.common.AppError? = null)
