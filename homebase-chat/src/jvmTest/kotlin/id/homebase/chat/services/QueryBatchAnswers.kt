package id.homebase.chat.services

import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.core.config.chatTargetDrive
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import kotlinx.serialization.json.JsonPrimitive
import kotlin.uuid.Uuid

/** What a query-batch asked for, from an app whose shared secret is 16 zero bytes. */
internal suspend fun HttpRequestData.queryBatchRequest(): QueryBatchRequest =
    OdinSystemSerializer.deserialize(CryptoHelper.decryptContentAsString(body.toByteArray().decodeToString(), ByteArray(16)))

/** Our server's answer; it always says where it got to when it has [hasMoreRows]. */
internal fun queryBatchAnswer(files: List<String>, hasMoreRows: Boolean = false, cursor: QueryBatchCursor? = null): String =
    """{"name":null,"invalidDrive":false,"queryTime":0,"includeMetadataHeader":true,"cursorState":${JsonPrimitive(cursor?.toJson())},""" +
        """"searchResults":[${files.joinToString(",")}],"hasMoreRows":$hasMoreRows}"""

/** A message as the server answers it, not encrypted. */
internal fun serverMessage(
    conversationId: Uuid,
    sentAt: Long,
    uniqueId: Uuid = Uuid.random(),
    dataType: Int = 0,
    content: String = """{"message":"m","deliveryStatus":20,"isEdited":false,"version":1}""",
    localTags: List<Uuid> = emptyList(),
    arrivedAt: Long = sentAt,
    fileState: String = "active",
): String = """{
    "fileId": "$uniqueId", "driveId": "${chatTargetDrive.alias}", "fileState": "$fileState", "fileSystemType": "standard",
    "sharedSecretEncryptedKeyHeader": {
        "encryptionVersion": 1, "iv": "AAAAAAAAAAAAAAAAAAAAAA==", "encryptedAesKey": "AAAAAAAAAAAAAAAAAAAAAA=="
    },
    "fileMetadata": {
        "globalTransitId": "${Uuid.random()}", "created": $arrivedAt, "updated": $arrivedAt, "isEncrypted": false,
        "senderOdinId": "a.test", "originalAuthor": "a.test",
        "appData": {
            "uniqueId": ${"\"$uniqueId\"".takeIf { fileState == "active" }}, "fileType": ${ChatProtocol.MessageFileType}, "dataType": $dataType, "groupId": "$conversationId",
            "userDate": $sentAt, "content": ${JsonPrimitive(content)}, "archivalStatus": 0
        },
        "localAppData": {"tags": [${localTags.joinToString(",") { "\"$it\"" }}]},
        "versionTag": "${Uuid.random()}", "payloads": []
    },
    "serverMetadata": {
        "accessControlList": {"requiredSecurityGroup": "owner"}, "doNotIndex": false, "allowDistribution": true,
        "fileSystemType": "standard", "fileByteCount": 100, "originalRecipientCount": 0
    },
    "priority": 300, "fileByteCount": 100
}"""
