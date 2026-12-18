package id.homebase.api.client.websockets

import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.crypto.AesCbc
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class SocketAppsTest {
    // 01020304-0506-0708-090a-0b0c0d0e0f10 as .NET's Guid.ToByteArray() writes it, then the half key and the type byte.
    private val dotNetId = byteArrayOf(4, 3, 2, 1, 6, 5, 8, 7, 9, 10, 11, 12, 13, 14, 15, 16)
    private val token = Base64.encode(dotNetId + ByteArray(16) { 0x55 } + byteArrayOf(1))

    @Test
    fun theSocketsTokenIdIsReadInDotNetsByteOrder() {
        assertEquals(Uuid.parse("01020304-0506-0708-090a-0b0c0d0e0f10"), clientAuthenticationTokenId(token))
    }

    @Test
    fun theProofOpensWithTheAddedAppsSecretToTheSocketsTokenIdInLowercase() = runTest {
        val appSecret = ByteArray(16) { it.toByte() }
        val id = Uuid.parse("ABCDEF01-0506-0708-090A-0B0C0D0E0F10")

        val proof = sharedSecretProof(id, appSecret)

        assertEquals("abcdef01-0506-0708-090a-0b0c0d0e0f10", AesCbc.decrypt(proof.data.bytes, appSecret, proof.iv.bytes).decodeToString())
    }

    @Test
    fun addAppTokensGoesOutAsTheServerReadsIt() = runTest {
        val drive = TargetDrive(Uuid.random(), Uuid.random())
        val request = AddAppTokensRequest(listOf(AddedAppOptions(token, sharedSecretProof(Uuid.random(), ByteArray(16)), listOf(drive))))

        val app = Json.parseToJsonElement(OdinSystemSerializer.serialize(request)).jsonObject["apps"]!!.jsonArray.single().jsonObject

        assertEquals(token, app["token"]!!.jsonPrimitive.content)
        assertEquals(setOf("iv", "data"), app["sharedSecretProof"]!!.jsonObject.keys)
        val sentDrive = app["drives"]!!.jsonArray.single().jsonObject
        assertEquals(drive.alias.toHexString(), sentDrive["alias"]!!.jsonPrimitive.content.replace("-", ""))
        assertEquals(drive.type.toHexString(), sentDrive["type"]!!.jsonPrimitive.content.replace("-", ""))
    }

    // An app whose drive isn't turned on yet: the server takes an empty or absent list as no drives.
    @Test
    fun anAppAddedWithNoDrivesNamesNone() = runTest {
        val app = Json.parseToJsonElement(OdinSystemSerializer.serialize(AddAppTokensRequest(listOf(AddedAppOptions(token, sharedSecretProof(Uuid.random(), ByteArray(16)))))))
            .jsonObject["apps"]!!.jsonArray.single().jsonObject

        assertEquals(0, app["drives"]?.jsonArray?.size ?: 0)
    }

    @Test
    fun aCommandNamesItsAppOnlyWhenItHasOne() {
        val appId = Uuid.random()
        val own = Json.parseToJsonElement(OdinSystemSerializer.serialize(WebsocketCommand("processEnrollments", ""))).jsonObject
        val added = Json.parseToJsonElement(OdinSystemSerializer.serialize(WebsocketCommand("processEnrollments", "", appId))).jsonObject

        assertFalse("appId" in own)
        assertEquals(appId.toString(), added["appId"]!!.jsonPrimitive.content)
    }

    @Test
    fun aFrameNamesTheAppsItIsFor() {
        val appId = Uuid.random()
        val named = OdinSystemSerializer.deserialize<WebSocketClientNotificationPayload>("""{"isEncrypted":true,"payload":"x","appIds":["$appId"]}""")
        val unnamed = OdinSystemSerializer.deserialize<WebSocketClientNotificationPayload>("""{"isEncrypted":true,"payload":"x"}""")

        assertEquals(listOf(appId), named.appIds)
        assertNull(unnamed.appIds)
    }

    @Test
    fun theHandshakeSaysWhetherTheServerAddsAppTokens() {
        val newer = OdinSystemSerializer.deserialize<ClientNotificationPayload>(
            """{"notificationType":"deviceHandshakeSuccess","stunUrls":[],"addsAppTokens":true}""",
        )
        val older = OdinSystemSerializer.deserialize<ClientNotificationPayload>("""{"notificationType":"deviceHandshakeSuccess","stunUrls":[]}""")

        assertTrue(newer.addsAppTokens)
        assertFalse(older.addsAppTokens)
    }

    @Test
    fun appTokensAddedAnswersEachAppInOrder() {
        val appId = Uuid.random()
        val answer = OdinSystemSerializer.deserialize<ClientNotificationPayload>(
            """{"notificationType":"appTokensAdded","apps":[{"appId":"$appId","error":null},{"appId":null,"error":"bad proof"}]}""",
        )

        assertEquals(ClientNotificationType.appTokensAdded, answer.notificationType)
        assertEquals(AddedAppResult(appId, null), answer.apps[0])
        assertNull(answer.apps[1].appId)
        assertEquals("bad proof", answer.apps[1].error)
    }

    // odin-core sends each app's grants on these frames; a client that doesn't read them yet must still read the frame.
    private fun grants(appId: Uuid) =
        """{"appId":"$appId","grantsVersion":"v1","permissionContext":{"permissionGroups":[{"permissionSet":{"keys":[10,50]},""" +
            """"driveGrants":[{"permissionedDrive":{"drive":{"alias":"${Uuid.random()}","type":"${Uuid.random()}"},"permission":3}}]}]},""" +
            """"ownedDrives":[{"alias":"${Uuid.random()}","type":"${Uuid.random()}"}],"ownedCircles":["${Uuid.random()}"]}"""

    @Test
    fun aHandshakeCarryingItsAppsGrantsStillReads() {
        val handshake = OdinSystemSerializer.deserialize<ClientNotificationPayload>(
            """{"notificationType":"deviceHandshakeSuccess","stunUrls":[],"addsAppTokens":true,"grants":${grants(Uuid.random())}}""",
        )

        assertEquals(ClientNotificationType.deviceHandshakeSuccess, handshake.notificationType)
        assertTrue(handshake.addsAppTokens)
    }

    @Test
    fun anAddAnswerCarryingEachAppsGrantsStillReadsInOrder() {
        val added = Uuid.random()
        val answer = OdinSystemSerializer.deserialize<ClientNotificationPayload>(
            """{"notificationType":"appTokensAdded","apps":[{"appId":"$added","error":null,"grants":${grants(added)}},""" +
                """{"appId":null,"error":"bad proof"}]}""",
        )

        assertEquals(listOf(AddedAppResult(added, null), AddedAppResult(null, "bad proof")), answer.apps)
    }
}
