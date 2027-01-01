package id.homebase.core.ui.screens.homepage

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.serialization.Base64Bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class HomepageChangeTest {
    private val thumb = EmbeddedThumb(pixelWidth = 20, pixelHeight = 10, contentType = "image/webp", content = Base64Bytes(byteArrayOf(1)))

    private val stored = """
        {"id":"0a0a0a0a-0000-0000-0000-000000000001","profileId":"ec83345a-f6a7-47d4-404e-f8b0f8844caa",
         "type":"8f7eb1c3-2fc7-2c0a-bf0c-ee09be588f26","priority":1000,"sectionId":"ce23fd9d-07e1-2673-9c13-2210d5ae189b","later":7,
         "data":{"isProtected":true,"themeId":"222","headerImageKey":"headr_key","favicon":{"fileKey":"fvcn_key"},"tabs":"true",
                 "tabsOrder":["Links","Posts","About","Connections"],"tagLine":"Hello","leadText":[{"type":"p","children":[{"text":"me"}]}],
                 "cardDesign":"poster","colors":{"name":"Custom","id":"custom","extra":1,"light":{"button":"1 2 3"},"dark":{}}}}
    """.trimIndent()

    private fun theme(json: String = stored, payloads: List<String> = listOf("headr_key", "fvcn_key"), group: String = "anonymous", encrypted: Boolean = false, template: String? = null): HomepageTheme {
        val attribute = Json.parseToJsonElement(json).jsonObject
        val file = HomebaseFile(
            fileId = Uuid.random(),
            driveId = SystemDriveConstants.homePageConfigDrive.alias,
            serverFileIsEncrypted = encrypted,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            keyHeader = KeyHeader.empty(),
            fileMetadata = FileMetadata(
                versionTag = VERSION,
                appData = AppFileMetaData(uniqueId = Uuid.random(), tags = listOf(THEME_ATTRIBUTE_TYPE), groupId = Uuid.random(), previewThumbnail = thumb),
                payloads = payloads.map { PayloadDescriptor(key = it) },
            ),
            serverMetadata = ServerMetadata(accessControlList = AccessControlList(requiredSecurityGroup = group)),
        )
        return HomepageTheme(file, attribute, homepageSettings(attribute.data(), template) { null })
    }

    private fun HomepageChange.sent(): JsonObject = Json.parseToJsonElement(checkNotNull(metadata.appData.content ?: overflow)).jsonObject

    @Test
    fun aSaveWithoutChangesSendsBackExactlyWhatWasStored() {
        val theme = theme()
        val change = homepageChange(theme, theme.settings)
        assertEquals(theme.attribute, change.sent())
        assertEquals(emptyList(), change.images.map { it.first })
        assertEquals(emptyList(), change.removed)
    }

    @Test
    fun onlyTheEditedFieldChanges() {
        val theme = theme()
        val sent = homepageChange(theme, theme.settings.copy(colours = PinkColours)).sent()
        assertEquals(theme.attribute - "data", sent - "data")
        assertEquals(theme.attribute.data() - "colors", sent.data() - "colors")
        assertEquals(JsonPrimitive("pink-madness"), (sent.data()["colors"] as JsonObject)["id"])
    }

    @Test
    fun everyFieldIsWrittenAsTheConsoleReadsIt() {
        val theme = theme()
        val data = homepageChange(
            theme,
            theme.settings.copy(choice = HomepageChoice.Off, favicon = HomepageFavicon.Emoji("🏡"), colours = PinkColours),
        ).sent().data()
        assertEquals(JsonPrimitive("0"), data["themeId"])
        assertEquals("""{"emoji":"🏡"}""", data["favicon"].toString())
        assertEquals(JsonPrimitive("pink-madness"), (data["colors"] as JsonObject)["id"])
    }

    @Test
    fun theHeaderKeepsItsIdsAccessVersionAndPreview() {
        val theme = theme(group = "connected", encrypted = true)
        val metadata = homepageChange(theme, theme.settings.copy(favicon = HomepageFavicon.Emoji("x"))).metadata
        val app = checkNotNull(theme.file).fileMetadata.appData
        assertEquals(VERSION, metadata.versionTag)
        assertEquals("connected", metadata.accessControlList?.requiredSecurityGroup)
        assertTrue(metadata.isEncrypted)
        assertEquals(listOf<Any?>(app.uniqueId, app.groupId, app.tags, thumb), metadata.appData.let { listOf<Any?>(it.uniqueId, it.groupId, it.tags, it.previewThumbnail) })
    }

    @Test
    fun aPickedImageGoesUnderTheConsolesKeyAndTheOtherStays() {
        val theme = theme()
        val change = homepageChange(theme, theme.settings.copy(photo = HomepageImage.Picked(byteArrayOf(1))))
        assertEquals(listOf("headr_key"), change.images.map { it.first })
        assertEquals(theme.attribute, change.sent())
        assertEquals(emptyList(), change.removed)
    }

    @Test
    fun aRemovedImageTakesItsPayloadAndPreviewWithIt() {
        val theme = theme()
        val change = homepageChange(theme, theme.settings.copy(photo = null, favicon = null))
        assertEquals(setOf("headr_key", "fvcn_key"), change.removed.toSet())
        assertNull(change.metadata.appData.previewThumbnail)
        assertFalse("headerImageKey" in change.sent().data())
        assertFalse("favicon" in change.sent().data())
    }

    @Test
    fun contentTooBigForTheHeaderGoesInThePayloadAndBack() {
        val long = theme(stored.replace("\"me\"", "\"${"a".repeat(9000)}\""), payloads = listOf("dflt_key"))
        val big = homepageChange(long, long.settings.copy(favicon = HomepageFavicon.Emoji("x")))
        assertNull(big.metadata.appData.content)
        assertEquals("""{"emoji":"x"}""", big.sent().data()["favicon"].toString())
        assertEquals(emptyList(), big.removed)

        val short = theme(payloads = listOf("dflt_key"))
        val small = homepageChange(short, short.settings.copy(favicon = HomepageFavicon.Emoji("x")))
        assertNull(small.overflow)
        assertEquals(listOf("dflt_key"), small.removed)
    }

    @Test
    fun theFirstSaveMakesTheAttributeAsTheConsoleDoes() {
        val none = HomepageTheme(null, newThemeAttribute(), homepageSettings(JsonObject(emptyMap()), null) { null })
        val change = homepageChange(none, none.settings.copy(choice = POSTS), SITE)
        val app = change.metadata.appData
        assertEquals("""{"isProtected":true,"themeId":"222","site":${SITE.site},"siteId":"${SITE.fileId}"}""", change.sent().data().toString())
        assertEquals("anonymous", change.metadata.accessControlList?.requiredSecurityGroup)
        assertFalse(change.metadata.isEncrypted)
        assertEquals<Int?>(77, app.fileType)
        assertEquals(listOf<Uuid?>(THEME_ATTRIBUTE_TYPE, app.groupId, SystemDriveConstants.homePageConfigDrive.alias, app.uniqueId), app.tags.orEmpty())
    }

    private fun data(vararg fields: Pair<String, String>) = theme().attribute.data() + fields.associate { (key, json) -> key to Json.parseToJsonElement(json) }

    private fun theme(data: Map<String, JsonElement>, template: String? = null) =
        theme(JsonObject(theme().attribute + ("data" to JsonObject(data))).toString(), template = template)

    @Test
    fun aTemplateChosenFromAnOldLayoutSetsTheSiteAndLeavesAllOfTheLayout() {
        val theme = theme(data("themeId" to "\"111\""))
        assertEquals(HomepageChoice.Other, theme.settings.choice)
        val sent = homepageChange(theme, theme.settings.copy(choice = POSTS, colours = PinkColours), SITE).sent().data()
        assertEquals(SITE.site, sent["site"])
        assertEquals(JsonPrimitive(SITE.fileId.toString()), sent["siteId"])
        val changed = setOf("site", "siteId", "colors")
        assertEquals(theme.attribute.data() - changed, sent - changed)
    }

    @Test
    fun offLeavesTheSiteAndATemplateChosenWhileItIsOffTurnsItOn() {
        val stored = data("site" to """{"pages":[1]}""", "siteId" to "\"${Uuid.random()}\"", "themeId" to "\"333\"")
        val on = theme(stored, template = "links")
        assertEquals(HomepageChoice.Template("links"), on.settings.choice)
        val off = homepageChange(on, on.settings.copy(choice = HomepageChoice.Off)).sent().data()
        assertEquals(stored + ("themeId" to JsonPrimitive("0")), off)

        for (themeId in listOf("\"0\"", "\"\"", "null")) {
            val theme = theme(stored + ("themeId" to Json.parseToJsonElement(themeId)), template = "links")
            assertEquals(HomepageChoice.Off, theme.settings.choice)
            val sent = homepageChange(theme, theme.settings.copy(choice = POSTS), SITE).sent().data()
            assertEquals(listOf(JsonPrimitive("222"), SITE.site, JsonPrimitive(SITE.fileId.toString())), listOf("themeId", "site", "siteId").map { sent[it] })
        }
    }

    @Test
    fun aSiteNotMadeFromATemplateIsAnotherPageAndStaysWhenSomethingElseIsSaved() {
        val theme = theme(data("site" to """{"kind":"page","fileId":"x"}""", "siteId" to "\"${Uuid.random()}\""))
        assertEquals(HomepageChoice.Other, theme.settings.choice)
        val sent = homepageChange(theme, theme.settings.copy(colours = PinkColours)).sent().data()
        assertEquals(theme.attribute.data() - "colors", sent - "colors")
    }

    @Test
    fun onlyASiteThatIsThereIsActive() {
        val id = Uuid.random()
        fun active(vararg fields: Pair<String, JsonElement>) = JsonObject(fields.toMap()).activeSiteId()
        assertEquals(id, active("site" to SITE.site, "siteId" to JsonPrimitive(id.toString())))
        assertNull(active("siteId" to JsonPrimitive(id.toString())))
        assertNull(active("site" to SITE.site, "siteId" to JsonPrimitive("gone")))
    }

    private fun stored(group: String, priority: Int) =
        theme(stored.replace("1000", "$priority"), group = group).let { checkNotNull(it.file) to it.attribute }

    private suspend fun shown(newestFirst: List<Pair<HomebaseFile, JsonObject>>, unreadable: Set<HomebaseFile> = emptySet()) =
        shownTheme(newestFirst.map { it.first }) { file ->
            check(file !in unreadable) { "no content" }
            newestFirst.first { it.first === file }.second
        }

    @Test
    fun theNewestPublicSettingsAreTheOnesVisitorsSee() = runTest {
        val newest = stored("Anonymous", 1000)
        val hidden = stored("connected", 1)
        assertEquals(newest, shown(listOf(hidden, newest, stored("anonymous", 10)), unreadable = setOf(hidden.first)))
        assertNull(shown(emptyList()))
    }

    @Test
    fun withNoPublicSettingsTheLowestPriorityOfThoseThatCanBeRead() = runTest {
        val broken = stored("connected", 1)
        val lowest = stored("connected", 5)
        assertEquals(lowest, shown(listOf(broken, stored("owner", 9), lowest), unreadable = setOf(broken.first)))
        assertFailsWith<IllegalStateException> { shown(listOf(broken), unreadable = setOf(broken.first)) }
    }

    @Test
    fun aPickedImageIsTypedByItsBytesElseByThePlatform() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(16)
        assertEquals("image/png", HomepageImage.Picked(png, "image/jpeg").contentType)
        assertEquals("image/svg+xml", HomepageImage.Picked("<svg/>".encodeToByteArray(), "image/svg+xml").contentType)
    }

    @Test
    fun anImageThisDeviceCannotDecodeIsRefused() {
        fun payload(type: String, preview: EmbeddedThumb?) = PayloadFile(key = PHOTO_PAYLOAD_KEY, filePath = "p", contentType = type, previewThumbnail = preview)
        assertFailsWith<UnreadableImage> { listOf(payload("image/heic", null)).requireReadable() }
        listOf(payload("image/webp", thumb), payload("image/svg+xml", null)).requireReadable()
    }

    @Test
    fun customStartsFromTheDefaultColoursTheSiteShowsNotTheOlderStoredOnes() {
        val old = HomepageColours(DefaultColours.id, "Default", light = mapOf("button" to "99 101 241"), dark = emptyMap())
        assertEquals(DefaultColours.light, old.asCustom().light)
        assertEquals(PinkColours.light, PinkColours.asCustom().light)
    }

    @Test
    fun coloursGoToHexAndBack() {
        assertEquals("#2C58C3", rgbToHex("44 88 195"))
        assertEquals("44 88 195", hexToRgb("#2C58C3"))
        assertNull(rgbToHex("44 88"))
        assertNull(rgbToHex("44 88 300"))
        val custom = DefaultColours.asCustom().with(HomepageColour.Button, inDark = true, hex = "#000000")
        assertEquals("0 0 0", custom.dark["button"])
        assertEquals(DefaultColours.light, custom.light)
        assertEquals("#2C58C3", HomepageColours("custom", "Custom", emptyMap(), emptyMap()).hex(HomepageColour.Button, inDark = false))
    }

    private companion object {
        val POSTS = HomepageChoice.Template("posts")
        val SITE = ActiveSite(Uuid.parse("0a0a0a0a-0000-0000-0000-0000000000aa"), Json.parseToJsonElement("""{"version":1,"pages":[{"blocks":[]}]}""").jsonObject)
        val VERSION = Uuid.parse("0a0a0a0a-0000-0000-0000-0000000000ff")
    }
}
