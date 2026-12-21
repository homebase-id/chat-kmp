package id.homebase.api.client

import co.touchlab.kermit.Logger
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import io.ktor.http.HttpHeaders
import id.homebase.api.serialization.OdinSystemSerializer
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json

/**
 * Emits one Kermit Info line per outbound request and one per response with its
 * duration (host + path only — the query string is omitted because it can carry tokens/IDs). The installed
 * `CrashlyticsLogWriter` mirrors Info logs as Crashlytics breadcrumbs, so the
 * last few HTTP requests appear in the "Logs" section of any crash report. This
 * is the attribution we lacked for the `UnknownHostException` crash: a suspended
 * network call's stack has no app frames, so without this breadcrumb the report
 * could not say which endpoint/host was in flight.
 */
internal val HttpBreadcrumbPlugin = createClientPlugin("HttpBreadcrumb") {
    onRequest { request, _ ->
        Logger.i(tag = "HttpIO") {
            "→ ${request.method.value} ${request.url.host}${request.url.encodedPathSegments.joinToString("/")}"
        }
    }
    onResponse { response ->
        val url = response.call.request.url
        Logger.i(tag = "HttpIO") {
            "← ${response.status.value} ${response.call.request.method.value} ${url.host}${url.encodedPath} " +
                "${response.responseTime.timestamp - response.requestTime.timestamp}ms"
        }
    }
}

internal fun HttpClientConfig<*>.homebaseDefaults() {
    install(HttpBreadcrumbPlugin)

    install(ContentNegotiation) {
        json(OdinSystemSerializer.json)
    }

    install(ContentEncoding) {
        gzip(quality = 1.0f)
        deflate(quality = 0.9f)
    }

    install(HttpTimeout) {
        requestTimeoutMillis = 5 * 60_000   // 5 minutes
        connectTimeoutMillis = 30_000        // 30 seconds
        socketTimeoutMillis = 5 * 60_000     // 5 minutes
    }
}

/** Every 403 on an app token's call goes on [eventBus], tagged with that token. */
fun HttpClientConfig<*>.reportPermissionRefusals(eventBus: EventBus) = install(
    createClientPlugin("PermissionRefusals") {
        onResponse { response ->
            val request = response.call.request
            // The grant check's own refusal must not start another check.
            if (response.status.value != 403 || request.url.encodedPath.endsWith("/auth/context")) return@onResponse
            val token = request.headers[HttpHeaders.Authorization]?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ") ?: return@onResponse
            eventBus.tryEmit(BackendEvent.PermissionRefused(token))
        }
    },
)

object HttpClientProvider {
    fun create(eventBus: EventBus? = null): HttpClient = createPlatformHttpClient {
        homebaseDefaults()
        eventBus?.let { reportPermissionRefusals(it) }
    }
}
