package id.homebase.api.client.websockets

import id.homebase.api.crypto.ZkLock
import id.homebase.api.serialization.OdinSystemSerializer
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid

/** The handshake answer as odin-core sends it, read as the client reads a frame; [grants] is its `grants`, left out when null. */
internal fun handshakeAnswer(grants: String?): ClientNotificationPayload = OdinSystemSerializer.deserialize(
    """{"notificationType":"deviceHandshakeSuccess","notificationTypeId":"${Uuid.random()}","stunUrls":[],"addsAppTokens":true""" +
        grants?.let { ""","grants":$it""" }.orEmpty() + "}",
)

/** An app's grants with [drive] zero knowledge and its key locked with [appKey], between an empty group and the rest of what the server sends. */
internal suspend fun grantsWithKey(drive: Uuid, driveKey: ByteArray, writeOnlyKey: ByteArray, appKey: ByteArray): String =
    """{"appId":"${Uuid.random()}","grantsVersion":"0123456789abcdef0123456789abcdef","permissionContext":{"permissionGroups":[""" +
        """{"permissionSet":{"keys":[]},"driveGrants":[]},""" +
        """{"permissionSet":{"keys":[10,30]},"driveGrants":[{"permissionedDrive":{"drive":{"alias":"$drive","type":"${Uuid.random()}"},"permission":"readWrite"},""" +
        """"hasStorageKey":false,"isZeroKnowledge":true,"zkAppKeyEncryptedStorageKey":"${Base64.encode(ZkLock.lock(driveKey, appKey))}",""" +
        """"zkStorageKeyEncryptedWriteOnlyPrivateKey":"${Base64.encode(ZkLock.lock(writeOnlyKey, driveKey))}"}]}""" +
        """]},"ownedDrives":[],"ownedCircles":[]}"""
