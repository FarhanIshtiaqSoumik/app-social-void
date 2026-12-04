package com.socialvoid.app.core.network.api

import com.socialvoid.app.core.network.*
import kotlinx.serialization.json.JsonObject
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.HTTP
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

/** Social Void REST API (`/api/v1`). Every call returns the standard envelope. */
interface SocialVoidApi {
    // ---- account
    @GET("users/me") suspend fun me(): ApiEnvelope<MeResponse>
    @GET("users/check-username") suspend fun checkUsername(@Query("username") username: String): ApiEnvelope<UsernameCheck>
    @POST("users/me/register") suspend fun register(@Body body: RegisterRequest): ApiEnvelope<MeResponse>
    @PATCH("users/me") suspend fun updateAccount(@Body body: UpdateAccountRequest): ApiEnvelope<Account>
    @POST("users/me/link-provider") suspend fun linkProvider(): ApiEnvelope<Account>
    @DELETE("users/me/link-provider/{id}") suspend fun unlinkProvider(@Path("id") id: String): ApiEnvelope<Account>
    @GET("users/me/sessions") suspend fun sessions(): ApiEnvelope<ItemsResponse<SessionInfo>>
    @DELETE("users/me/sessions/{id}") suspend fun revokeSession(@Path("id") id: String): ApiEnvelope<CountResponse>
    @POST("users/me/sessions/revoke-others") suspend fun revokeOtherSessions(): ApiEnvelope<CountResponse>
    @POST("users/me/delete-request") suspend fun deleteAccount(@Body body: DeleteAccountRequest): ApiEnvelope<JsonObject>
    @GET("users/me/export") suspend fun exportData(): ApiEnvelope<JsonObject>
    @GET("users/{id}/presence") suspend fun presence(@Path("id") userId: String): ApiEnvelope<Presence>
    @GET("settings") suspend fun settings(): ApiEnvelope<Settings>
    @PATCH("settings") suspend fun updateSettings(@Body body: JsonObject): ApiEnvelope<Settings>
    @PUT("devices/fcm-token") suspend fun registerFcmToken(@Body body: FcmTokenRequest): ApiEnvelope<JsonObject>
    @HTTP(method = "DELETE", path = "devices/fcm-token", hasBody = true) suspend fun unregisterFcmToken(@Body body: FcmTokenRemoval): ApiEnvelope<JsonObject>
    @GET("drafts/post") suspend fun postDraft(): ApiEnvelope<DraftBody?>
    @PUT("drafts/post") suspend fun savePostDraft(@Body body: DraftBody): ApiEnvelope<DraftBody>
    @DELETE("drafts/post") suspend fun deletePostDraft(): ApiEnvelope<JsonObject>

    // ---- profiles & follows
    @GET("profiles/{handle}") suspend fun profile(@Path("handle") handle: String): ApiEnvelope<Profile>
    @PATCH("profiles/me") suspend fun updateProfile(@Body body: UpdateProfileRequest): ApiEnvelope<Account>
    @PATCH("profiles/me") suspend fun updateProfileRaw(@Body body: JsonObject): ApiEnvelope<Account>
    @GET("profiles/{id}/posts") suspend fun profilePosts(@Path("id") userId: String, @Query("cursor") cursor: String? = null): ApiEnvelope<Page<Post>>
    @GET("profiles/{id}/followers") suspend fun followers(@Path("id") userId: String, @Query("cursor") cursor: String? = null): ApiEnvelope<Page<FollowListItem>>
    @GET("profiles/{id}/following") suspend fun following(@Path("id") userId: String, @Query("cursor") cursor: String? = null): ApiEnvelope<Page<FollowListItem>>
    @POST("profiles/{id}/follow") suspend fun follow(@Path("id") userId: String): ApiEnvelope<FollowStatus>
    @DELETE("profiles/{id}/follow") suspend fun unfollow(@Path("id") userId: String): ApiEnvelope<FollowStatus>
    @DELETE("profiles/me/followers/{id}") suspend fun removeFollower(@Path("id") userId: String): ApiEnvelope<JsonObject>
    @GET("profiles/me/follow-requests") suspend fun followRequests(@Query("cursor") cursor: String? = null): ApiEnvelope<Page<FollowRequestItem>>
    @POST("profiles/me/follow-requests/{id}/accept") suspend fun acceptFollowRequest(@Path("id") userId: String): ApiEnvelope<FollowStatus>
    @POST("profiles/me/follow-requests/{id}/reject") suspend fun rejectFollowRequest(@Path("id") userId: String): ApiEnvelope<FollowStatus>

