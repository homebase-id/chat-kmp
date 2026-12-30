@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.contactbook.detail

import id.homebase.api.client.connections.AwaitingAppEntry
import id.homebase.api.client.connections.CircleDesignation
import id.homebase.api.client.connections.CircleWithMembers
import id.homebase.api.client.connections.RedactedCircleDefinition
import id.homebase.api.common.OdinId
import id.homebase.core.config.CONTACTS_APP
import id.homebase.core.contacts.CircleMembershipState
import id.homebase.core.ui.screens.contactbook.reviewCircleGroups
import id.homebase.core.ui.screens.contactbook.unlistedCirclesOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

class AccessEditTest {

    private val open = AccessEditState(held = setOf("friends", "moments"))

    private fun AccessEditState.after(vararg actions: AccessEditAction): AccessEditState =
        actions.fold(this) { state, action -> state.on(action).first!! }

    @Test
    fun itOpensOnWhatTheyHaveWithNothingToSave() {
        assertEquals(open.held, open.selected)
        assertTrue(open.change.isEmpty)
    }

    @Test
    fun aSwitchGoesBothWaysAndTouchesNoOther() {
        val off = open.after(AccessEditAction.Toggle("friends"))
        assertEquals(setOf("moments"), off.selected)
        assertEquals(AccessChange(remove = setOf("friends")), off.change)
        assertTrue(off.after(AccessEditAction.Toggle("friends")).change.isEmpty)
    }

    @Test
    fun addingIsSentAtOnceAndOnlyWhatChanged() {
        val (state, change) = open.after(AccessEditAction.Toggle("family")).on(AccessEditAction.Save)
        assertEquals(AccessChange(add = setOf("family")), change)
        assertTrue(state!!.isSubmitting)
        assertNull(state.on(AccessEditAction.Save).second)
    }

    @Test
    fun takingAwayWaitsForAYes() {
        val (asked, sent) = open.after(AccessEditAction.Toggle("friends"), AccessEditAction.Toggle("family")).on(AccessEditAction.Save)
        assertNull(sent)
        val expected = AccessChange(add = setOf("family"), remove = setOf("friends"))
        assertEquals(expected, asked!!.confirming)
        assertNull(asked.on(AccessEditAction.CancelRemoval).second)
        assertNull(asked.after(AccessEditAction.CancelRemoval).confirming)
        assertEquals(expected, asked.on(AccessEditAction.ConfirmRemoval).second)
    }

    @Test
    fun justChatTakesThemOutOfEverythingWhateverIsSwitched() {
        val asked = open.after(AccessEditAction.Toggle("family"), AccessEditAction.JustChat)
        assertEquals(AccessChange(remove = open.held), asked.on(AccessEditAction.ConfirmRemoval).second)
    }

    @Test
    fun justChatForSomeoneWhoHasOnlyThatClosesWithoutACall() {
        val (state, change) = AccessEditState().on(AccessEditAction.JustChat)
        assertNull(change)
        assertTrue(state!!.done)
        assertFalse(state.isSubmitting)
    }

    @Test
    fun aChangeFromElsewhereKeepsTheOwnersSwitches() {
        val edited = open.after(AccessEditAction.Toggle("friends"), AccessEditAction.Toggle("family"))
        val updated = edited.copy(held = setOf("friends", "work"))
        assertEquals(setOf("work", "family"), updated.selected)
    }

    @Test
    fun aYesCoversACircleThatArrivedWhileAsking() {
        val asked = open.after(AccessEditAction.JustChat).copy(held = open.held + "family")
        assertEquals(AccessChange(remove = open.held + "family"), asked.on(AccessEditAction.ConfirmRemoval).second)

        val gone = open.after(AccessEditAction.JustChat).copy(held = emptySet()).after(AccessEditAction.ConfirmRemoval)
        assertNull(gone.asking)
        assertFalse(gone.done, "nothing was sent, so it doesn't close as done")
    }

    @Test
    fun aCircleMissingForAMomentDuringARefreshStaysSwitchedOff() {
        val off = open.after(AccessEditAction.Toggle("friends"))
        val back = off.copy(held = setOf("moments")).copy(held = open.held)
        assertEquals(setOf("moments"), back.selected)
        assertEquals(AccessChange(remove = setOf("friends")), back.change)
    }

    @Test
    fun aFailureShowsWhatTheyHaveNow() {
        val failure = AccessFailure(listOf("Friends"), "why")
        val sent = open.after(AccessEditAction.Toggle("friends"), AccessEditAction.Toggle("moments"), AccessEditAction.Save, AccessEditAction.ConfirmRemoval)
        val nowHeld = setOf("friends")
        for (state in listOf(sent.copy(held = nowHeld).failed(failure), sent.failed(failure).copy(held = nowHeld))) {
            assertEquals(nowHeld, state.selected)
            assertEquals(failure, state.failure)
            assertFalse(state.isSubmitting)
        }
    }

    @Test
    fun onlyPersonalCirclesTheSheetDoesntListAreNamedAsUnlisted() {
        val sam = OdinId("sam.homebase.id")
        fun circle(name: String, appId: Uuid?, designation: CircleDesignation = CircleDesignation.Personal, member: Boolean = true) = CircleWithMembers(
            circle = RedactedCircleDefinition(id = Uuid.random().toHexString(), name = name, appId = appId, designation = designation),
            members = if (member) listOf(sam) else emptyList(),
        )
        val state = CircleMembershipState(
            isLoaded = true,
            circles = listOf(
                circle("Friends", CONTACTS_APP.id),
                circle("Vault", Uuid.random()),
                circle("Recovery", null),
                circle("Webdrop", Uuid.random(), member = false),
                circle("Subscribers", Uuid.random(), CircleDesignation.Audience),
            ),
        )
        assertEquals(listOf("Recovery", "Vault"), state.unlistedCirclesOf("Sam.homebase.id", emptyList()))
        val awaiting = listOf("Webdrop", "Friends").map { name ->
            AwaitingAppEntry(circleId = Uuid.parseHex(state.circles.single { it.circle.name == name }.circle.id).toString())
        }
        assertEquals(listOf("Recovery", "Vault", "Webdrop"), state.unlistedCirclesOf("Sam.homebase.id", awaiting))

        val groups = state.reviewCircleGroups()
        val friends = groups.yours.single()
        assertEquals(setOf(friends.id), groups.heldAmong(listOf(friends.copy(id = friends.id.uppercase()))))
        assertEquals(listOf("Friends", ""), groups.namesOf(linkedSetOf(friends.id, "gone")))
    }
}
