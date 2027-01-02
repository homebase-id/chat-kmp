package id.homebase.core.ui.screens.homepage

import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NetworkException
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.identity.PublicWebsiteReader
import id.homebase.api.client.lostConnection
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.client.serverAnswer
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.crypto.ZkLock
import id.homebase.api.file.OkioFileOperationsProvider
import id.homebase.api.video.VideoPayloadProcessor
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import id.homebase.core.TestTempDirs
import id.homebase.core.config.HOMEPAGE_APP
import id.homebase.core.feed.FeedTestEnv
import id.homebase.core.ui.screens.filesync.multipart
import id.homebase.core.ui.screens.filesync.sentKey
import id.homebase.core.ui.screens.filesync.uploadDescriptor
import id.homebase.upload.PayloadBundleEncryptionService
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.File
import java.io.IOException
import okio.FileSystem
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The repository on its real providers, over a server that keeps what it's sent and answers queries from it. */
class HomepageRepositoryTest {
    private class Stored(val id: Uuid, val type: Int, var metadata: JsonObject, var header: JsonObject, var versionTag: Uuid = Uuid.random()) {
        val payloads = mutableMapOf<String, ByteArray>()
        var payloadHeader: String? = null
        var created = NOW - 2 * HOUR
        var hasVersion = true
        val content get() = metadata["appData"]!!.jsonObject["content"]?.jsonPrimitive?.content
    }

    /** Every file, the newest first. */
    private val files = mutableListOf<Stored>()
    private val calls = mutableListOf<String>()
    private val refused = mutableMapOf<Uuid, String>()
    private val sharedSecret = ByteArray(16) { 2 }
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private var grant = grant()
    private var website: suspend MockRequestHandleScope.() -> HttpResponseData = { respond(LIST, headers = json) }

    /** Answers instead of the server, for a call like "delete" or "create 7310"; null lets the server answer. */
    private var instead: suspend MockRequestHandleScope.(call: String, serve: suspend () -> HttpResponseData) -> HttpResponseData = { _, serve -> serve() }

    private fun MockRequestHandleScope.refuse(code: String, status: HttpStatusCode = HttpStatusCode.BadRequest) =
        respond("""{"title":"refused","errorCode":"$code"}""", status, json)

