package id.homebase.core.ui.screens.card

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class PeerCardPayloadTest {

    private val odinId = "frodo.dotyou.cloud"
    private val profileDrive = SystemDriveConstants.profileDrive.alias

    // As a peer query returns it: no server metadata, so no ACL.
    private fun file(fileType: Int, content: String? = null, payloads: List<PayloadDescriptor>? = null, fileId: Uuid = Uuid.random()) = HomebaseFile(
        fileId = fileId,
        driveId = profileDrive,
        fileState = FileState.Active,
        fileSystemType = FileSystemType.Standard,
        keyHeader = KeyHeader.empty(),
        fileMetadata = FileMetadata(
            versionTag = Uuid.random(),
            payloads = payloads,
            appData = AppFileMetaData(uniqueId = Uuid.random(), fileType = fileType, content = content),
        ),
        serverMetadata = ServerMetadata(),
    )

    private fun attribute(type: String, data: Map<String, JsonElement>, priority: Int = 0, payloads: List<PayloadDescriptor>? = null) = file(
        ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE,
        buildJsonObject {
            put("type", type)
            put("priority", priority)
            put("data", JsonObject(data))
        }.toString(),
        payloads,
    )

    private fun cardAttribute(design: String, priority: Int, label: String? = null, overrides: CardOverrides = CardOverrides.EMPTY) =
        attribute(
            ProfileAttributeTypes.PROFILE_CARD,
            buildMap {
                put("design", JsonPrimitive(design))
                label?.let { put("label", JsonPrimitive(it)) }
                if (!overrides.isEmpty()) put("overrides", overrides.toJson())
            },
            priority,
        )

    private val name = attribute(ProfileAttributeTypes.NAME, mapOf(ProfileAttributeTypes.KEY_GIVEN_NAME to JsonPrimitive("Frodo")))

    @Test
    fun theCircleCardTheViewerCanReadIsShownWithEveryAttributeItSent() = runTest {
        val payload = peerCard(
            odinId,
            listOf(name, cardAttribute(CardDesign.POSTER, PUBLIC_CARD_PRIORITY), cardAttribute(CardDesign.DOSSIER, 20, label = "Friends")),
            CardSiteDefaults(design = CardDesign.BOARD, tagLine = "There and back"),
            SentCard(circleId = "friends"),
        ) { _, _ -> null }.payload

        assertEquals(CardDesign.DOSSIER, payload.design)
        assertEquals("circle", payload.audience?.kind)
        assertEquals("Frodo", payload.data.firstName)
        assertEquals(odinId, payload.data.odinId)
    }

    @Test
    fun withNoCardTheSiteDesignIsUsed() = runTest {
        val payload = peerCard(odinId, listOf(name), CardSiteDefaults(design = CardDesign.COLLAGE), SentCard(null)) { _, _ -> null }.payload

        assertEquals(CardDesign.COLLAGE, payload.design)
        assertEquals("public", payload.audience?.kind)
        assertNull(payload.overrides)
    }

    @Test
    fun photosAreReadFromTheOwnersProfileDrive() = runTest {
        val photo = attribute(
            ProfileAttributeTypes.PHOTO,
            mapOf(ProfileAttributeTypes.KEY_PROFILE_IMAGE to JsonPrimitive("prfl_pic")),
            payloads = listOf(PayloadDescriptor(key = "prfl_pic", contentType = "image/jpeg")),
        )
        val ownFileId = Uuid.random()
        val ownPhoto = file(CARD_PHOTO_FILE_TYPE, payloads = listOf(PayloadDescriptor(key = CARD_PHOTO_KEY, contentType = "image/jpeg")), fileId = ownFileId)
        val card = cardAttribute(CardDesign.POSTER, PUBLIC_CARD_PRIORITY, overrides = CardOverrides(ownPhoto = CardOwnPhoto(ownFileId.toString(), CARD_PHOTO_KEY)))
        val read = mutableListOf<Pair<Uuid, String>>()

        val payload = peerCard(odinId, listOf(name, photo, card, ownPhoto), CardSiteDefaults(), SentCard(null)) { drive, image ->
            read += drive to image.payloadKey
            "data:${image.payloadKey}"
        }.payload

        assertEquals(setOf(profileDrive to "prfl_pic", profileDrive to CARD_PHOTO_KEY), read.toSet())
        assertEquals("data:prfl_pic", payload.data.photo?.src)
        assertEquals("data:$CARD_PHOTO_KEY", payload.data.own?.src)
    }

    @Test
    fun aPublicCardShowsNothingOnlyTheReadersCirclesMaySee() = runTest {
        val circleOnly = attribute(ProfileAttributeTypes.NAME, mapOf(ProfileAttributeTypes.KEY_GIVEN_NAME to JsonPrimitive("Mr. Underhill")))
            .copy(serverFileIsEncrypted = true)
        val card = cardAttribute(CardDesign.POSTER, PUBLIC_CARD_PRIORITY)

        val payload = peerCard(odinId, listOf(circleOnly, name, card), CardSiteDefaults(), SentCard(null)) { _, _ -> null }.payload

        assertEquals("Frodo", payload.data.firstName)
    }

    @Test
    fun thePublicCardShowsThePublicDetailNotTheOneForAnyoneWithHomebase() = runTest {
        fun status(text: String, priority: Int) = attribute(ProfileAttributeTypes.STATUS, mapOf(ProfileAttributeTypes.KEY_STATUS to JsonPrimitive(text)), priority)
        val everyone = status("Wandering", 10)
        val homebaseOnly = status("In Bree tonight", 1)
        suspend fun headline(sent: SentCard, publicFiles: Set<Uuid>?) =
            peerCard(odinId, listOf(everyone, homebaseOnly), CardSiteDefaults(), sent, publicFiles) { _, _ -> null }.payload.data.headline

        assertEquals("Wandering", headline(SentCard(null), setOf(everyone.fileId)))
        assertEquals("In Bree tonight", headline(SentCard("friends", Uuid.random()), setOf(everyone.fileId)))
        assertEquals("In Bree tonight", headline(SentCard(null), publicFiles = null))
    }

    @Test
    fun aLinkWithItsOwnPictureKeepsIt() = runTest {
        val photo = file(LINK_THUMB_FILE_TYPE, payloads = listOf(PayloadDescriptor(key = LINK_THUMB_KEY, contentType = "image/jpeg")))
        val link = attribute(
            ProfileAttributeTypes.LINK,
            mapOf(
                ProfileAttributeTypes.KEY_LINK_TEXT to JsonPrimitive("Map of the Shire"),
                ProfileAttributeTypes.KEY_LINK_TARGET to JsonPrimitive("https://example.com/map"),
                ProfileAttributeTypes.KEY_LINK_STYLE to JsonPrimitive(CardLinkLook.THUMB),
            ) + CardLinkLook.withThumb(JsonObject(emptyMap()), CardOwnPhoto(photo.fileId.toString(), LINK_THUMB_KEY)),
        )

        val read = mutableListOf<Uuid>()
        suspend fun payload(vararg files: HomebaseFile) =
            peerCard(odinId, listOf(photo, *files), CardSiteDefaults(), SentCard(null)) { _, image -> "src:${image.fileId}".also { read += image.fileId } }.payload

        assertEquals(CardImage("src:${photo.fileId}"), payload(link).data.links.single().thumb)
        assertEquals(listOf(photo.fileId), read)

        val stalled = peerCard(odinId, listOf(photo, link), CardSiteDefaults(), SentCard(null)) { _, _ -> awaitCancellation() }
        assertNull(stalled.payload.data.links.single().thumb)

        read.clear()
        assertEquals(emptyList(), payload(link.copy(serverFileIsEncrypted = true)).data.links)
        assertEquals(emptyList(), read)
    }

    @Test
    fun aCardThatHidesPostsSaysSo() = runTest {
        val hides = CardOverrides(fields = CardFields(hiddenSections = listOf(CARD_SECTION_POSTS)))
        suspend fun hidesPosts(overrides: CardOverrides) =
            peerCard(odinId, listOf(cardAttribute(CardDesign.POSTER, 20, label = "Friends", overrides = overrides)), CardSiteDefaults(), SentCard("friends")) { _, _ -> null }.payload.hidesPosts()

        assertEquals(true, hidesPosts(hides))
        assertEquals(false, hidesPosts(CardOverrides.EMPTY))
    }
}
