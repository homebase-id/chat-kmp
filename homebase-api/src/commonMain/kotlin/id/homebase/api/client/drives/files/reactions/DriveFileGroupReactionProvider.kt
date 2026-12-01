package id.homebase.api.client.drives.files.reactions


import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.files.ValidationUtil
import id.homebase.api.client.websockets.InternalDriveFileId
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import io.ktor.client.HttpClient
import kotlinx.serialization.Serializable
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.uuid.Uuid

// ==================== REQUEST / RESPONSE MODELS ====================

@Serializable
data class ReactionTransitOptions(
    val recipients: List<OdinId>
)

@Serializable
data class AddGroupReactionRequest(
    val reaction: String,
    val transitOptions: ReactionTransitOptions
)


@Serializable
data class DeleteGroupReactionRequest(
    val reaction: String,
    val transitOptions: ReactionTransitOptions
)

@Serializable
data class PeerReactionRequest(val reaction: String)

@Serializable
data class PeerReactionsByIdentityRequest(val identity: OdinId)

@Serializable
data class PeerReactionsRequest(val cursor: Int? = null, val maxRecords: Int)

@Serializable
data class PeerReaction(val odinId: OdinId, val reactionContent: String, val created: Long)

@Serializable
data class PeerReactionsResponse(val reactions: List<PeerReaction> = emptyList(), val cursor: Int? = null)

@Serializable
data class GroupReactionItem(
    val reactionContent: String,
    val odinId: OdinId,
    val fileId: InternalDriveFileId,
    val created: Long
)

@Serializable
data class GetGroupReactionsResponse(
    val reactions: List<GroupReactionItem>,
    val cursor: Int? = null
)

@Serializable
data class GroupReactionCount(
    val reactionContent: String,
    val count: Int
)

@Serializable
data class GetGroupReactionCountsResponse(
    val reactions: List<GroupReactionCount>,
    val total: Int
)

// ==================== PROVIDER ====================