    // ---- posts
    @GET("feed") suspend fun feed(@Query("scope") scope: String, @Query("cursor") cursor: String? = null): ApiEnvelope<Page<Post>>
    @POST("posts") suspend fun createPost(@Body body: CreatePostRequest, @Header("Idempotency-Key") idempotencyKey: String): ApiEnvelope<Post>
    @GET("posts/{id}") suspend fun post(@Path("id") id: String): ApiEnvelope<Post>
    @PATCH("posts/{id}") suspend fun updatePost(@Path("id") id: String, @Body body: UpdatePostRequest): ApiEnvelope<Post>
    @DELETE("posts/{id}") suspend fun deletePost(@Path("id") id: String): ApiEnvelope<JsonObject>
    @POST("posts/{id}/reactions") suspend fun reactToPost(@Path("id") id: String, @Body body: ReactionRequest): ApiEnvelope<ReactionState>
    @DELETE("posts/{id}/reactions") suspend fun unreactPost(@Path("id") id: String): ApiEnvelope<ReactionState>
    @GET("posts/{id}/reactions") suspend fun postReactions(@Path("id") id: String): ApiEnvelope<ItemsResponse<ReactionListItem>>
    @POST("posts/{id}/save") suspend fun savePost(@Path("id") id: String): ApiEnvelope<JsonObject>
    @DELETE("posts/{id}/save") suspend fun unsavePost(@Path("id") id: String): ApiEnvelope<JsonObject>
    @POST("posts/{id}/hide") suspend fun hidePost(@Path("id") id: String): ApiEnvelope<JsonObject>
    @POST("posts/{id}/share") suspend fun sharePost(@Path("id") id: String): ApiEnvelope<ShareResponse>
    @GET("saved") suspend fun saved(@Query("cursor") cursor: String? = null): ApiEnvelope<Page<Post>>
    @GET("hashtags/{tag}/posts") suspend fun hashtagPosts(@Path("tag") tag: String, @Query("cursor") cursor: String? = null): ApiEnvelope<Page<Post>>

    // ---- comments
    @GET("posts/{id}/comments") suspend fun comments(@Path("id") postId: String, @Query("cursor") cursor: String? = null): ApiEnvelope<CommentPage>
    @POST("posts/{id}/comments") suspend fun createComment(@Path("id") postId: String, @Body body: CommentRequest, @Header("Idempotency-Key") key: String): ApiEnvelope<Comment>
    @GET("comments/{id}/replies") suspend fun replies(@Path("id") commentId: String, @Query("cursor") cursor: String? = null): ApiEnvelope<CommentPage>
    @POST("comments/{id}/replies") suspend fun createReply(@Path("id") commentId: String, @Body body: CommentRequest, @Header("Idempotency-Key") key: String): ApiEnvelope<Comment>
    @PATCH("comments/{id}") suspend fun updateComment(@Path("id") id: String, @Body body: CommentRequest): ApiEnvelope<Comment>
    @DELETE("comments/{id}") suspend fun deleteComment(@Path("id") id: String): ApiEnvelope<JsonObject>
    @POST("comments/{id}/reactions") suspend fun reactToComment(@Path("id") id: String, @Body body: ReactionRequest): ApiEnvelope<ReactionState>
    @DELETE("comments/{id}/reactions") suspend fun unreactComment(@Path("id") id: String): ApiEnvelope<ReactionState>
    @POST("posts/{id}/pinned-comment") suspend fun pinComment(@Path("id") postId: String, @Body body: PinCommentRequest): ApiEnvelope<JsonObject>
    @DELETE("posts/{id}/pinned-comment") suspend fun unpinComment(@Path("id") postId: String): ApiEnvelope<JsonObject>

