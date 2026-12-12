package id.homebase.api.youauth

import id.homebase.api.serialization.Base64Bytes
import kotlinx.serialization.Serializable

/** Token response from the YouAuth token exchange endpoint. */
@Serializable
data class YouAuthTokenResponse(
        val base64SharedSecretCipher: Base64Bytes,
        val base64SharedSecretIv: Base64Bytes,
        val base64ClientAuthTokenCipher: Base64Bytes,
        val base64ClientAuthTokenIv: Base64Bytes,
        /** `seal` of the app's zero-knowledge key to the authorize request's public key; only when asked for. */
        val zkAppKey: Base64Bytes? = null,
        /** One entry per app named in `also_apps`, in the order asked; none from a server that doesn't know them. */
        val apps: List<YouAuthAppTokenResponse> = emptyList(),
)

/** An `also_apps` app's token, locked as the sign-in's own is, or [error] instead. */
@Serializable
data class YouAuthAppTokenResponse(
        val clientId: String,
        val base64SharedSecretCipher: Base64Bytes? = null,
        val base64SharedSecretIv: Base64Bytes? = null,
        val base64ClientAuthTokenCipher: Base64Bytes? = null,
        val base64ClientAuthTokenIv: Base64Bytes? = null,
        val zkAppKey: Base64Bytes? = null,
        /** A [YouAuthAppError]; null when the app has a token. */
        val error: String? = null,
)
