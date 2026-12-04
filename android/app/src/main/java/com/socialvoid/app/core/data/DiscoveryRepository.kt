package com.socialvoid.app.core.data

import com.socialvoid.app.core.network.*

class DiscoveryRepository(private val ctx: AccountContext) {
    private val api get() = ctx.api

    suspend fun search(query: String, type: String) = apiCall { api.search(query, type) }

    /** Trending results are cached briefly (PRD §19.3) to save requests. */
    suspend fun trending(type: String, force: Boolean = false): TrendingResults {
        val key = "trending:$type"
        if (!force) ctx.readCache(key, TrendingResults.serializer(), maxAgeMs = 5 * 60_000)?.let { return it }
        return try {
            apiCall { api.trending(type) }.also { ctx.writeCache(key, TrendingResults.serializer(), it) }
        } catch (e: Throwable) {
            ctx.readCache(key, TrendingResults.serializer()) ?: throw e
        }
    }

    suspend fun notifications(cursor: String?): Loaded<NotificationPage> {
        return try {
            val page = apiCall { api.notifications(cursor) }
            if (cursor == null) ctx.writeCache("notifications", NotificationPage.serializer(), page)
            Loaded(page, false)
        } catch (e: Throwable) {
            val cached = if (cursor == null) ctx.readCache("notifications", NotificationPage.serializer()) else null
            if (cached != null) Loaded(cached, true, e as? com.socialvoid.app.core.common.AppError) else throw e
        }
    }

    suspend fun markNotificationRead(id: String) = apiCall { api.markNotificationRead(id) }.unreadCount
    suspend fun markAllNotificationsRead() = apiCall { api.markAllNotificationsRead() }.unreadCount
    suspend fun resolveGif(url: String, context: String) = apiCall { api.resolveGif(ResolveGifRequest(url, context)) }
    suspend fun downloadLink(mediaId: String) = apiCall { api.downloadLink(mediaId) }
}
