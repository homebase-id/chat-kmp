package id.homebase.core.ui.screens.card

import id.homebase.api.client.drives.files.SecurityGroupType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonObject

class CardOwnPhotoTest {

    private fun parse(json: String) = CardOverrides.fromJson(cardJson.parseToJsonElement(json).jsonObject)

    @Test
    fun theReferenceAndTheOwnSourcesRoundTripInTheWebSchema() {
        val json = """{"background":"photo","backdrop":{"source":"own","dim":"medium"},""" +
            """"header":{"layout":"banner","source":"own"},"ownPhoto":{"fileId":"6b1f0c2e-1d1a-4c3e-9f00-2a7d5e1c9b10","key":"crd_pht0"}}"""
        val overrides = parse(json)
        assertEquals(CardOwnPhoto("6b1f0c2e-1d1a-4c3e-9f00-2a7d5e1c9b10", CARD_PHOTO_KEY), overrides.ownPhoto)
        assertEquals(CardBackgrounds.OWN, overrides.backdrop?.source)
        assertEquals(CardHeader(CardHeaders.BANNER, CardHeaders.OWN), overrides.header)
        assertEquals(json, cardJson.encodeToString(CardOverrides.serializer(), overrides))
    }

    @Test
    fun anIncompleteReferenceDropsOnlyItself() {
        assertNull(parse("""{"socials":"bar","ownPhoto":{"fileId":"x"}}""").ownPhoto)
        assertNull(parse("""{"ownPhoto":{"fileId":7,"key":"crd_pht0"}}""").ownPhoto)
        assertNull(parse("""{"ownPhoto":"crd_pht0"}""").ownPhoto)
        assertEquals("bar", parse("""{"socials":"bar","ownPhoto":{"fileId":"x"}}""").socials)
    }

    @Test
    fun theReferenceSurvivesADesignSwitch() {
        val photo = CardOwnPhoto("f", CARD_PHOTO_KEY)
        assertEquals(photo, CardOverrides(ownPhoto = photo).prunedFor(CardDesign.BOARD).ownPhoto)
        assertEquals(photo, CardOverrides(ownPhoto = photo).switchedTo(CardDesign.POSTER).ownPhoto)
    }

    @Test
    fun theRenderPayloadSendsTheOwnPhotoAsItsOwnImage() {
        val payload = buildCardPayload("frodo.dotyou.cloud", emptyList(), CardDesign.LINKS, null, null, null, ownSrc = "data:image/jpeg;base64,AA")
        assertEquals(CardImage("data:image/jpeg;base64,AA"), payload.data.own)
        assertTrue(payload.toJson().contains(""""own":{"src":"data:image/jpeg;base64,AA"}"""))
    }

    @Test
    fun thePublicCardsPhotoIsAnyonesAndPlain() {
        val access = cardPhotoAccess(CardAudience.Public)
        assertEquals(SecurityGroupType.Anonymous.value, access.acl.requiredSecurityGroup)
        assertNull(access.acl.circleIdList)
        assertFalse(access.encrypted)
    }

    @Test
    fun aCircleCardsPhotoIsThatCirclesOnlyAndEncrypted() {
        val access = cardPhotoAccess(CardAudience.Circle("c1", "Friends"))
        assertEquals(SecurityGroupType.Connected.value, access.acl.requiredSecurityGroup)
        assertEquals(listOf("c1"), access.acl.circleIdList)
        assertTrue(access.encrypted)
    }
}
