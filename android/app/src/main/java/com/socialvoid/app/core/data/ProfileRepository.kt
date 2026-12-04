package com.socialvoid.app.core.data

import com.socialvoid.app.core.common.toAppError
import com.socialvoid.app.core.network.*
import kotlinx.serialization.json.jsonObject

class ProfileRepository(private val ctx: AccountContext) {
    private val api get() = ctx.api

    suspend fun profile(handle: String): Loaded<Profile> {
        val key = "profile:${handle.lowercase()}"
        return try {
            val p = apiCall { api.profile(handle) }
            ctx.writeCache(key, Profile.serializer(), p)
            Loaded(p, false)
        } catch (e: Throwable) {
            val err = e.toAppError()
            val cached = ctx.readCache(key, Profile.serializer())
            if (cached != null && err.retryable) Loaded(cached, true, err) else throw err
        }
    }

    suspend fun followers(userId: String, cursor: String?) = apiCall { api.followers(userId, cursor) }
    suspend fun following(userId: String, cursor: String?) = apiCall { api.following(userId, cursor) }
    suspend fun follow(userId: String) = apiCall { api.follow(userId) }.status
    suspend fun unfollow(userId: String) = apiCall { api.unfollow(userId) }.status
    suspend fun removeFollower(userId: String) { apiCall { api.removeFollower(userId) } }
    suspend fun followRequests(cursor: String?) = apiCall { api.followRequests(cursor) }
    suspend fun accept(followId: String) { apiCall { api.acceptFollowRequest(followId) } }
    suspend fun reject(followId: String) { apiCall { api.rejectFollowRequest(followId) } }
    suspend fun block(userId: String) { apiCall { api.block(userId) }; ctx.dropCache("feed:") }
    suspend fun unblock(userId: String) { apiCall { api.unblock(userId) } }
    suspend fun blocked() = apiCall { api.blocks() }.items
    suspend fun report(userId: String, reason: String, details: String) { apiCall { api.report(ReportRequest("user", userId, reason, details)) } }
    suspend fun updateProfile(request: UpdateProfileRequest): Account = apiCall { api.updateProfile(request) }
    suspend fun rawUpdateProfile(patch: kotlinx.serialization.json.JsonObject): Account = apiCall { api.updateProfileRaw(patch) }
    suspend fun presence(userId: String) = apiCall { api.presence(userId) }
}

/**
 * PATCH /profiles/me with explicit nulls for removed avatar/banner. The regular DTO omits nulls,
 * so removal is sent as a raw JSON patch.
 */
suspend fun ProfileRepository.updateProfileWithRemovals(request: UpdateProfileRequest, removeAvatar: Boolean, removeBanner: Boolean): Account {
    if (!removeAvatar && !removeBanner) return updateProfile(request)
    val base = NetworkJson.json.encodeToJsonElement(UpdateProfileRequest.serializer(), request).jsonObject
    val patched = kotlinx.serialization.json.JsonObject(
        base + buildMap {
            if (removeAvatar) put("avatar_media_id", kotlinx.serialization.json.JsonNull)
            if (removeBanner) put("banner_media_id", kotlinx.serialization.json.JsonNull)
        },
    )
    return rawUpdateProfile(patched)
}
