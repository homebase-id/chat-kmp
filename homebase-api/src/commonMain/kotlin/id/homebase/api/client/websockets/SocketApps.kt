package id.homebase.api.client.websockets

import id.homebase.api.client.SharedSecretEncryptedPayload
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.crypto.AesCbc
import id.homebase.api.crypto.uuidOfDotNetBytes
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.crypto.ByteArrayUtil
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid

/** Another app a socket carries besides the one it opened with: its sign-in, and the drives it hears there. */
data class AddedSocketApp(val credentials: ApiCredentials, val drives: List<TargetDrive>)

@Serializable
internal data class AddAppTokensRequest(val apps: List<AddedAppOptions>)

@Serializable
internal data class AddedAppOptions(
    val token: String,
    val sharedSecretProof: SharedSecretEncryptedPayload,
    val drives: List<TargetDrive>,
    val excludeOwnWrites: Boolean = false,
)

/** One per app asked for, in its order: [error] null when it was added; [appId] null when its token was refused outright. */
@Serializable
data class AddedAppResult(val appId: Uuid? = null, val error: String? = null)

/** The server takes at most this many apps in one AddAppTokens. */
internal const val MAX_APPS_PER_ADD = 15

/** The id of a `ClientAuthenticationToken`: its first 16 bytes, a Guid in .NET's byte order. */
internal fun clientAuthenticationTokenId(token64: String): Uuid = uuidOfDotNetBytes(Base64.decode(token64).copyOfRange(0, 16))

/** That the client holds an added app's [appSecret]: the socket's own token id, as a lowercase Guid string, encrypted with it. */
internal suspend fun sharedSecretProof(socketTokenId: Uuid, appSecret: ByteArray): SharedSecretEncryptedPayload {
    val iv = ByteArrayUtil.getRndByteArray(16)
    return SharedSecretEncryptedPayload(Base64Bytes(iv), Base64Bytes(AesCbc.encrypt(socketTokenId.toString().encodeToByteArray(), appSecret, iv)))
}
