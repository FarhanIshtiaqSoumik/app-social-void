package com.socialvoid.app.core.data

import com.socialvoid.app.core.media.MediaUploader

/** All repositories of one account. Created per session so accounts never share state. */
class Repositories(val ctx: AccountContext, uploader: MediaUploader) {
    val posts = PostRepository(ctx, uploader)
    val profiles = ProfileRepository(ctx)
    val account = AccountRepository(ctx)
    val chat = ChatRepository(ctx, uploader)
    val discovery = DiscoveryRepository(ctx)
    val pending = PendingActions(ctx, this)
}
