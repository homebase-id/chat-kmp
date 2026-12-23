package id.homebase.core.ui.screens.card

import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.link.dataUriBytes
import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileVisibility
import id.homebase.core.ui.screens.profile.ProfileAudience
import id.homebase.core.ui.screens.profile.computeAttributeEdit
import id.homebase.core.ui.screens.profile.toAcl
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class CardLinkLookTest {

    private val thumb = CardOwnPhoto("3f2a1b4c-5d6e-4f70-8a9b-0c1d2e3f4a5b", LINK_THUMB_KEY)
    private val friends = "33333333333343338333333333333333"

    private fun link(
        text: String,
        target: String,
        style: String? = null,
        icon: String? = null,
        thumb: CardOwnPhoto? = null,
        visibility: ProfileVisibility = ProfileVisibility.ANONYMOUS,
        id: Uuid = Uuid.random(),
    ) = ProfileAttribute(
        id = id,
        type = ProfileAttributeTypes.LINK,
        versionTag = Uuid.random(),
        visibility = visibility,
        data = CardLinkLook.withThumb(
            buildJsonObject {
                put(ProfileAttributeTypes.KEY_LINK_TEXT, text)
                put(ProfileAttributeTypes.KEY_LINK_TARGET, target)
                style?.let { put(ProfileAttributeTypes.KEY_LINK_STYLE, it) }
                icon?.let { put(ProfileAttributeTypes.KEY_LINK_ICON, it) }
            },
            thumb,
        ),
    )

    @Test
    fun aTextEditKeepsTheLook() {
        val stored = link("Red Book", "https://bree.example/red-book", CardLinkLook.THUMB, "book", thumb)
        val updates = mapOf(
            ProfileAttributeTypes.KEY_LINK_TEXT to "The Red Book",
            ProfileAttributeTypes.KEY_LINK_TARGET to "https://bree.example/red-book-2",
        )

        val edited = assertNotNull(computeAttributeEdit(stored, stored.type, updates, ProfileAudience.Public, ProfileAudience.Public)).data

        assertEquals(JsonPrimitive("The Red Book"), edited[ProfileAttributeTypes.KEY_LINK_TEXT])
        assertEquals(JsonPrimitive(CardLinkLook.THUMB), edited[ProfileAttributeTypes.KEY_LINK_STYLE])
        assertEquals(JsonPrimitive("book"), edited[ProfileAttributeTypes.KEY_LINK_ICON])
        assertEquals(thumb, CardLinkLook.thumbOf(edited))
    }

    @Test
    fun theSheetsUntouchedLookKeysKeepTheStoredOnes() {
        val stored = link("Red Book", "https://bree.example/red-book", CardLinkLook.ICON, "book")
        val item = cardContentItems(listOf(stored), emptyList(), CardAudience.Public).single()
        val updates = item.data + (ProfileAttributeTypes.KEY_LINK_TEXT to "Book")

        val edited = assertNotNull(computeAttributeEdit(stored, stored.type, updates, ProfileAudience.Public, ProfileAudience.Public)).data

        assertEquals(JsonPrimitive(CardLinkLook.ICON), edited[ProfileAttributeTypes.KEY_LINK_STYLE])
        assertEquals(JsonPrimitive("book"), edited[ProfileAttributeTypes.KEY_LINK_ICON])
    }

    @Test
    fun choosingAutoDropsTheStyleKey() {
        val stored = link("Red Book", "https://bree.example/red-book", CardLinkLook.NONE)
        val updates = mapOf(ProfileAttributeTypes.KEY_LINK_STYLE to "")

        val edited = assertNotNull(computeAttributeEdit(stored, stored.type, updates, ProfileAudience.Public, ProfileAudience.Public)).data

        assertNull(edited[ProfileAttributeTypes.KEY_LINK_STYLE])
    }

    @Test
    fun anItemKnowsItHasAThumbnail() {
        val items = cardContentItems(
            listOf(link("A", "https://a.example", thumb = thumb), link("B", "https://b.example")),
            emptyList(),
            CardAudience.Public,
        )
        assertEquals(listOf(true, false), items.map { it.hasThumb })
    }

    @Test
    fun removingTheThumbnailKeepsEveryOtherKey() {
        val stored = link("A", "https://a.example", CardLinkLook.THUMB, thumb = thumb).data
        val cleared = CardLinkLook.withThumb(stored, null)
        assertNull(CardLinkLook.thumbOf(cleared))
        assertEquals(JsonObject(stored - ProfileAttributeTypes.KEY_LINK_THUMB), cleared)
    }

    @Test
    fun featuringALinkReplacesTheOneBefore() {
        val a = "bbbbbbbb-0000-4000-8000-000000000003"
        val b = "bbbbbbbb-0000-4000-8000-000000000004"
        val first = (null as CardFields?).withFeatured(a, true)
        assertEquals(a, first?.featured)
        assertEquals(b, first.withFeatured(b, true)?.featured)
        assertEquals(a, first.withFeatured(b, false)?.featured)
        assertNull(first.withFeatured(a, false))
        assertEquals(CardFields(hidden = listOf(b)), CardFields(hidden = listOf(b), featured = a).withFeatured(a, false))
        assertNull(CardFields(featured = a.uppercase().replace("-", "")).withFeatured(a, false))
    }

    @Test
    fun theFeaturedLinkRoundTripsThroughTheStoredOverrides() {
        val overrides = CardOverrides(fields = CardFields(featured = "bbbbbbbb-0000-4000-8000-000000000004"))
        assertEquals(overrides, CardOverrides.fromJson(overrides.toJson()))
    }

    @Test
    fun thePayloadCarriesTheLookTheStyleDrawsAndMarksTheFeaturedLink() {
        val shire = link("Shire Weekly", "https://shire.example/weekly", CardLinkLook.THUMB, "book", thumb)
        val code = link("Code", "https://github.com/frodo", CardLinkLook.AUTO)
        val book = link("Red Book", "https://bree.example/red-book", CardLinkLook.ICON, "book", thumb)
        val plain = link("Plain", "https://plain.example", CardLinkLook.NONE)
        val unknownIcon = link("Odd", "https://odd.example", CardLinkLook.ICON, "dragon")
        val payload = buildCardPayload(
            odinId = "frodo.dotyou.cloud",
            attributes = listOf(shire, code, book, plain, unknownIcon),
            design = CardDesign.LINKS,
            photoSrc = null,
            headerSrc = null,
            tagLine = null,
            linkThumbSrcs = mapOf(thumb.fileId to "data:image/png;base64,iVBORw0KGgo="),
            overrides = CardOverrides(fields = CardFields(featured = book.id.toHexString())),
        )

        assertEquals(
            listOf(
                CardLink("1", "Shire Weekly", "https://shire.example/weekly", style = CardLinkLook.THUMB, thumb = CardImage("data:image/png;base64,iVBORw0KGgo=")),
                CardLink("2", "Code", "https://github.com/frodo"),
                CardLink("3", "Red Book", "https://bree.example/red-book", style = CardLinkLook.ICON, icon = "book", featured = true),
                CardLink("4", "Plain", "https://plain.example", style = CardLinkLook.NONE),
                CardLink("5", "Odd", "https://odd.example", style = CardLinkLook.ICON),
            ),
            payload.data.links,
        )
    }

    @Test
    fun aThumbnailStyleWithNoLoadedImageSendsNoThumb() {
        val shire = link("Shire Weekly", "https://shire.example/weekly", CardLinkLook.THUMB, thumb = thumb)
        val payload = buildCardPayload("frodo.dotyou.cloud", listOf(shire), CardDesign.LINKS, null, null, null)
        assertNull(payload.data.links.single().thumb)
        assertNull(payload.data.links.single().featured)
    }

    @Test
    fun aPublicLinksThumbnailIsReadableByAnyoneAndNotEncrypted() {
        val access = linkThumbAccess(ProfileAudience.Public.toAcl())
        assertEquals(ProfileVisibility.ANONYMOUS.wireValue, access.acl.requiredSecurityGroup)
        assertFalse(access.encrypted)
    }

    @Test
    fun aCircleLinksThumbnailIsEncryptedToThatCircle() {
        val access = linkThumbAccess(ProfileAudience.Circles(setOf(friends)).toAcl())
        assertEquals(AccessControlList(requiredSecurityGroup = ProfileVisibility.CONNECTED.wireValue, circleIdList = listOf(friends)), access.acl)
        assertTrue(access.encrypted)
    }

    @Test
    fun anOwnerOnlyLinksThumbnailIsEncrypted() {
        assertTrue(linkThumbAccess(ProfileAudience.OnlyMe.toAcl()).encrypted)
    }

    @Test
    fun theThumbnailIsUploadedAgainOnlyWhenTheReadersChange() {
        val circle = AccessControlList(ProfileVisibility.CONNECTED.wireValue, listOf("33333333-3333-4333-8333-333333333333"))
        assertFalse(linkThumbAccessChanged(circle, AccessControlList("connected", listOf(friends.uppercase()))))
        assertTrue(linkThumbAccessChanged(circle, ProfileAudience.Public.toAcl()))
        assertTrue(linkThumbAccessChanged(circle, AccessControlList(ProfileVisibility.CONNECTED.wireValue, listOf(friends, "4444"))))
    }

    @Test
    fun thePagesImageIsReadFromTheDataUri() {
        assertContentEquals(byteArrayOf(1, 2, 3), dataUriBytes("data:image/png;base64,AQID"))
        assertNull(dataUriBytes("https://shire.example/og.png"))
        assertNull(dataUriBytes("data:image/png;base64,"))
    }

    @Test
    fun aRemovedImageSurvivesAnyLookChange() {
        for (style in CardLinkLook.STYLES) assertEquals(LinkThumbEdit.Removed, CardLinkLook.thumbEditSaved(LinkThumbEdit.Removed, style))
    }

    @Test
    fun aPendingImageIsSavedOnlyWhileTheLookIsImage() {
        val picked = LinkThumbEdit.Picked { byteArrayOf(1) }
        for (edit in listOf(picked, LinkThumbEdit.FromPage)) for (style in CardLinkLook.STYLES) {
            assertEquals(if (style == CardLinkLook.THUMB) edit else null, CardLinkLook.thumbEditSaved(edit, style))
        }
        assertNull(CardLinkLook.thumbEditSaved(null, CardLinkLook.THUMB))
    }

    @Test
    fun removeAfterANewPickOnlyDropsThePickAndASecondRemoveRemovesTheStoredImage() {
        val picked = LinkThumbEdit.Picked { byteArrayOf(1) }
        for (pending in listOf(picked, LinkThumbEdit.FromPage)) {
            assertNull(CardLinkLook.thumbEditAfter(pending, LinkThumbEdit.Removed, hasStored = true))
            assertNull(CardLinkLook.thumbEditAfter(pending, LinkThumbEdit.Removed, hasStored = false))
        }
        assertEquals(LinkThumbEdit.Removed, CardLinkLook.thumbEditAfter(null, LinkThumbEdit.Removed, hasStored = true))
        assertNull(CardLinkLook.thumbEditAfter(null, LinkThumbEdit.Removed, hasStored = false))
        assertEquals(picked, CardLinkLook.thumbEditAfter(null, picked, hasStored = true))
    }
}
