package id.homebase.core.feed

import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostCommentContent
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.serialization.json.JsonPrimitive
import kotlin.uuid.Uuid

internal data class PeerComment(
    val uniqueId: Uuid,
    val groupId: Uuid,
    val body: String,
    val globalTransitId: Uuid = Uuid.random(),
    val versionTag: Uuid? = null,
    val reactionPreview: ReactionSummary? = null,
)

/** A followed author's comment thread lives on their drive: `/peer/<author>/…/query-batch`. */
internal fun peerBatchJson(author: OdinId, peerDrive: Uuid, uniqueId: Uuid, groupId: Uuid, body: String): String =
    peerBatchJson(author, peerDrive, listOf(PeerComment(uniqueId, groupId, body)))

internal fun peerBatchJson(author: OdinId, peerDrive: Uuid, comments: List<PeerComment>): String = """
    {
      "invalidDrive": false,
      "queryTime": 0,
      "includeMetadataHeader": true,
      "cursorState": null,
      "hasMoreRows": false,
      "searchResults": [${comments.joinToString(",") { peerCommentJson(author, peerDrive, it) }}]
    }
""".trimIndent()

internal fun emptyPeerBatchJson(): String = """
    {
      "invalidDrive": false,
      "queryTime": 0,
      "includeMetadataHeader": true,
      "cursorState": null,
      "hasMoreRows": false,
      "searchResults": []
    }
""".trimIndent()

private fun peerCommentJson(author: OdinId, peerDrive: Uuid, comment: PeerComment): String {
    val content = JsonPrimitive(
        OdinSystemSerializer.serialize(
            PostCommentContent(version = FeedProtocol.CommentVersion, body = comment.body)
        )
    ).toString()
    return """
            {
              "fileId": "${Uuid.random()}",
              "driveId": "$peerDrive",
              "fileState": "active",
              "fileSystemType": "comment",
              "sharedSecretEncryptedKeyHeader": {
                "encryptionVersion": 1, "iv": "AAAA", "encryptedAesKey": "AAAA"
              },
              "fileMetadata": {
                "globalTransitId": "${comment.globalTransitId}",
                ${comment.versionTag?.let { "\"versionTag\": \"$it\"," }.orEmpty()}
                ${comment.reactionPreview?.let { "\"reactionPreview\": ${OdinSystemSerializer.serialize(it)}," }.orEmpty()}
                "created": 3000,
                "updated": 3000,
                "isEncrypted": false,
                "senderOdinId": "${author.domainName}",
                "appData": {
                  "uniqueId": "${comment.uniqueId}",
                  "groupId": "${comment.groupId}",
                  "fileType": ${FeedProtocol.CommentFileType},
                  "userDate": 3000,
                  "content": $content
                }
              },
              "serverMetadata": {}
            }
    """.trimIndent()
}

/** The author's server, answering a Comment query-batch with only the comments in the groups, of the globalTransitIds or uniqueIds it asks for. */
internal fun peerCommentHost(
    credentialsManager: CredentialsManager,
    author: OdinId,
    comments: List<PeerComment>,
    requests: MutableList<HttpRequestData> = mutableListOf(),
): DriveQueryProvider = DriveQueryProvider(
    httpClient = HttpClient(
        MockEngine { request ->
            requests += request
            val secret = credentialsManager.requireActiveCredentials().sharedSecret.unsafeBytes
            val json = CryptoHelper.decryptContentAsString((request.body as TextContent).text, secret)
            val asked = OdinSystemSerializer.deserialize<QueryBatchRequest>(json).queryParams
            val found = comments.filter { c ->
                asked.groupId?.contains(c.groupId) != false && asked.globalTransitId?.contains(c.globalTransitId) != false &&
                    asked.clientUniqueIdAtLeastOne?.contains(c.uniqueId) != false
            }
            respond(peerBatchJson(author, FeedProtocol.PublicChannelDriveAlias, found), HttpStatusCode.OK)
        }
    ),
    credentialsManager = credentialsManager,
)