@OptIn(ExperimentalEncodingApi::class)
class DriveFileGroupReactionProvider(
    httpClient: HttpClient,
    credentialsManager: CredentialsManager
) : OdinApiProviderBase(httpClient, credentialsManager) {

    companion object {
        private const val TAG = "DriveFileGroupReactionProvider"
    }

    // -------------------- ADD --------------------

    suspend fun addReaction(
        driveId: Uuid,
        fileId: Uuid,
        reaction: String,
        recipients: List<OdinId>,
        fileSystemType: FileSystemType? = null,
    ) {
        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")
        require(reaction.isNotBlank())

        val creds = requireCreds()
        val endpoint = "/drives/$driveId/files/$fileId/group-reactions" + fileSystemQuery(fileSystemType)

        // "{\"emoji\":\"\uD83D\uDE2E\"}"
        val response = encryptedPostJson(
            url = apiUrl(creds.domain, endpoint),
            token = creds.accessToken,
            jsonBody = OdinSystemSerializer.serialize(
                AddGroupReactionRequest(
                    reaction = reaction,
                    transitOptions = ReactionTransitOptions(
                        recipients = recipients
                    )
                )
            ),
            secret = creds.secret
        )

        throwForFailure(response)
    }

    // -------------------- DELETE --------------------

    suspend fun deleteReaction(
        driveId: Uuid,
        fileId: Uuid,
        reaction: String,
        recipients: List<OdinId>,
        fileSystemType: FileSystemType? = null,
    ) {
        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")
        require(reaction.isNotBlank())

        val creds = requireCreds()
        val endpoint = "/drives/$driveId/files/$fileId/group-reactions" + fileSystemQuery(fileSystemType)

        val response = encryptedDelete(
            url = apiUrl(creds.domain, endpoint),
            token = creds.accessToken,
            jsonBody = OdinSystemSerializer.serialize(
                DeleteGroupReactionRequest(
                    reaction = reaction,
                    transitOptions = ReactionTransitOptions(
                        recipients = recipients
                    )
                )
            ),
            secret = creds.secret
        )

        throwForFailure(response)
    }

    suspend fun toggleReaction(
        driveId: Uuid,
        fileId: Uuid,
        reaction: String,
        recipients: List<OdinId>
    ): ToggleReactionResult {

        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")

        val creds = requireCreds()
        val endpoint = "/drives/$driveId/files/$fileId/group-reactions/toggle"

        val response = encryptedPostJson(
            url = apiUrl(creds.domain, endpoint),
            token = creds.accessToken,
            jsonBody = OdinSystemSerializer.serialize(
                ToggleReactionRequest(
                    reaction = reaction,
                    transitOptions = ReactionTransitOptions(
                        recipients = recipients
                    )
                )
            ),
            secret = creds.secret
        )

        throwForFailure(response)
        return deserialize(response.body)
    }

    // -------------------- LIST --------------------

    suspend fun listReactions(
        driveId: Uuid,
        fileId: Uuid,
        cursor: Int? = null,
        maxRecords: Int? = null
    ): GetGroupReactionsResponse {

        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")

        val creds = requireCreds()
        val endpoint = "/drives/$driveId/files/$fileId/group-reactions"

        val queryString = buildString {
            cursor?.let { append("cursor=$it") }
            maxRecords?.let {
                if (isNotEmpty()) append("&")
                append("maxRecords=$it")
            }
        }

        val response = encryptedGet(
            url = apiUrl(creds.domain, endpoint),
            token = creds.accessToken,
            secret = creds.secret,
            queryString = queryString.ifBlank { null }
        )

        throwForFailure(response)
        return deserialize(response.body)
    }

    // -------------------- SUMMARY --------------------

    suspend fun getReactionSummary(
        driveId: Uuid,
        fileId: Uuid
    ): GetGroupReactionCountsResponse {

        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")

        val creds = requireCreds()
        val endpoint = "/drives/$driveId/files/$fileId/group-reactions/summary"

        val response = encryptedGet(
            url = apiUrl(creds.domain, endpoint),
            token = creds.accessToken,
            secret = creds.secret,
        )

        throwForFailure(response)
        return deserialize(response.body)
    }

    // -------------------- PEER (a file another identity hosts) --------------------

    suspend fun addPeerReaction(target: PeerReactionTarget, reaction: String) =
        postPeerReaction(target, "add", reaction)

    suspend fun deletePeerReaction(target: PeerReactionTarget, reaction: String) =
        postPeerReaction(target, "delete", reaction)

    suspend fun listPeerReactions(target: PeerReactionTarget, maxRecords: Int = 100): List<PeerReaction> =
        deserialize<PeerReactionsResponse>(
            postPeer(target, "list", OdinSystemSerializer.serialize(PeerReactionsRequest(maxRecords = maxRecords)))
        ).reactions

    suspend fun listPeerReactionsByIdentity(target: PeerReactionTarget, identity: OdinId): List<String> =
        deserialize(postPeer(target, "listbyidentity", OdinSystemSerializer.serialize(PeerReactionsByIdentityRequest(identity))))

    private suspend fun postPeerReaction(target: PeerReactionTarget, action: String, reaction: String) {
        require(reaction.isNotBlank())
        postPeer(target, action, OdinSystemSerializer.serialize(PeerReactionRequest(reaction)))
    }

    private suspend fun postPeer(target: PeerReactionTarget, action: String, jsonBody: String): String {
        ValidationUtil.requireValidUuid(target.driveId, "driveId")
        ValidationUtil.requireValidUuid(target.globalTransitId, "globalTransitId")
        val creds = requireCreds()
        val endpoint = "/peer/${target.odinId.domainName}/drives/${target.driveId}" +
            "/files/by-gtid/${target.globalTransitId}/reactions/$action"

        val response = encryptedPostJson(
            url = apiUrl(creds.domain, endpoint),
            token = creds.accessToken,
            jsonBody = jsonBody,
            secret = creds.secret
        )

        throwForFailure(response)
        return response.body
    }

    // -------------------- LIST BY IDENTITY --------------------

    suspend fun listReactionsByIdentity(
        driveId: Uuid,
        fileId: Uuid,
        identity: OdinId,
        fileSystemType: FileSystemType? = null,
    ): List<String> {

        ValidationUtil.requireValidUuid(driveId, "driveId")
        ValidationUtil.requireValidUuid(fileId, "fileId")

        val creds = requireCreds()
        val endpoint = "/drives/$driveId/files/$fileId/group-reactions/by-identity" + fileSystemQuery(fileSystemType)

        val response = encryptedGet(
            url = apiUrl(creds.domain, endpoint),
            token = creds.accessToken,
            secret = creds.secret,
            queryString = "identity=${identity.domainName}",
        )

        throwForFailure(response)
        return deserialize(response.body)
    }

    // A Comment-file-system file is found only when the request names that file system.
    private fun fileSystemQuery(fileSystemType: FileSystemType?) = fileSystemType?.let { "?xfst=$it" }.orEmpty()
}
