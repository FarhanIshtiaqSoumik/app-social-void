package com.socialvoid.app.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.socialvoid.app.core.common.AppError
import com.socialvoid.app.core.common.ErrorCode
import com.socialvoid.app.core.network.ApiFactory
import com.socialvoid.app.core.network.CompleteUploadRequest
import com.socialvoid.app.core.network.Media
import com.socialvoid.app.core.network.UploadIntentRequest
import com.socialvoid.app.core.network.apiCall
import com.socialvoid.app.core.network.api.SocialVoidApi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Client-side mirror of the server media policy (the server re-validates everything). */
object MediaPolicy {
    private const val MB = 1024L * 1024L
    val images = setOf("image/jpeg", "image/png", "image/webp")
    val videos = setOf("video/mp4", "video/webm", "video/quicktime", "video/3gpp")
    val files = setOf(
        "application/pdf", "text/plain", "application/zip", "application/json", "text/csv",
        "application/msword", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.ms-excel", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-powerpoint", "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "audio/mpeg", "audio/mp4", "audio/ogg", "image/jpeg", "image/png", "image/webp", "image/gif", "video/mp4",
    )

    fun maxBytes(purpose: String): Long = when (purpose) {
        "avatar" -> 5 * MB
        "banner" -> 10 * MB
        "post_image", "chat_image" -> 15 * MB
        "post_gif", "chat_gif" -> 10 * MB
        "post_video", "chat_video" -> 50 * MB
        "chat_file" -> 25 * MB
        else -> 2 * MB
    }

    fun allowed(purpose: String): Set<String> = when (purpose) {
        "avatar", "banner", "post_image", "chat_image", "thumbnail" -> images
        "post_gif", "chat_gif" -> setOf("image/gif")
        "post_video", "chat_video" -> videos
        "chat_file" -> files
        else -> emptySet()
    }

    /** Picks the upload purpose for a post or chat attachment from its MIME type. */
    fun purposeFor(mime: String, chat: Boolean): String {
        val prefix = if (chat) "chat_" else "post_"
        return when {
            mime == "image/gif" -> prefix + "gif"
            mime.startsWith("image/") -> prefix + "image"
            mime.startsWith("video/") -> prefix + "video"
            else -> if (chat) "chat_file" else "post_image"
        }
    }
}

data class LocalFileInfo(val mime: String, val size: Long, val name: String?)

/**
 * Upload lifecycle (PRD §12.1): validate locally → request an upload intent → stream the bytes to
 * the short-lived signed URL → ask the server to verify and complete. Progress is reported 0..1.
 */
