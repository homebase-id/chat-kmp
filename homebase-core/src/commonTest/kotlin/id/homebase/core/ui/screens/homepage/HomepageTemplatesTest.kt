package id.homebase.core.ui.screens.homepage

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.common.OdinId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class HomepageTemplatesTest {
    private val frodo = OdinId("frodo.test")

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun template(text: String) = HomepageTemplate("posts", "Posts", "x", coverPhoto = true, json("""{"version":1,"pages":[{"text":"$text"}]}"""))

    @Test
    fun theExamplesAreNotOffered() {
        val offered = homepageTemplates(
            """[{"id":"posts","name":"Posts","picture":"posts.webp","coverPhoto":true,"site":{"pages":[1.50]}},
                {"id":"links","name":"Links","picture":"links.webp","site":{},"example":false,"later":1},
                {"id":"business","name":"Small business","picture":"business.webp","site":{},"example":true}]""",
            frodo,
        )
        assertEquals(listOf("posts", "links"), offered.map { it.id })
        assertEquals(HomepageTemplate("posts", "Posts", "https://frodo.test/homepage-templates/posts.webp", coverPhoto = true, json("""{"pages":[1.50]}""")), offered.first())
        assertFalse(offered.last().coverPhoto)
    }

    @Test
    fun aPageInsteadOfTheListIsNoList() {
        assertFailsWith<NoTemplates> { homepageTemplates("<!doctype html>", frodo) }
        assertFailsWith<NoTemplates> { homepageTemplates("{}", frodo) }
    }

    @Test
    fun anEntryThatDoesNotFitLeavesTheOthers() {
        val odd = """{"id":"free","name":"Free","kind":"page"},{"id":1,"name":"x","picture":"p","site":"text"},"what",null"""
        val posts = """{"id":"posts","name":"Posts","picture":"posts.webp","site":{"pages":[1]}}"""
        assertEquals(listOf("posts"), homepageTemplates("[$odd,$posts]", frodo).map { it.id })
        for (list in listOf("[]", "[$odd]", """[{"id":"a","name":"A","picture":"a","site":{},"example":true}]""")) {
            assertFailsWith<NoTemplates>(list) { homepageTemplates(list, frodo) }
        }
    }

    @Test
    fun thePreviewOpensTheWebsiteWithTheTemplate() {
        assertEquals("https://frodo.test/?view=site", frodo.homepageSiteUrl())
        assertEquals("https://frodo.test/home-preview?site=posts", frodo.homepagePreviewUrl("posts"))
        assertEquals("https://frodo.test/home-preview?site=a%26b%20c", frodo.homepagePreviewUrl("a&b c"))
    }

    @Test
    fun aNewSiteIsPrivateAndNamesItsTemplate() {
        val template = template("hi")
        val id = Uuid.random()
        val new = newSite(template, id)
        assertNull(new.overflow)
        assertTrue(new.metadata.isEncrypted)
        assertFalse(new.metadata.allowDistribution)
        assertEquals("owner", new.metadata.accessControlList?.requiredSecurityGroup)
        assertEquals<Any?>(7310 to id, new.metadata.appData.fileType to new.metadata.appData.uniqueId)
        assertEquals("""{"name":"Posts","template":"posts","site":${template.site}}""", new.metadata.appData.content)
    }

    @Test
    fun aSiteTooBigForTheHeaderGoesInThePayload() {
        val template = template("a".repeat(9000))
        val new = newSite(template, Uuid.random())
        assertEquals("""{"name":"Posts","template":"posts"}""", new.metadata.appData.content)
        assertEquals("""{"site":${template.site}}""", new.overflow)
    }

    @Test
    fun anOwnSiteIsReadFromItsHeader() {
        fun read(content: String?) = ownSite(
            HomebaseFile(
                fileId = Uuid.random(),
                driveId = Uuid.random(),
                serverFileIsEncrypted = true,
                fileState = FileState.Active,
                fileSystemType = FileSystemType.Standard,
                keyHeader = KeyHeader.empty(),
                fileMetadata = FileMetadata(appData = AppFileMetaData(content = content)),
                serverMetadata = ServerMetadata(),
            ),
        )?.let { it.name to it.template }
        assertEquals<Any?>("Mine" to "posts", read("""{"name":"Mine","template":"posts"}"""))
        assertEquals<Any?>(null to null, read("""{"name":" "}"""))
        assertEquals<Any?>("Free" to null, read("""{"name":"Free","kind":"page","template":"posts"}"""))
        assertNull(read("not json"))
        assertNull(read(null))
    }

    @Test
    fun aSiteWithoutPagesIsToldApart() {
        assertTrue(json("""{"pages":[{}]}""").hasPages())
        listOf("{}", """{"pages":[]}""", """{"pages":1}""").forEach { assertFalse(json(it).hasPages(), it) }
    }

    @Test
    fun onlyAFreePageHasPublicFilesInUse() {
        fun names(site: String) = json("""{"site":$site}""").namesFreePage()
        assertTrue(names("""{"kind":"page","fileId":"x"}"""))
        assertFalse(names("""{"pages":[{}]}"""))
        assertFalse(json("""{"themeId":"222"}""").namesFreePage())
    }
}
