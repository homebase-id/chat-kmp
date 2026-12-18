package id.homebase.api.client.drives.upload

import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.files.DescriptorContentSeal
import id.homebase.api.client.profile.FakeFileOperationsProvider
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.serialization.OdinSystemSerializer
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** UPLOADS.md section 3.9: the copy's request as odin-core's `files/copy` reads it, and its answers as the caller needs them. */
class CopyFileTest {
    private val secret = ByteArray(16) { 7 }
    private val odin = headersOf("X-Odin-Version", "1.0")
    private val drive = Uuid.random()
    private val source = Uuid.random()
    private val sourceFile = Uuid.random()
    private val fileKey = KeyHeader.newRandom16()

    private fun request(sourceToken: String? = "chat-token") = CopyFileRequest(
        driveId = drive,
        sourceDriveId = source,
        sourceFileId = sourceFile,
        keyHeader = fileKey,
        metadata = UploadFileMetadata(
            allowDistribution = false,
            isEncrypted = true,
            appData = UploadAppFileMetaData(uniqueId = Uuid.random(), fileType = 7201, content = """{"v":2}"""),
        ),
        payloads = listOf(PayloadCopy("mmt_0", "video_main", "IMG_1.mov"), PayloadCopy("pls_0", "pls_0")),
        sourceToken = sourceToken,
        sealDescriptorContent = true,
    )

    private suspend fun send(status: HttpStatusCode, reply: String, request: CopyFileRequest = request()): Pair<CopyFileOutcome, Pair<String, String>> {
        var sent = ""
        var url = ""
        val credentials = CredentialsManager()
        credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.dotyou.cloud"), "photos-token", SecureByteArray(secret.copyOf())))
        val http = HttpClient(MockEngine { call ->
            url = call.url.toString()
            sent = call.body.toByteArray().decodeToString()
            respond(reply, status, odin)
        })
        val outcome = DriveUploadProvider(http, credentials, FakeFileOperationsProvider()).copyFile(request)
        return outcome to (url to sent)
    }

    private fun problem(status: Int, code: String? = null) =
        """{"title":"refused","status":$status${code?.let { ""","errorCode":"$it"""" } ?: ""}}"""

    private suspend fun created() = OdinSystemSerializer.serialize(
        CryptoHelper.encryptData("""{"fileId":"${Uuid.random()}","driveId":"$drive","globalTransitId":"${Uuid.random()}","newVersionTag":"${Uuid.random()}"}""", secret),
    )

    @Test
    fun theBodyNamesTheSourceAndCarriesTheHeaderLockedForThisAppAndTheSourceToken() = runTest {
        val (outcome, call) = send(HttpStatusCode.OK, created())
        val (url, sent) = call

        assertIs<CopyFileOutcome.Created>(outcome)
        assertEquals("https://frodo.dotyou.cloud/api/v2/drives/$drive/files/copy", url)
        val body = Json.parseToJsonElement(CryptoHelper.decryptContentAsString(sent, secret)).jsonObject
        assertEquals(source.toString(), body["source"]!!.jsonObject["driveId"]!!.jsonPrimitive.content)
        assertEquals(sourceFile.toString(), body["source"]!!.jsonObject["fileId"]!!.jsonPrimitive.content)
        assertEquals("chat-token", body["sourceToken"]!!.jsonPrimitive.content)

        val file = body["file"]!!.jsonObject
        val header = OdinSystemSerializer.json.decodeFromJsonElement(EncryptedKeyHeader.serializer(), file["encryptedKeyHeader"]!!)
        val opened = header.decryptAesToKeyHeader(SecureByteArray(secret.copyOf()))
        assertContentEquals(fileKey.aesKey!!.unsafeBytes, opened.aesKey!!.unsafeBytes, "the source's file key")
        assertContentEquals(fileKey.iv, opened.iv)
        val content = file["fileMetadata"]!!.jsonObject["appData"]!!.jsonObject["content"]!!.jsonPrimitive.content
        assertFalse(content.contains("\"v\""), "the header's content goes encrypted with the file key")

        val payloads = body["payloads"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("mmt_0" to "video_main", "pls_0" to "pls_0"), payloads.map { it.key("sourcePayloadKey") to it.key("targetPayloadKey") })
        val descriptor = payloads[0]["descriptorContent"]!!.jsonPrimitive.content
        assertEquals("IMG_1.mov", DescriptorContentSeal.open(descriptor, fileKey.aesKey!!), "sealed with the file key")
        assertFalse(descriptor.contains("IMG_1"))
        assertFalse("descriptorContent" in payloads[1], "a payload given none keeps the source's")
    }

    @Test
    fun withoutASourceTokenNoneIsSent() = runTest {
        val (_, call) = send(HttpStatusCode.OK, created(), request(sourceToken = null))
        assertFalse("sourceToken" in Json.parseToJsonElement(CryptoHelper.decryptContentAsString(call.second, secret)).jsonObject)
    }

    @Test
    fun aServerWithoutTheRouteIsUnsupportedNotARefusal() = runTest {
        assertEquals(CopyFileOutcome.Unsupported, send(HttpStatusCode.NotFound, "").first)
        assertIs<CopyFileOutcome.Refused>(send(HttpStatusCode.NotFound, problem(404)).first, "the identity's own 404")
        assertEquals(CopyFileOutcome.Unsupported, send(HttpStatusCode.MethodNotAllowed, "").first)
    }

    @Test
    fun aFileWithItsIdAlreadyThereIsExists() = runTest {
        assertEquals(CopyFileOutcome.Exists, send(HttpStatusCode.BadRequest, problem(400, "existingFileWithUniqueId")).first)
    }

    @Test
    fun aSourceTheServerWontCopyIsRefused() = runTest {
        assertIs<CopyFileOutcome.Refused>(send(HttpStatusCode.BadRequest, problem(400, "invalidUpload")).first)
        assertIs<CopyFileOutcome.Refused>(send(HttpStatusCode.Forbidden, problem(403)).first)
        assertIs<CopyFileOutcome.Refused>(send(HttpStatusCode.Gone, problem(410)).first)
    }

    @Test
    fun theServersOwnFailureIsThrownToBeTriedAgain() = runTest {
        val thrown = runCatching { send(HttpStatusCode.InternalServerError, problem(500)) }.exceptionOrNull()
        assertTrue(thrown != null)
    }

    private fun JsonObject.key(name: String) = this[name]!!.jsonPrimitive.content
}
