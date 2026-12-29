package id.homebase.api.client.websockets

import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.ZkLock
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.coroutines.test.TestScope
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid

/** The handshake answer as odin-core sends it, read as the client reads a frame; [grants] is its `grants`, left out when null. */
internal fun handshakeAnswer(grants: String?): ClientNotificationPayload = OdinSystemSerializer.deserialize(
    """{"notificationType":"deviceHandshakeSuccess","notificationTypeId":"${Uuid.random()}","stunUrls":[],"addsAppTokens":true""" +
        grants?.let { ""","grants":$it""" }.orEmpty() + "}",
)

/** A connection whose handshake answer goes to [opener] as the client's does, and then to [connected]. */
internal fun TestScope.connectionOpenedBy(opener: SocketApp, connected: suspend () -> Unit): SocketConnection {
    val router = SocketRouter(opener, emptyList(), socketHandlers = emptyList(), label = "WS[test]")
    return SocketConnection(backgroundScope, SecureByteArray(ByteArray(16)), sendCommand = {}, chain = DispatchChain()) { on, n ->
        on.handshakeAnswered(n, router, Base64.encode(ByteArray(33)), alive = {}, connected)
    }
}

/** An app's grants with [drive] zero knowledge and its key locked with [appKey], between an empty group and the rest of what the server sends. */
internal suspend fun grantsWithKey(drive: Uuid, driveKey: ByteArray, writeOnlyKey: ByteArray, appKey: ByteArray): String =
    """{"appId":"${Uuid.random()}","grantsVersion":"0123456789abcdef0123456789abcdef","permissionContext":{"permissionGroups":[""" +
        """{"permissionSet":{"keys":[]},"driveGrants":[]},""" +
        """{"permissionSet":{"keys":[10,30]},"driveGrants":[{"permissionedDrive":{"drive":{"alias":"$drive","type":"${Uuid.random()}"},"permission":"readWrite"},""" +
        """"hasStorageKey":false,"isZeroKnowledge":true,"zkAppKeyEncryptedStorageKey":"${Base64.encode(ZkLock.lock(driveKey, appKey))}",""" +
        """"zkStorageKeyEncryptedWriteOnlyPrivateKey":"${Base64.encode(ZkLock.lock(writeOnlyKey, driveKey))}"}]}""" +
        """]},"ownedDrives":[],"ownedCircles":[]}"""