@Singleton
class MediaUploader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val apiFactory: ApiFactory,
) {
    private val resolver get() = context.contentResolver

    fun describe(uri: Uri): LocalFileInfo {
        var size = -1L
        var name: String? = null
        if (uri.scheme == "file") {
            val f = File(requireNotNull(uri.path))
            size = f.length(); name = f.name
        } else {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE, OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    if (ni >= 0) name = c.getString(ni)
                }
            }
        }
        val mime = resolver.getType(uri)
            ?: name?.substringAfterLast('.', "")?.lowercase()?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
            ?: "application/octet-stream"
        return LocalFileInfo(mime.lowercase(), size, name)
    }

    /** Copies a picked item into app storage so a queued (offline) upload survives restarts. */
    suspend fun persistLocally(uri: Uri): Uri = withContext(Dispatchers.IO) {
        val info = describe(uri)
        val dir = File(context.filesDir, "pending-uploads").apply { mkdirs() }
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(info.mime) ?: "bin"
        val out = File(dir, "${UUID.randomUUID()}.$ext")
        resolver.openInputStream(uri)?.use { input -> FileOutputStream(out).use { input.copyTo(it) } }
            ?: throw AppError.of(ErrorCode.UPLOAD_FAILED, "The file could not be read.")
        Uri.fromFile(out)
    }

    fun deleteLocalCopy(uri: Uri) {
        if (uri.scheme == "file" && uri.path?.contains("pending-uploads") == true) File(uri.path!!).delete()
    }

    suspend fun upload(api: SocialVoidApi, uri: Uri, purpose: String, onProgress: (Float) -> Unit = {}): Media = withContext(Dispatchers.IO) {
        var source = uri
        var info = describe(uri)
        val allowed = MediaPolicy.allowed(purpose)
        // Convert unsupported still images (e.g. HEIC) and oversized images to JPEG.
        if (purpose in setOf("avatar", "banner", "post_image", "chat_image") &&
            (info.mime !in allowed || info.size > MediaPolicy.maxBytes(purpose))
        ) {
            source = reencodeJpeg(uri, maxDimension = if (purpose == "avatar") 1080 else 2560)
            info = describe(source).copy(mime = "image/jpeg", name = info.name?.substringBeforeLast('.')?.plus(".jpg"))
        }
        if (info.mime !in allowed) throw AppError.of(ErrorCode.MEDIA_UNSUPPORTED, "This file type isn't supported here.")
        if (info.size <= 0) throw AppError.of(ErrorCode.UPLOAD_FAILED, "The file is empty or unreadable.")
        if (info.size > MediaPolicy.maxBytes(purpose)) {
            throw AppError.of(ErrorCode.MEDIA_TOO_LARGE, "This file is too large. The limit is ${MediaPolicy.maxBytes(purpose) / (1024 * 1024)} MB.")
        }
        val (width, height) = dimensions(source, info.mime)
        val duration = if (info.mime.startsWith("video/")) durationMs(source) else null

        val intent = apiCall {
            api.uploadIntent(UploadIntentRequest(purpose, info.mime, info.size, info.name, width, height, duration))
        }
        val body = ProgressBody(info.mime.toMediaType(), info.size, source, onProgress)
        val request = Request.Builder().url(intent.uploadUrl).put(body).apply {
            intent.headers.forEach { (k, v) -> header(k, v) }
        }.build()
        apiFactory.transferClient.newCall(request).execute().use { res ->
            if (!res.isSuccessful) {
                val code = when (res.code) { 413 -> ErrorCode.MEDIA_TOO_LARGE; 415 -> ErrorCode.MEDIA_UNSUPPORTED; else -> ErrorCode.UPLOAD_FAILED }
                throw AppError(code, AppError.defaultMessage(code), retryable = res.code >= 500 || res.code == 403, httpStatus = res.code)
            }
        }
        val media = apiCall { api.completeUpload(intent.mediaId, CompleteUploadRequest(width, height, duration)) }
        if (source != uri) deleteLocalCopy(source)
        onProgress(1f)
        media
    }

    private fun dimensions(uri: Uri, mime: String): Pair<Int?, Int?> = try {
        if (mime.startsWith("image/")) {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            (opts.outWidth.takeIf { it > 0 }) to (opts.outHeight.takeIf { it > 0 })
        } else if (mime.startsWith("video/")) {
            withRetriever(uri) { r ->
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() to
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            }
        } else null to null
    } catch (_: Exception) { null to null }

    private fun durationMs(uri: Uri): Long? = try {
        withRetriever(uri) { it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() }
    } catch (_: Exception) { null }

    private fun <T> withRetriever(uri: Uri, block: (MediaMetadataRetriever) -> T): T {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            return block(r)
        } finally {
            r.release()
        }
    }

    private fun reencodeJpeg(uri: Uri, maxDimension: Int): Uri {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxDimension || bounds.outHeight / (sample * 2) >= maxDimension) sample *= 2
        val bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw AppError.of(ErrorCode.MEDIA_UNSUPPORTED, "This image couldn't be read.")
        val scale = minOf(1f, maxDimension.toFloat() / maxOf(bitmap.width, bitmap.height))
        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true) else bitmap
        return saveJpeg(scaled)
    }

    /** Saves a bitmap (e.g. a cropped avatar) as a JPEG in the cache directory. */
    fun saveJpeg(bitmap: Bitmap, quality: Int = 88): Uri {
        val dir = File(context.cacheDir, "processed").apply { mkdirs() }
        val out = File(dir, "${UUID.randomUUID()}.jpg")
        FileOutputStream(out).use { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        return Uri.fromFile(out)
    }

    private inner class ProgressBody(
        private val type: MediaType,
        private val length: Long,
        private val uri: Uri,
        private val onProgress: (Float) -> Unit,
    ) : RequestBody() {
        override fun contentType() = type
        override fun contentLength() = length
        override fun writeTo(sink: BufferedSink) {
            val input = resolver.openInputStream(uri) ?: throw java.io.IOException("Cannot open file")
            input.source().use { src ->
                var total = 0L
                val buffer = okio.Buffer()
                while (true) {
                    val read = src.read(buffer, 64 * 1024L)
                    if (read == -1L) break
                    sink.write(buffer, read)
                    total += read
                    onProgress((total.toFloat() / length).coerceIn(0f, 0.99f))
                }
            }
        }
    }
}
