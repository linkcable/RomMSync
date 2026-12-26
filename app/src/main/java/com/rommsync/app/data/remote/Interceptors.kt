package com.rommsync.app.data.remote

import com.rommsync.app.data.prefs.SecurePrefs
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Thrown when no server is configured yet; surfaces as a readable error instead of a crash. */
class NotConfiguredException : IOException("No RomM server is configured")

/**
 * Retrofit is built once with a placeholder base URL. This interceptor rewrites every request
 * onto the server currently saved in settings, so changing the URL never needs a rebuild.
 * Sub-path deployments (`https://example.com/romm/`) are preserved.
 */
@Singleton
class BaseUrlInterceptor @Inject constructor(private val prefs: SecurePrefs) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host != PLACEHOLDER_HOST) return chain.proceed(request) // absolute @Url
        val base = normalizeServerUrl(prefs.current.serverUrl).toHttpUrlOrNull()
            ?: throw NotConfiguredException()

        val newUrl = request.url.newBuilder()
            .scheme(base.scheme)
            .host(base.host)
            .port(base.port)
            .encodedPath(base.encodedPath.trimEnd('/') + request.url.encodedPath)
            .build()
        return chain.proceed(request.newBuilder().url(newUrl).build())
    }

    companion object {
        const val PLACEHOLDER_HOST = "romm.invalid"
        const val PLACEHOLDER_BASE = "http://$PLACEHOLDER_HOST/"

        /** Adds a scheme if missing and strips trailing slashes / a pasted `/api` suffix. */
        fun normalizeServerUrl(raw: String): String {
            var url = raw.trim()
            if (url.isEmpty()) return url
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                url = "https://$url"
            }
            url = url.trimEnd('/')
            if (url.endsWith("/api", ignoreCase = true)) url = url.dropLast(4)
            return url
        }
    }
}

/** Adds `Authorization: Bearer rmm_...` to requests aimed at the configured server only. */
@Singleton
class AuthInterceptor @Inject constructor(private val prefs: SecurePrefs) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val token = prefs.current.apiToken
        val serverHost = BaseUrlInterceptor.normalizeServerUrl(prefs.current.serverUrl)
            .toHttpUrlOrNull()?.host
        // Never leak the token to a third-party host (e.g. a cover-art CDN reached via @Url).
        if (token.isBlank() || request.url.host != serverHost) return chain.proceed(request)
        return chain.proceed(
            request.newBuilder()
                .header("Authorization", "Bearer $token")
                .build(),
        )
    }
}
