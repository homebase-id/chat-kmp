package id.homebase.core.updater

import co.touchlab.kermit.Logger
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/** The oldest build each platform may still run, from app-updates/minimum-builds.json on main. */
class MinimumBuilds(private val httpClient: HttpClient) {
    /** Null when there is none for [platform] or it can't be read, which never blocks anyone. */
    suspend fun minimumFor(platform: String): Int? = try {
        withTimeoutOrNull(TIMEOUT) {
            val response = httpClient.get(URL)
            if (response.status.isSuccess()) parseMinimumBuilds(response.bodyAsText())[platform] else null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(tag = "MinimumBuilds", throwable = e) { "could not read the minimum builds" }
        null
    }

    internal companion object {
        // Installed apps ask here for as long as they're used: never move the file.
        const val URL = "https://raw.githubusercontent.com/homebase-id/chat-kmp/main/app-updates/minimum-builds.json"
        private val TIMEOUT = 10.seconds
    }
}

internal fun parseMinimumBuilds(json: String): Map<String, Int> = Json.decodeFromString(json)
