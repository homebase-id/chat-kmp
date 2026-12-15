package id.homebase.api.youauth

import co.touchlab.kermit.Logger
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.AesCbc
import id.homebase.api.crypto.EccKeyPair
import id.homebase.api.crypto.EccKeySize
import id.homebase.api.crypto.HashUtil
import id.homebase.api.crypto.ZkSeal
import id.homebase.api.crypto.decryptPrivateKey
import id.homebase.api.crypto.generateEccKeyPair
import id.homebase.api.crypto.performEcdhKeyAgreement
import id.homebase.api.crypto.publicKeyFromJwkBase64Url
import id.homebase.api.crypto.publicKeyToJwkBase64Url
import id.homebase.api.device.deviceDisplayName
import id.homebase.api.serialization.Base64Bytes
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlin.io.encoding.Base64

data class AuthResult(
    val clientAuthToken: String,
    val sharedSecret: String,
    val identity: OdinId,
    val zkAppKey: ByteArray? = null,
    val apps: List<AppAuthResult> = emptyList(),
)

/** One `also_apps` app's sign-in, or the [error] (a [YouAuthAppError]) it got instead. */
data class AppAuthResult(val clientId: String, val signIn: AppSignIn? = null, val error: String? = null)

class YouAuthProvider(
    private val httpClient: HttpClient,
    private val identity: OdinId
) {

    private val baseApiUrl: String = identity.domainName.toHttpsBaseUrl()

    companion object {
        private const val TAG = "YouAuthProvider"
    }

    suspend fun hasValidToken(): Boolean? =
        try {
            val response = httpClient.get("$baseApiUrl/api/apps/v1/auth/verifytoken")
            when (response.status.value) {
                200 -> true
                401, 403 -> false
                else -> null
            }
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Token verification failed" }
            null
        }

    suspend fun getRegistrationParams(
        returnUrl: String,
        appName: String,
        appId: String,
        appSlug: String? = null,
        drives: List<TargetDriveAccessRequest> = emptyList(),
        publicKey: EccKeyPair,
        password: SecureByteArray,
        host: String? = null,
        clientFriendlyName: String? = null,
        state: String? = null,
        permissions: List<Int>? = null,
        circlePermissions: List<Int>? = null,
        circleDrives: List<TargetDriveAccessRequest>? = null,
        circles: List<String>? = null
    ): YouAuthorizationParams {

        val permissionRequest =
            AppAuthorizationParams.create(
                appName = appName,
                appId = appId,
                appSlug = appSlug,
                friendlyName = clientFriendlyName ?: deviceDisplayName(),
                drives = drives,
                circleDrives = circleDrives,
                circles = circles,
                permissions = permissions,
                circlePermissions = circlePermissions,
                returnUrl = returnUrl,
                origin = host
            )

        // Signs in by slug when it has one, as YouAuthFlowManager.authorize does (odin-core #1933)
        return YouAuthorizationParams(
            clientId = appSlug ?: appId,
            clientType = ClientType.app,
            clientInfo = clientFriendlyName ?: deviceDisplayName(),
            publicKey = publicKeyToJwkBase64Url(publicKey.publicKey),
            permissionRequest = permissionRequest.toJson(),
            state = state ?: "",
            redirectUri = returnUrl
        )
    }

    suspend fun exchangeDigestForToken(
        base64ExchangedSecretDigest: String
    ): YouAuthTokenResponse {

        val tokenUrl = "$baseApiUrl/api/v2/youauth/token"
        val response =
            httpClient.post(tokenUrl) {
                contentType(ContentType.Application.Json)
                setBody(mapOf("secret_digest" to base64ExchangedSecretDigest))
            }
        Logger.d(tag = TAG) { "Token exchange: $tokenUrl -> ${response.status.value}" }

        if (response.status.value != 200) {
            error("Token exchange failed: ${response.status.value}")
        }

        return response.body()
    }

    suspend fun finalizeAuthentication(
        identity: OdinId,
        keyPair: EccKeyPair,
        password: SecureByteArray,
        publicKey: String,
        salt: String
    ): AuthResult {

        val remotePublicKey = publicKeyFromJwkBase64Url(publicKey)
        val saltBytes = Base64.decode(salt)

        val exchangedSecret =
            performEcdhKeyAgreement(keyPair, password, remotePublicKey, saltBytes)

        val digest =
            HashUtil.sha256(exchangedSecret.unsafeBytes)

        val token =
            exchangeDigestForToken(Base64.encode(digest))

        return openToken(
            identity, exchangedSecret,
            token.base64SharedSecretCipher, token.base64SharedSecretIv, token.base64ClientAuthTokenCipher, token.base64ClientAuthTokenIv,
            zkAppKey = token.zkAppKey?.let { openZkAppKey(it.bytes, keyPair, password) },
        ).copy(apps = token.apps.map { openAppToken(it, identity, exchangedSecret, keyPair, password) })
    }

    private suspend fun openToken(
        identity: OdinId,
        exchangedSecret: SecureByteArray,
        sharedSecretCipher: Base64Bytes,
        sharedSecretIv: Base64Bytes,
        tokenCipher: Base64Bytes,
        tokenIv: Base64Bytes,
        zkAppKey: ByteArray?,
    ) = AuthResult(
        clientAuthToken = Base64.encode(AesCbc.decrypt(tokenCipher.bytes, exchangedSecret.unsafeBytes, tokenIv.bytes)),
        sharedSecret = Base64.encode(AesCbc.decrypt(sharedSecretCipher.bytes, exchangedSecret.unsafeBytes, sharedSecretIv.bytes)),
        identity = identity,
        zkAppKey = zkAppKey,
    )

    // One app's failure stays its own: the sign-in and every other app go on.
    private suspend fun openAppToken(
        app: YouAuthAppTokenResponse,
        identity: OdinId,
        exchangedSecret: SecureByteArray,
        keyPair: EccKeyPair,
        password: SecureByteArray,
    ): AppAuthResult {
        app.error?.let { return AppAuthResult(app.clientId, error = it) }
        return try {
            val zkAppKey = app.zkAppKey?.let { openZkAppKey(it.bytes, keyPair, password) }
                ?: return AppAuthResult(app.clientId, error = YouAuthAppError.ZK_APP_KEY_MISSING)
            val token = openToken(
                identity, exchangedSecret,
                app.base64SharedSecretCipher!!, app.base64SharedSecretIv!!, app.base64ClientAuthTokenCipher!!, app.base64ClientAuthTokenIv!!,
                zkAppKey,
            )
            AppAuthResult(app.clientId, AppSignIn(token.clientAuthToken, token.sharedSecret, Base64.encode(zkAppKey)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "${app.clientId}'s token didn't open" }
            AppAuthResult(app.clientId, error = YouAuthAppError.SERVER_ERROR)
        }
    }

    // A key that doesn't open leaves the sign-in working and the zero-knowledge drives locked.
    private suspend fun openZkAppKey(sealed: ByteArray, keyPair: EccKeyPair, password: SecureByteArray): ByteArray? =
        try {
            ZkSeal.open(sealed, decryptPrivateKey(keyPair.privateKey, password))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "The zero-knowledge app key didn't open" }
            null
        }

    suspend fun logout(): Boolean =
        try {

            httpClient.post("$baseApiUrl/api/apps/v1/auth/logout")
            true
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Logout failed" }
            false
        }

    suspend fun preAuth(): Boolean =
        try {
            httpClient.post("$baseApiUrl/api/apps/v1/notify/preauth")
            true
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "PreAuth failed" }
            false
        }

    suspend fun generateKeyPair(password: SecureByteArray): EccKeyPair =
        generateEccKeyPair(password, EccKeySize.P384, 1)
}

private fun String.toHttpsBaseUrl(): String {
    val trimmed = trim()
    return when {
        trimmed.startsWith("https://") -> trimmed
        trimmed.startsWith("http://") ->
            "https://${trimmed.removePrefix("http://")}"
        else -> "https://$trimmed"
    }
}