    private val engine = MockEngine { request ->
        val body = request.body.toByteArray()
        val path = request.url.encodedPath
        suspend fun sent() = Json.parseToJsonElement(CryptoHelper.decryptContentAsString(body.decodeToString(), sharedSecret)).jsonObject
        when {
            path == "/homepage-templates/templates.json" -> {
                assertNull(request.headers[HttpHeaders.Authorization], "the list is public")
                website()
            }
            path.endsWith("/auth/context") -> respond(grant, headers = json)
            path.endsWith("/files/query-batch") -> {
                val types = sent()["queryParams"]!!.jsonObject["fileType"]!!.jsonArray.map { it.jsonPrimitive.int }
                serve("list ${types.joinToString("+")}") {
                    val found = files.filter { it.type in types }.joinToString { header(it).toString() }
                    respond("""{"searchResults":[$found],"hasMoreRows":false,"queryTime":$NOW}""", headers = json)
                }
            }
            path.endsWith("/files/hard-delete-batch") -> serve("delete") {
                val ids = sent()["files"]!!.jsonArray.map { Uuid.parse(it.jsonObject["fileId"]!!.jsonPrimitive.content) }
                files.removeAll { it.id in ids && it.id !in refused }
                val results = ids.joinToString { id -> """{"fileId":"$id"${refused[id]?.let { ""","errorCode":"$it"""" }.orEmpty()}}""" }
                respond("""{"results":[$results]}""", headers = json)
            }
            path.endsWith("/header") -> serve("open") {
                val file = files.firstOrNull { it.id.toString() in path }
                if (file != null) respond(header(file).toString(), headers = json)
                else respond("""{"status":404}""", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType to listOf("application/json"), "X-Odin-Version" to listOf("1")))
            }
            "/payload/" in path -> {
                val file = files.first { it.id.toString() in path }
                val payload = file.payloads.getValue(path.substringAfterLast("/"))
                val key = file.payloadHeader
                respond(payload, headers = if (key == null) headersOf() else headersOf("payloadencrypted" to listOf("True"), "sharedsecretencryptedheader64" to listOf(key)))
            }
            request.method == HttpMethod.Post && path.endsWith("/files") -> {
                val descriptor = uploadDescriptor(body, request, sharedSecret)
                val metadata = descriptor["fileMetadata"]!!.jsonObject
                val type = metadata["appData"]!!.jsonObject["fileType"]!!.jsonPrimitive.int
                serve("create $type") {
                    val unique = metadata["appData"]!!.jsonObject["uniqueId"]
                    if (files.any { it.metadata["appData"]!!.jsonObject["uniqueId"] == unique }) return@serve refuse("existingFileWithUniqueId")
                    val file = Stored(Uuid.random(), type, metadata, descriptor["encryptedKeyHeader"]!!.jsonObject)
                    keepPayloads(file, body, request)
                    files.add(0, file)
                    respond("""{"fileId":"${file.id}","driveId":"$DRIVE","newVersionTag":"${file.versionTag}"}""", headers = json)
                }
            }
            request.method == HttpMethod.Patch -> {
                val metadata = uploadDescriptor(body, request, sharedSecret)["fileMetadata"]!!.jsonObject
                val file = files.first { path.endsWith(it.id.toString()) }
                serve("save") {
                    if (metadata["versionTag"]!!.jsonPrimitive.content != file.versionTag.toString()) return@serve refuse("versionTagMismatch")
                    file.metadata = metadata
                    file.versionTag = Uuid.random()
                    file.payloads.clear()
                    keepPayloads(file, body, request)
                    respond("""{"fileId":"${file.id}","driveId":"$DRIVE","newVersionTag":"${file.versionTag}"}""", headers = json)
                }
            }
            else -> error("unexpected ${request.method} $path")
        }
    }

    private suspend fun MockRequestHandleScope.serve(call: String, answer: suspend () -> HttpResponseData): HttpResponseData {
        calls += call
        return instead(call, answer)
    }

    private suspend fun keepPayloads(file: Stored, body: ByteArray, request: HttpRequestData) {
        val parts = multipart(body, request)
        val payload = parts["payload"] ?: return
        file.payloads["dflt_key"] = payload
        val manifest = Json.parseToJsonElement(parts.getValue("instructions").decodeToString()).jsonObject["manifest"]!!.jsonObject
        val iv = manifest["payloadDescriptors"]!!.jsonArray.single().jsonObject["iv"]?.jsonPrimitive?.content
        if (file.metadata["isEncrypted"] == JsonPrimitive(true)) {
            val own = KeyHeader(Base64.decode(iv!!), sentKey(file.header, sharedSecret).aesKey)
            val sealed = EncryptedKeyHeader.encryptKeyHeaderAes(own, ByteArray(16) { 7 }, SecureByteArray(sharedSecret.copyOf()))
            file.payloadHeader = Base64.encode(sealed.iv + sealed.encryptedAesKey + byteArrayOf(1, 0, 0, 0))
        }
    }

    private fun header(file: Stored) = JsonObject(
        mapOf(
            "fileId" to JsonPrimitive(file.id.toString()),
            "driveId" to JsonPrimitive(DRIVE.toString()),
            "fileState" to JsonPrimitive("active"),
            "fileSystemType" to JsonPrimitive("standard"),
            "sharedSecretEncryptedKeyHeader" to file.header,
            "fileMetadata" to JsonObject(
                mapOf(
                    "created" to JsonPrimitive(file.created),
                    "isEncrypted" to file.metadata["isEncrypted"]!!,
                    "appData" to file.metadata["appData"]!!,
                    "payloads" to JsonArray(file.payloads.keys.map { JsonObject(mapOf("key" to JsonPrimitive(it))) }),
                ) + listOfNotNull(("versionTag" to JsonPrimitive(file.versionTag.toString())).takeIf { file.hasVersion }),
            ),
            "serverMetadata" to JsonObject(mapOf("accessControlList" to (file.metadata["accessControlList"] ?: JsonObject(emptyMap())))),
        ),
    )

    private fun add(type: Int, content: String? = null, tags: String = "[]"): Stored {
        val appData = mapOf("fileType" to JsonPrimitive(type), "uniqueId" to JsonPrimitive(Uuid.random().toString()), "tags" to Json.parseToJsonElement(tags)) +
            listOfNotNull(content?.let { "content" to JsonPrimitive(it) })
        val metadata = mapOf(
            "isEncrypted" to JsonPrimitive(false),
            "accessControlList" to Json.parseToJsonElement("""{"requiredSecurityGroup":"anonymous"}"""),
            "appData" to JsonObject(appData),
        )
        return Stored(Uuid.random(), type, JsonObject(metadata), Json.parseToJsonElement("""{"encryptionVersion":1,"iv":"AAAA","encryptedAesKey":"AAAA"}""").jsonObject)
            .also { files.add(0, it) }
    }

    private fun theme(data: String) = add(
        77,
        """{"id":"${Uuid.random()}","type":"$THEME_ATTRIBUTE_TYPE","priority":1000,"data":$data}""",
        tags = """["$THEME_ATTRIBUTE_TYPE"]""",
    )

    private fun settings() = files.single { it.type == 77 }.let { file ->
        Json.parseToJsonElement(file.content ?: file.payloads.getValue("dflt_key").decodeToString()).jsonObject["data"]!!.jsonObject
    }

    private fun repositoryTest(body: suspend TestScope.(HomepageRepository) -> Unit) = runTest {
        val dir = TestTempDirs.create("homepage")
        val fileOps = OkioFileOperationsProvider(FileSystem.SYSTEM, dir)
        val env = FeedTestEnv(this, fileOps, PayloadBundleEncryptionService(fileOps, VideoPayloadProcessor(fileOps), EventBus()))
        val http = HttpClient(engine)
        val session = AppSession(HOMEPAGE_APP)
        session.show(AppSignIns(OdinId("frodo.test"), mapOf("homepage" to AppSignIn("token", Base64.encode(sharedSecret), Base64.encode(APP_KEY)))))
        val app = AppClient(session, http, fileOps, DriveFileProviderCached(http, session.credentials, fileOps))
        try {
            body(HomepageRepository(app, env.uploadService, fileOps, PayloadReader(app.files, app.peerFiles, fileOps), PublicWebsiteReader(http, session.credentials)))
            assertEquals(emptyList(), File(dir).walk().filter { it.isFile && it.name.startsWith("homepage_") }.toList(), "temp files left behind")
        } finally {
            session.show(null)
            env.close()
        }
    }

    private suspend fun HomepageRepository.saveTemplate(id: String): HomepageSaveResult {
        val theme = load()
        return save(theme, theme.settings.copy(choice = HomepageChoice.Template(id)), templates().first { it.id == id })
    }

    private suspend fun HomepageRepository.choose(id: String): Boolean = saveTemplate(id) == HomepageSaveResult.Saved

    private suspend fun HomepageRepository.saveColours(): HomepageSaveResult = load().let { save(it, it.settings.copy(colours = PinkColours), null) }

    private suspend fun HomepageRepository.recolour(): Boolean = saveColours() == HomepageSaveResult.Saved

    @Test
    fun theListComesFromTheIdentitysOwnWebsiteWithoutSigningIn() = repositoryTest { repository ->
        assertEquals(listOf("posts", "links"), repository.templates().map { it.id })
        assertEquals("https://frodo.test/homepage-templates/links.webp", repository.templates().last().pictureUrl)
    }

    @Test
    fun aListThatDoesNotComeSaysWhy() = repositoryTest { repository ->
        website = { respond("""{"title":"no"}""", HttpStatusCode.NotFound, json) }
        assertFailsWith<NoTemplates> { repository.templates() }
        website = { respond("down", HttpStatusCode.ServiceUnavailable) }
        assertEquals(503, assertFailsWith<Exception> { repository.templates() }.serverAnswer()?.status)
        website = { throw IOException("Failed to connect to frodo.test/1.2.3.4:443") }
        assertTrue(assertFailsWith<Exception> { repository.templates() }.lostConnection())
    }

    @Test
    fun aTemplateWithoutASiteOfItsOwnIsMadeOneAndThenActivatedInOneSave() = repositoryTest { repository ->
        theme("""{"themeId":"111","tabs":"true","tagLine":"Hello"}""")
        calls.clear()
        assertTrue(repository.choose("posts"))
        assertEquals(listOf("create 7310", "save"), calls.filter { "list" !in it })

        val site = files.single { it.type == 7310 }
        assertEquals("true", site.metadata["isEncrypted"].toString())
        assertEquals("owner", site.metadata["accessControlList"]!!.jsonObject["requiredSecurityGroup"]!!.jsonPrimitive.content)
        assertFalse("pages" in site.content!!, "sent encrypted")
        assertEquals(
            """{"themeId":"111","tabs":"true","tagLine":"Hello","site":{"version":1,"pages":[{"blocks":[1.50]}]},"siteId":"${site.id}"}""",
            settings().toString(),
        )
        val loaded = repository.load()
        assertEquals(HomepageChoice.Template("posts"), loaded.settings.choice)
        assertEquals("Posts", loaded.siteName)
    }

    @Test
    fun anOwnSiteMadeFromTheTemplateIsUsedAsItIsTheNewestFirst() = repositoryTest { repository ->
        theme("""{"themeId":"222"}""")
        add(7310, """{"name":"Old","template":"posts","site":{"pages":["old"]}}""")
        val own = add(7310, """{"name":"Mine","template":"posts","site":{"pages":["mine"]}}""")
        add(7310, """{"name":"Free","kind":"page","template":"posts"}""")
        add(7310, "not json")
        assertTrue(repository.choose("posts"))
        assertEquals(4, files.count { it.type == 7310 })
        assertEquals("""{"themeId":"222","site":{"pages":["mine"]},"siteId":"${own.id}"}""", settings().toString())
    }

    @Test
    fun aLargeSiteIsKeptInThePayloadAndReadFromIt() = repositoryTest { repository ->
        val large = """{"pages":["${"a".repeat(9000)}"]}"""
        website = { respond("""[{"id":"posts","name":"Posts","picture":"p","site":$large}]""", headers = json) }
        theme("""{"themeId":"222"}""")
        assertTrue(repository.choose("posts"))
        assertFalse("aaaa" in files.single { it.type == 7310 }.payloads.getValue("dflt_key").decodeToString(), "sent encrypted")
        assertEquals(large, settings()["site"].toString())

        files.removeAll { it.type == 77 }
        theme("""{"themeId":"111"}""")
        website = { respond(LIST, headers = json) }
        assertTrue(repository.choose("posts"))
        assertEquals(1, files.count { it.type == 7310 })
        assertEquals(large, settings()["site"].toString())
    }

    @Test
    fun aRetryAfterAnyFailedStepMakesNoSecondSite() = repositoryTest { repository ->
        theme("""{"themeId":"111"}""")
        var fail = "create 7310"
        instead = { call, serve ->
            val answer = serve()
            // The server did it, but its answer is lost.
            if (call == fail) throw IOException("lost")
            answer
        }
        assertFailsWith<Exception> { repository.choose("posts") }
        fail = "save"
        instead = { call, serve -> if (call == fail) refuse("argumentError") else serve() }
        assertFailsWith<Exception> { repository.choose("posts") }
        assertNull(settings()["site"])
        fail = ""
        assertTrue(repository.choose("posts"))
        assertEquals(listOf(JsonPrimitive(files.single { it.type == 7310 }.id.toString())), listOf(settings()["siteId"]))
    }

    @Test
    fun aSiteWhoseLostRequestArrivesLateIsNotMadeTwice() = repositoryTest { repository ->
        theme("""{"themeId":"111"}""")
        var late: (suspend () -> HttpResponseData)? = null
        instead = { call, serve -> if (call == "create 7310") { late = serve; throw IOException("lost") } else serve() }
        assertFailsWith<Exception> { repository.choose("posts") }
        instead = { call, serve -> if (call == "create 7310") late!!(); serve() }
        assertFailsWith<Exception> { repository.choose("posts") }
        instead = { _, serve -> serve() }
        assertTrue(repository.choose("posts"))
        assertEquals(1, files.count { it.type == 7310 })
    }

    @Test
    fun aSiteWithoutPagesIsRefusedBeforeAnythingIsWritten() = repositoryTest { repository ->
        theme("""{"themeId":"111"}""")
        add(7310, """{"name":"Mine","template":"links","site":{"pages":[]}}""")
        assertFailsWith<UnusableSite> { repository.choose("links") }
        assertEquals("""{"themeId":"111"}""", settings().toString())
    }

    @Test
    fun aSaveOfSomethingElseLeavesTheHomepageAsItIs() = repositoryTest { repository ->
        val own = add(7310, """{"name":"Mine","template":"posts","site":{"pages":["changed since"]}}""")
        theme("""{"themeId":"222","site":{"pages":["active"]},"siteId":"${own.id}"}""")
        assertTrue(repository.recolour())
        assertEquals("""{"pages":["active"]}""", settings()["site"].toString())
        assertEquals(1, files.count { it.type == 7310 })
    }

    @Test
    fun theNameOfAnActiveFreePageIsKnown() = repositoryTest { repository ->
        val own = add(7310, """{"name":"My page","kind":"page"}""")
        theme("""{"themeId":"222","site":{"kind":"page","fileId":"${Uuid.random()}"},"siteId":"${own.id}"}""")
        val loaded = repository.load()
        assertEquals(HomepageChoice.Other, loaded.settings.choice)
        assertEquals("My page", loaded.siteName)
        assertTrue("list 7310" !in calls && "open" in calls)
    }

    @Test
    fun anActiveSiteWhoseFileIsGoneOrIsNoSiteIsStillThere() = repositoryTest { repository ->
        for (id in listOf(Uuid.random(), add(7311, """{"name":"Public"}""").id)) {
            files.removeAll { it.type == 77 }
            theme("""{"themeId":"222","site":{"pages":[1]},"siteId":"$id"}""")
            val loaded = repository.load()
            assertEquals(HomepageChoice.Other, loaded.settings.choice)
            assertNull(loaded.siteName)
        }
    }

    private fun publicFiles() = files.count { it.type == 7311 || it.type == 7313 }

    private fun freePageIsActive() {
        add(7313)
        val page = add(7311)
        add(7312)
        theme("""{"themeId":"222","site":{"kind":"page","fileId":"${page.id}"},"siteId":"${Uuid.random()}"}""")
    }

    @Test
    fun aFormerFreePagesPublicFilesGoForGoodAfterTheSave() = repositoryTest { repository ->
        freePageIsActive()
        files.forEach { it.created = NOW }
        calls.clear()
        assertTrue(repository.choose("posts"))
        assertEquals(0, publicFiles())
        assertEquals(1, files.count { it.type == 7312 }, "what the owner saved stays")
        assertEquals(listOf("save", "list 7311+7313", "list 77", "delete"), calls.dropWhile { it != "save" })
    }

    @Test
    fun aFreePageTheSettingsStillNameStays() = repositoryTest { repository ->
        freePageIsActive()
        assertTrue(repository.recolour())
        val theme = repository.load()
        assertEquals(HomepageSaveResult.Saved, repository.save(theme, theme.settings.copy(choice = HomepageChoice.Off), null))
        assertTrue(repository.deleteFormerPage(repository.load()))
        assertEquals("0", settings()["themeId"]!!.jsonPrimitive.content)
        assertEquals(2, publicFiles())
        assertTrue("delete" !in calls && "list 7311+7313" !in calls)
    }

    @Test
    fun aFreePageActivatedWhileTheFilesAreListedStays() = repositoryTest { repository ->
        freePageIsActive()
        instead = { call, serve ->
            serve().also {
                if (call == "list 7311+7313") {
                    files.removeAll { it.type == 77 }
                    theme("""{"themeId":"222","site":{"kind":"page","fileId":"x"}}""")
                }
            }
        }
        assertTrue(repository.choose("posts"))
        assertEquals(2, publicFiles())
    }

    @Test
    fun aSaveThatIsRefusedOrFailsDeletesNothing() = repositoryTest { repository ->
        freePageIsActive()
        val before = settings()
        val theme = repository.load()
        files.single { it.type == 77 }.versionTag = Uuid.random()
        assertEquals(HomepageSaveResult.ChangedElsewhere, repository.save(theme, theme.settings.copy(choice = HomepageChoice.Template("posts")), repository.templates().first()))
        instead = { call, serve -> if (call == "save") refuse("argumentError") else serve() }
        assertFailsWith<Exception> { repository.choose("posts") }
        assertEquals(before, settings())
        assertEquals(2, publicFiles())
        assertTrue("delete" !in calls && "list 7311+7313" !in calls)
    }

    @Test
    fun aDeletionThatFailsLeavesTheSaveAsItIsAndTheNextOneTriesAgain() = repositoryTest { repository ->
        freePageIsActive()
        for (broken in listOf("list 7311+7313", "delete")) {
            instead = { call, serve -> if (call == broken) refuse("unknown", HttpStatusCode.InternalServerError) else serve() }
            assertEquals(HomepageSaveResult.FormerPageLeft, if (broken == "delete") repository.saveColours() else repository.saveTemplate("posts"), broken)
            assertEquals(2, publicFiles())
        }
        assertNotEquals<Any?>(null, settings()["siteId"])
        instead = { _, serve -> serve() }
        val theme = repository.load()
        assertEquals(HomepageSaveResult.Saved, repository.save(theme, theme.settings.copy(colours = DefaultColours), null))
        assertEquals(0, publicFiles())
    }

    @Test
    fun openingDeletesWhatIsLeftOfAFormerPageButNothingNew() = repositoryTest { repository ->
        val old = listOf(add(7311), add(7313))
        val new = add(7313).also { it.created = NOW - HOUR / 2 }
        theme("""{"themeId":"222"}""")
        val theme = repository.load()
        calls.clear()
        assertTrue(repository.deleteFormerPage(theme))
        assertEquals(listOf("list 7311+7313", "list 77", "delete"), calls)
        assertEquals(listOf(new), files.filter { it.type != 77 })
        assertTrue(old.none { it in files })
    }

    @Test
    fun openingLeavesAPageMadeActiveMeanwhile() = repositoryTest { repository ->
        add(7311)
        theme("""{"themeId":"222"}""")
        val theme = repository.load()
        files.removeAll { it.type == 77 }
        theme("""{"themeId":"222","site":{"kind":"page","fileId":"x"}}""")
        assertTrue(repository.deleteFormerPage(theme))
        assertEquals(1, publicFiles())
    }

    @Test
    fun aCleanUpThatFailsAnywhereIsTold() = repositoryTest { repository ->
        val kept = listOf(add(7311), add(7313))
        theme("""{"themeId":"222"}""")
        val theme = repository.load()
        for (broken in listOf("list 77", "delete")) {
            instead = { call, serve -> if (call == broken) refuse("unknown", HttpStatusCode.InternalServerError) else serve() }
            assertFalse(repository.deleteFormerPage(theme), broken)
        }
        instead = { call, serve -> if ("7311" in call) refuse("unknown", HttpStatusCode.InternalServerError) else serve() }
        assertTrue(repository.deleteFormerPage(theme), "there may never have been a free page")
        assertEquals(HomepageSaveResult.Saved, repository.saveColours())
        instead = { _, serve -> serve() }
        refused[kept[0].id] = "versionTagMismatch"
        assertFalse(repository.deleteFormerPage(theme))
        assertEquals(1, publicFiles())
        refused[kept[0].id] = "fileNotFound"
        assertTrue(repository.deleteFormerPage(theme))
    }

    @Test
    fun aFileWithoutAVersionIsLeftAndTheOthersGo() = repositoryTest { repository ->
        val left = add(7313).also { it.hasVersion = false }
        add(7311)
        theme("""{"themeId":"222"}""")
        assertFalse(repository.deleteFormerPage(repository.load()))
        assertEquals(listOf(left), files.filter { it.type != 77 })
    }

    @Test
    fun aSaveThatReplacesNoFreePageLeavesNewPublicFiles() = repositoryTest { repository ->
        add(7311).created = NOW - HOUR / 2
        add(7313)
        theme("""{"themeId":"222"}""")
        assertTrue(repository.choose("posts"))
        assertEquals(1, publicFiles())
    }

    @Test
    fun aSaveOverAFreePageThatMayHaveLandedCleansUpToo() = repositoryTest { repository ->
        freePageIsActive()
        // It didn't land, and still can: the free page is the homepage.
        instead = { call, serve -> if (call == "save") throw IOException("lost") else serve() }
        assertTrue(assertFailsWith<FormerPageMayBeLeft> { repository.choose("posts") }.lostConnection())
        assertEquals(2, publicFiles())

        // It landed, and nothing answers after it.
        var isLost = false
        instead = { call, serve ->
            if (isLost) throw IOException("lost")
            serve().also { if (call == "save") { isLost = true; throw IOException("lost") } }
        }
        assertTrue(assertFailsWith<FormerPageMayBeLeft> { repository.choose("posts") }.lostConnection())
        assertEquals(2, publicFiles())

        // It landed, and only its answer is lost.
        files.removeAll { it.type in listOf(77, 7311, 7313) }
        freePageIsActive()
        files.forEach { it.created = NOW }
        instead = { call, serve -> serve().also { if (call == "save") throw IOException("lost") } }
        assertFailsWith<NetworkException> { repository.choose("posts") }
        assertEquals(0, publicFiles())
    }

    /** As a file whose content the key doesn't open. */
    private suspend fun Stored.undecryptable() {
        val locked = EncryptedKeyHeader.encryptKeyHeaderAes(KeyHeader.newRandom16(), ByteArray(16) { 9 }, SecureByteArray(sharedSecret.copyOf()))
        header = Json.parseToJsonElement("""{"encryptionVersion":1,"iv":"${Base64.encode(locked.iv)}","encryptedAesKey":"${Base64.encode(locked.encryptedAesKey)}"}""").jsonObject
        val appData = metadata["appData"]!!.jsonObject + ("content" to JsonPrimitive(Base64.encode(ByteArray(15))))
        metadata = JsonObject(metadata + mapOf("isEncrypted" to JsonPrimitive(true), "appData" to JsonObject(appData)))
    }

    @Test
    fun settingsThatCannotBeDecryptedAreNotEmptyOnes() = repositoryTest { repository ->
        add(7311)
        val stored = theme("""{"themeId":"222"}""")
        val theme = repository.load()
        stored.undecryptable()
        assertFalse(repository.deleteFormerPage(theme))
        assertEquals(1, publicFiles())
        assertFailsWith<IllegalStateException> { repository.load() }
    }

    @Test
    fun anOwnSiteThatCannotBeDecryptedIsNotTakenForNone() = repositoryTest { repository ->
        theme("""{"themeId":"111"}""")
        add(7310).undecryptable()
        assertFailsWith<UnreadableSites> { repository.choose("posts") }
        assertEquals(1, files.count { it.type == 7310 })
    }

    @Test
    fun anotherSiteWhoseKeyIsDamagedIsNamedAsTheReason() = repositoryTest { repository ->
        theme("""{"themeId":"111"}""")
        add(7310, """{"name":"Mine","template":"posts","site":{"pages":[1]}}""")
        val damaged = add(7310)
        damaged.metadata = JsonObject(damaged.metadata + ("isEncrypted" to JsonPrimitive(true)))
        assertFailsWith<UnreadableSites> { repository.choose("posts") }
        assertEquals("""{"themeId":"111"}""", settings().toString())
    }

    @Test
    fun anActiveSiteWhoseKeyIsDamagedOnlyMissesItsName() = repositoryTest { repository ->
        val own = add(7310, """{"name":"Mine","template":"posts"}""")
        own.metadata = JsonObject(own.metadata + ("isEncrypted" to JsonPrimitive(true)))
        theme("""{"themeId":"222","site":{"pages":[1]},"siteId":"${own.id}"}""")
        val loaded = repository.load()
        assertEquals(HomepageChoice.Other, loaded.settings.choice)
        assertNull(loaded.siteName)
    }

    @Test
    fun theSiteThatWasActiveIsUsedAgainBeforeANewerOne() = repositoryTest { repository ->
        val own = add(7310, """{"name":"Mine","template":"posts","site":{"pages":["mine"]}}""")
        add(7310, """{"name":"Newer","template":"posts","site":{"pages":["newer"]}}""")
        theme("""{"themeId":"0","site":{"pages":["was"]},"siteId":"${own.id}"}""")
        assertTrue(repository.choose("posts"))
        assertEquals("""{"themeId":"222","site":{"pages":["mine"]},"siteId":"${own.id}"}""", settings().toString())
    }

    @Test
    fun anOwnSiteThatCannotBeReadIsNotTakenForNone() = repositoryTest { repository ->
        theme("""{"themeId":"111"}""")
        val damaged = add(7310, "not json")
        assertFailsWith<UnreadableSites> { repository.choose("posts") }

        files.remove(damaged)
        grant = grant(driveKey = ByteArray(16) { 4 })
        val locked = EncryptedKeyHeader.encryptKeyHeaderAes(KeyHeader.newRandom16(), ByteArray(16) { 9 }, SecureByteArray(ByteArray(16) { 5 }))
        add(7310).apply {
            metadata = JsonObject(metadata + ("isEncrypted" to JsonPrimitive(true)))
            header = Json.parseToJsonElement("""{"encryptionVersion":1,"type":"zkDrive","iv":"${Base64.encode(locked.iv)}","encryptedAesKey":"${Base64.encode(locked.encryptedAesKey)}"}""").jsonObject
        }
        assertFailsWith<UnreadableSites> { repository.choose("posts") }
        assertEquals("""{"themeId":"111"}""", settings().toString())
        assertEquals(1, files.count { it.type == 7310 })
    }

    @Test
    fun aDamagedOwnSiteCannotBeUsed() = repositoryTest { repository ->
        theme("""{"themeId":"111"}""")
        add(7310, """{"name":"Mine","template":"posts"}""").payloads["dflt_key"] = """{"site":{"pa""".encodeToByteArray()
        assertFailsWith<UnusableSite> { repository.choose("posts") }
        assertEquals("""{"themeId":"111"}""", settings().toString())
    }

    @Test
    fun aFirstSaveNextToSettingsMadeElsewhereWritesNothing() = repositoryTest { repository ->
        val theme = repository.load()
        assertNull(theme.file)
        theme("""{"themeId":"111"}""")
        assertEquals(HomepageSaveResult.ChangedElsewhere, repository.save(theme, theme.settings.copy(choice = HomepageChoice.Template("posts")), repository.templates().first()))
        assertEquals(1, files.size)
    }

    private companion object {
        val DRIVE = SystemDriveConstants.homePageConfigDrive.alias
        const val LIST = """[
            {"id":"posts","name":"Posts","picture":"posts.webp","site":{"version":1,"pages":[{"blocks":[1.50]}]}},
            {"id":"links","name":"Links","picture":"links.webp","site":{"version":1,"pages":[{"blocks":[]}]}},
            {"id":"business","name":"Small business","picture":"business.webp","example":true,"site":{"version":1,"pages":[{}]}}
        ]"""
        const val HOUR = 60 * 60 * 1000L
        const val NOW = 1_800_000_000_000L

        /** With a [driveKey] the drive is zero-knowledge. */
        fun grant(driveKey: ByteArray? = null) = """{"caller":{"odinId":"frodo.test","securityLevel":"app"},"permissionContext":{"permissionGroups":[{"driveGrants":[{
            "permissionedDrive":{"drive":{"alias":"$DRIVE","type":"${SystemDriveConstants.homePageConfigDrive.type}"},"permission":"readWrite"},
            "isZeroKnowledge": ${driveKey != null}${driveKey?.let { ""","zkAppKeyEncryptedStorageKey":"${Base64.encode(runBlocking { ZkLock.lock(it, APP_KEY) })}"""" }.orEmpty()}}]}]}}"""
        val APP_KEY = ByteArray(16) { 3 }
    }
}