    // ---- blocks & reports
    @POST("blocks/{id}") suspend fun block(@Path("id") userId: String): ApiEnvelope<JsonObject>
    @DELETE("blocks/{id}") suspend fun unblock(@Path("id") userId: String): ApiEnvelope<JsonObject>
    @GET("blocks") suspend fun blocks(): ApiEnvelope<ItemsResponse<BlockedItem>>
    @POST("reports") suspend fun report(@Body body: ReportRequest): ApiEnvelope<JsonObject>
    @POST("messages/{id}/report") suspend fun reportMessage(@Path("id") messageId: String, @Body body: MessageReportRequest): ApiEnvelope<JsonObject>

    // ---- conversations & messages
    @GET("conversations") suspend fun conversations(@Query("cursor") cursor: String? = null, @Query("archived") archived: Boolean = false): ApiEnvelope<Page<Conversation>>
    @POST("conversations") suspend fun startConversation(@Body body: StartConversationRequest): ApiEnvelope<Conversation>
    @GET("conversations/{id}") suspend fun conversation(@Path("id") id: String): ApiEnvelope<Conversation>
    @GET("conversations/{id}/messages") suspend fun messages(
        @Path("id") id: String,
        @Query("before_sequence") beforeSequence: Long? = null,
        @Query("after_sequence") afterSequence: Long? = null,
        @Query("changed_since") changedSince: String? = null,
        @Query("limit") limit: Int? = null,
    ): ApiEnvelope<MessagePage>
    @POST("conversations/{id}/messages") suspend fun sendMessage(@Path("id") id: String, @Body body: SendMessageRequest): ApiEnvelope<Message>
    @PATCH("messages/{id}") suspend fun editMessage(@Path("id") id: String, @Body body: EditMessageRequest): ApiEnvelope<Message>
    @DELETE("messages/{id}") suspend fun deleteMessage(@Path("id") id: String): ApiEnvelope<Message>
    @POST("conversations/{id}/read") suspend fun markRead(@Path("id") id: String, @Body body: CursorRequest): ApiEnvelope<CursorResponse>
    @POST("conversations/{id}/delivered") suspend fun markDelivered(@Path("id") id: String, @Body body: CursorRequest): ApiEnvelope<CursorResponse>
    @POST("conversations/{id}/mute") suspend fun mute(@Path("id") id: String, @Body body: FlagRequest): ApiEnvelope<Conversation>
    @POST("conversations/{id}/archive") suspend fun archive(@Path("id") id: String, @Body body: FlagRequest): ApiEnvelope<Conversation>
    @POST("conversations/{id}/pin") suspend fun pin(@Path("id") id: String, @Body body: FlagRequest): ApiEnvelope<Conversation>
    @POST("conversations/{id}/clear") suspend fun clear(@Path("id") id: String): ApiEnvelope<JsonObject>

    // ---- media
    @POST("media/upload-intent") suspend fun uploadIntent(@Body body: UploadIntentRequest): ApiEnvelope<UploadIntent>
    @POST("media/{id}/complete") suspend fun completeUpload(@Path("id") id: String, @Body body: CompleteUploadRequest): ApiEnvelope<Media>
    @GET("media/{id}/download") suspend fun downloadLink(@Path("id") id: String): ApiEnvelope<DownloadLink>
    @DELETE("media/{id}") suspend fun deleteMedia(@Path("id") id: String): ApiEnvelope<JsonObject>
    @POST("media/resolve-gif") suspend fun resolveGif(@Body body: ResolveGifRequest): ApiEnvelope<ResolvedGif>

    // ---- search, trending, notifications
    @GET("search") suspend fun search(@Query("q") query: String, @Query("type") type: String = "all"): ApiEnvelope<SearchResults>
    @GET("trending") suspend fun trending(@Query("type") type: String): ApiEnvelope<TrendingResults>
    @GET("notifications") suspend fun notifications(@Query("cursor") cursor: String? = null): ApiEnvelope<NotificationPage>
    @POST("notifications/{id}/read") suspend fun markNotificationRead(@Path("id") id: String): ApiEnvelope<UnreadCount>
    @POST("notifications/read-all") suspend fun markAllNotificationsRead(): ApiEnvelope<UnreadCount>
}
