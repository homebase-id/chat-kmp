package id.homebase.api.client.identity

import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.auth.CredentialsManager
import io.ktor.client.HttpClient
import io.ktor.client.request.get

/** The files of an identity's website, as any visitor gets them: asked without signing in. */
class PublicWebsiteReader(httpClient: HttpClient, credentialsManager: CredentialsManager) : OdinApiProviderBase(httpClient, credentialsManager) {
    /** Null when the website has no such file. */
    suspend fun text(url: String): String? =
        request({ httpClient.get(url) }, secret = null).takeIf { it.status != 404 }?.also { throwForFailure(it) }?.body
}
