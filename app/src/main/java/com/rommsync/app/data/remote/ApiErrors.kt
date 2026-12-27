package com.rommsync.app.data.remote

import retrofit2.HttpException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Raised for non-2xx responses from manual `Response<T>` calls. */
class ApiException(val code: Int, message: String) : IOException(message)

fun <T> retrofit2.Response<T>.bodyOrThrow(what: String): T {
    if (isSuccessful) return body() ?: throw ApiException(code(), "$what: empty response")
    val detail = errorBody()?.use { runCatching { it.string().take(300) }.getOrNull() }.orEmpty()
    throw ApiException(code(), "$what failed (HTTP ${code()}) $detail".trim())
}

/** True when retrying later (network blip, server restart) has a reasonable chance to succeed. */
fun Throwable.isTransient(): Boolean = when (this) {
    is ApiException -> code == 408 || code == 429 || code >= 500
    is HttpException -> code() == 408 || code() == 429 || code() >= 500
    is NotConfiguredException -> false
    is SSLException -> false
    is FileNotFoundException -> false // a local file that can't be opened or created
    is IOException -> true
    else -> false
}

/** Plain-English explanation for the Activity log and error banners. */
fun Throwable.humanMessage(): String = when (this) {
    is NotConfiguredException -> "No RomM server is set up yet. Add one in Settings."
    is UnknownHostException -> "Can't find the server. Check the URL, or make sure Tailscale/VPN is connected."
    is ConnectException -> "The server refused the connection. Is RomM running and the port correct?"
    is SocketTimeoutException, is InterruptedIOException -> "The server took too long to respond. The transfer will retry."
    is SSLException -> "Secure connection failed. The certificate may be self-signed or expired."
    is ApiException -> when (code) {
        401 -> "The API token was rejected. Generate a new Client API Token in RomM."
        403 -> "The API token lacks permission for this action (check its scopes in RomM)."
        404 -> "The server doesn't have this item (or this RomM version lacks the endpoint)."
        409 -> "The server copy changed since the last sync."
        413 -> "The server or reverse proxy rejected the file as too large (raise client_max_body_size)."
        in 500..599 -> "RomM hit an internal error (HTTP $code). It will be retried."
        else -> message ?: "Request failed (HTTP $code)"
    }
    is HttpException -> ApiException(code(), message()).humanMessage()
    is FileNotFoundException -> "Can't open or create a file on this device: $message"
    is IOException -> "Network error: ${message ?: "connection lost"}. It will be retried."
    else -> message ?: this::class.java.simpleName
}
