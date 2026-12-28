package id.homebase.core.ui.screens.card

import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileVisibility
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The cases of odin-js packages/apps/public-app/src/cards/pickCard.test.ts.
class CardPickTest {

    private fun card(priority: Int, design: String? = null, label: String? = null, circles: List<String>? = null) = ProfileAttribute(
        id = Uuid.random(),
        type = ProfileAttributeTypes.PROFILE_CARD,
        versionTag = Uuid.random(),
        visibility = ProfileVisibility.OWNER,
        data = JsonObject(listOfNotNull(design?.let { "design" to JsonPrimitive(it) }, label?.let { "label" to JsonPrimitive(it) }).toMap()),
        acl = AccessControlList(requiredSecurityGroup = null, circleIdList = circles),
        priority = priority,
    )

    @Test
    fun noCardsPicksNothing() {
        assertNull(pickCard(emptyList()))
    }

    @Test
    fun theOnlyPublicCardIsPicked() {
        val picked = pickCard(listOf(card(1000, "poster")))!!
        assertFalse(picked.isCircle)
        assertEquals("poster", picked.design)
    }

    @Test
    fun aCircleCardBeatsThePublicCard() {
        val picked = pickCard(listOf(card(1000, "poster"), card(3, "dossier", "Friends", listOf("c1"))))!!
        assertTrue(picked.isCircle)
        assertEquals("dossier", picked.design)
        assertEquals("Friends", picked.label)
    }

    @Test
    fun circlesInTheAclWithoutALabelMakeACircleCard() {
        val picked = pickCard(listOf(card(1000, "poster"), card(3, "dossier", circles = listOf("c1"))))!!
        assertTrue(picked.isCircle)
        assertEquals("dossier", picked.design)
    }

    @Test
    fun theLowestPriorityCircleCardWins() {
        val picked = pickCard(listOf(card(5, "board", "Family", listOf("c2")), card(1, "collage", "Friends", listOf("c1"))))!!
        assertEquals("collage", picked.design)
        assertEquals("Friends", picked.label)
    }

    @Test
    fun aCircleCardWinsEvenWithAHigherPriorityNumberThanThePublicCard() {
        val picked = pickCard(listOf(card(0, "poster"), card(5, "dossier", "Friends", listOf("c1"))))!!
        assertTrue(picked.isCircle)
        assertEquals("dossier", picked.design)
    }

    @Test
    fun aLabelWithoutAnAclMakesACircleCard() {
        val picked = pickCard(listOf(card(0, "poster"), card(7, label = "Team")))!!
        assertTrue(picked.isCircle)
        assertEquals("Team", picked.label)
    }

    @Test
    fun otherAttributesAreNotCards() {
        val name = card(0, "poster").copy(type = ProfileAttributeTypes.NAME)
        assertNull(pickCard(listOf(name)))
    }

    // As a reader sees them: no ACL, no label; only the encryption tells a circle's card from the public one.
    private val public = card(PUBLIC_CARD_PRIORITY, "poster")
    private val friends = card(20, "collage").copy(isEncrypted = true)
    private val work = card(30, "dossier").copy(isEncrypted = true)

    @Test
    fun aReaderInTwoCirclesGetsTheCardThatWasSent() {
        val pick = pickSentCard(listOf(public, friends, work), SentCard("work", work.id))

        assertEquals("dossier", pick.card?.design)
        assertTrue(pick.isCircle)
        assertFalse(pick.isAnother)
    }

    @Test
    fun thePublicCardSentToACircleMemberIsThePublicCard() {
        val pick = pickSentCard(listOf(friends, public), SentCard(null, public.id))

        assertEquals("poster", pick.card?.design)
        assertFalse(pick.isCircle)
        assertFalse(pick.isAnother)
    }

    @Test
    fun aPublicCardNamedByNoIdIsStillThePublicCard() {
        for (sent in listOf(SentCard(null), SentCard(null, Uuid.NIL))) {
            assertEquals("poster", pickSentCard(listOf(friends, public), sent).card?.design)
            assertEquals(SentCardPick(null, isCircle = false, isAnother = false), pickSentCard(listOf(friends), sent))
        }
    }

    @Test
    fun aSentCardThatCannotBeReadFallsBackAndSaysSo() {
        val pick = pickSentCard(listOf(public, friends), SentCard("work", work.id))

        assertEquals("collage", pick.card?.design)
        assertTrue(pick.isAnother)
        assertTrue(pickSentCard(emptyList(), SentCard("work", work.id)).isAnother)
    }

    @Test
    fun anOlderCircleMessageOpensTheReadersCircleCardOrSaysItIsAnother() {
        assertEquals("dossier" to false, pickSentCard(listOf(public, work), SentCard("work")).let { it.card?.design to it.isAnother })
        assertEquals("poster" to true, pickSentCard(listOf(public), SentCard("work")).let { it.card?.design to it.isAnother })
    }

    @Test
    fun aCircleThatBorrowsThePublicCardIsStillSentAsTheCircles() {
        for (cardId in listOf(public.id, Uuid.NIL)) {
            val pick = pickSentCard(listOf(public, friends), SentCard("office", cardId))
            assertEquals("poster", pick.card?.design)
            assertTrue(pick.isCircle)
            assertFalse(pick.isAnother)
        }
        assertEquals(SentCardPick(null, isCircle = true, isAnother = false), pickSentCard(listOf(friends), SentCard("office", Uuid.NIL)))
    }
}
