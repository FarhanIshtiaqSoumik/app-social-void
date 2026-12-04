package com.socialvoid.app.core.network

import android.os.Build
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import com.socialvoid.app.core.config.AppConfig
import com.socialvoid.app.core.network.api.SocialVoidApi
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Supplies Firebase ID tokens for one specific account. */
fun interface TokenSource {
    /** Blocking call — only used from OkHttp's background threads. */
    fun token(forceRefresh: Boolean): String?
}

/** Adds the device/app headers the backend requires on every request. Never logs tokens. */
class DeviceHeadersInterceptor(private val deviceId: () -> String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request().newBuilder()
            .header("X-Device-Id", deviceId())
            .header("X-Device-Name", "${Build.MANUFACTURER} ${Build.MODEL}".take(100))
            .header("X-App-Version", AppConfig.versionName)
            .header("Accept", "application/json")
            .build()
        return chain.proceed(request)
    }
}

/**
 * Attaches the bearer token of the account this client belongs to. On a 401 it refreshes the token
 * once and retries — Firebase tokens expire hourly.
 */
class AuthInterceptor(private val tokens: TokenSource) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val token = tokens.token(false)
        val first = chain.proceed(chain.request().withToken(token))
        if (first.code != 401 || token == null) return first
        val fresh = tokens.token(true) ?: return first
        if (fresh == token) return first
        first.close()
        return chain.proceed(chain.request().withToken(fresh))
    }

    private fun okhttp3.Request.withToken(token: String?) =
        if (token == null) this else newBuilder().header("Authorization", "Bearer $token").build()
}

@Singleton
class ApiFactory @Inject constructor() {
    /** Shared connection pool and dispatcher for every account. */
    val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        // The free database may need several seconds to wake up — allow for it.
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** Unauthenticated client for signed upload/download URLs. */
    val transferClient: OkHttpClient = baseClient.newBuilder()
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(300, TimeUnit.SECONDS)
        .build()

    fun authenticatedClient(deviceId: () -> String, tokens: TokenSource): OkHttpClient =
        baseClient.newBuilder()
            .addInterceptor(DeviceHeadersInterceptor(deviceId))
            .addInterceptor(AuthInterceptor(tokens))
            .build()

    fun create(client: OkHttpClient): SocialVoidApi =
        Retrofit.Builder()
            .baseUrl(AppConfig.apiRoot)
            .client(client)
            .addConverterFactory(NetworkJson.json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(SocialVoidApi::class.java)
}
