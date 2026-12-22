@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.card

import id.homebase.core.config.FAMILY_CIRCLE_ID
import id.homebase.core.config.FRIENDS_CIRCLE_ID
import id.homebase.core.config.WORK_CIRCLE_ID
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileVisibility
import id.homebase.core.ui.screens.card.ProfileCardViewModelTest.FakeHost
import id.homebase.core.ui.screens.card.ProfileCardViewModelTest.FakeSource
import id.homebase.core.ui.screens.profile.ProfileAudience
import id.homebase.core.ui.screens.profile.ProfileField
import id.homebase.core.ui.screens.profile.keepingCircles
import id.homebase.core.ui.screens.profile.keepingOtherCircles
import id.homebase.core.ui.screens.profile.visibleValues
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class CardContentTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val family = CardAudience.Circle(FAMILY_CIRCLE_ID, "Family")
    private val friends = CardAudience.Circle(FRIENDS_CIRCLE_ID, "Friends")
    private val work = CardAudience.Circle(WORK_CIRCLE_ID, "Work")
    private val phone = "+14155550123"

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private class Rig(val wire: CardWireHarness, val host: FakeHost, val vm: ProfileCardViewModel, val source: FakeSource)

    private fun JsonObject.str(vararg path: String): String? {
        var node: JsonElement = this
        for (key in path) node = (node as? JsonObject)?.get(key) ?: return null
        return node.jsonPrimitive.content
    }

    private fun data(key: String, value: String) = JsonObject(mapOf(key to JsonPrimitive(value)))

    private fun CardWireHarness.seed(type: String, visibility: String, data: JsonObject, circles: List<String>? = null): Uuid =
        Uuid.random().also { seed(it, Uuid.random(), type, visibility, data, 0, circles) }

    private suspend fun rig(wire: CardWireHarness, withCards: Boolean = false, serverCircles: Set<String>? = null, photos: CardPhotoStore? = null): Rig {
        wire.seed(ProfileAttributeTypes.NAME, "anonymous", data(ProfileAttributeTypes.KEY_GIVEN_NAME, "Frodo"))
        val repository = wire.profileRepository()
        val source = FakeSource(emptyList(), cardRepository = if (withCards) CardRepository(ProfileRepositoryCardStore(repository)) else null).apply {
            profileRepository = repository
            liveCards = { repository.loadAttributes() }
            circleList = listOf(CardCircle(FAMILY_CIRCLE_ID, "Family"), CardCircle(FRIENDS_CIRCLE_ID, "Friends"), CardCircle(WORK_CIRCLE_ID, "Work"))
            this.serverCircles = serverCircles
        }
        val host = FakeHost()
        val vm = ProfileCardViewModel(source, photos) { host }.also { it.startHost() }
        vm.await { it.attributes.isNotEmpty() && it.cards.size == 4 }
        settle { host.rendered.isNotEmpty() }
        return Rig(wire, host, vm, source)
    }

    private suspend fun ProfileCardViewModel.await(condition: (ProfileCardUiState) -> Boolean) = settle { condition(uiState.value) }

    private suspend fun Rig.open(card: CardAudience, stored: Boolean = false) {
        vm.onCardOpened(card)
        vm.await { it.selectedAudience == card && (!stored || it.selectedCard?.isDefault == false) }
        val expected = if (card is CardAudience.Circle) CardAudiencePayload("circle") else CardAudiencePayload("public")
        settle { host.rendered.lastOrNull()?.audience == expected }
    }

    private suspend fun Rig.write(block: () -> Unit) {
        vm.await { !it.isContentBusy }
        val before = wire.puts
        block()
        settle { wire.puts != before }
        vm.await { !it.isContentBusy }
    }

    private suspend fun Rig.rendered(until: (CardPayload) -> Boolean): CardPayload {
        settle { host.rendered.lastOrNull()?.let(until) == true }
        return host.rendered.last()
    }

    private fun ProfileCardViewModel.toggle(id: Uuid, on: Boolean) {
        val state = uiState.value
        val item = state.contentItems.firstOrNull { it.id == id }?.takeUnless { it.required } ?: return
        val next = item.audience.shownOn(state.selectedAudience, on, null, state.circles) ?: return
        onContentAudienceChosen(id, next)
        if (uiState.value.pendingPublic != null) onPublicConfirmed()
    }

    private fun Rig.item(type: String) = vm.uiState.value.contentItems.single { it.type == type }

    private fun Rig.circleIds() = wire.putBodies.last().jsonObject["circleIds"]?.jsonArray?.map { it.jsonPrimitive.content }

    @Test
    fun phoneTurnedOnInFriendsIsOffInFamilyAndPublicWithNothingRetyped() = runTest(dispatcher) {
        val wire = CardWireHarness()
        wire.seed(ProfileAttributeTypes.PHONE, "owner", data(ProfileAttributeTypes.KEY_PHONE, phone))
        val rig = rig(wire)

        rig.open(friends)
        assertFalse(rig.item(ProfileAttributeTypes.PHONE).shown)
        rig.write { rig.vm.toggle(rig.item(ProfileAttributeTypes.PHONE).id, true) }

        val put = wire.putBodies.single().jsonObject
        assertEquals("connected", put.str("visibility"))
        assertEquals(listOf(FRIENDS_CIRCLE_ID), rig.circleIds())
        assertEquals(phone, put.str("data", ProfileAttributeTypes.KEY_PHONE))
        assertTrue(rig.item(ProfileAttributeTypes.PHONE).shown)

        rig.open(family)
        assertFalse(rig.item(ProfileAttributeTypes.PHONE).shown)
        rig.open(CardAudience.Public)
        assertFalse(rig.item(ProfileAttributeTypes.PHONE).shown)
        rig.open(friends)
        assertTrue(rig.item(ProfileAttributeTypes.PHONE).shown)
        assertEquals(1, wire.puts)
    }

    @Test
    fun nameCannotBeSwitchedOffThePublicCard() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val rig = rig(wire)
        rig.open(CardAudience.Public)

        val name = rig.item(ProfileAttributeTypes.NAME)
        assertTrue(name.required && name.shown)
        rig.vm.toggle(name.id, false)

        assertFalse(rig.vm.uiState.value.isContentBusy)
        assertEquals(0, wire.puts)
    }

    @Test
    fun aContentEditSavedInAnEditorOpenedFromTheCardOpensTheShareSheetOnTheReturn() = runTest(dispatcher) {
        val rig = rig(CardWireHarness())
        rig.open(work)
        rig.vm.onLeftForEditor()
        rig.vm.onContentEditorShown()

        rig.write { rig.vm.onContentAdded(ProfileAttributeTypes.EMAIL, mapOf(ProfileAttributeTypes.KEY_EMAIL to "frodo@shire.me")) }

        assertTrue(rig.vm.takeSheetOpenOnReturn())
        assertTrue(rig.vm.uiState.value.isSharePanelOpen)
    }

    @Test
    fun emailAddedFromTheWorkCardIsOneAttributeVisibleToWorkOnly() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val rig = rig(wire)
        rig.open(work)

        rig.write { rig.vm.onContentAdded(ProfileAttributeTypes.EMAIL, mapOf(ProfileAttributeTypes.KEY_EMAIL to "frodo@shire.me")) }

        assertEquals(1, wire.puts)
        val put = wire.putBodies.single().jsonObject
        assertEquals(ProfileAttributeTypes.EMAIL, put.str("type"))
        assertEquals("connected", put.str("visibility"))
        assertEquals(listOf(WORK_CIRCLE_ID), rig.circleIds())
        assertEquals("frodo@shire.me", put.str("data", ProfileAttributeTypes.KEY_EMAIL))
        assertEquals(1, wire.storedBodies.count { it.str("type") == ProfileAttributeTypes.EMAIL })

        val stored = wire.profileRepository().loadAttributes()
        fun emailOn(card: CardAudience) = stored.visibleValues(card.viewer())[ProfileField.EMAIL]
        assertEquals("frodo@shire.me", emailOn(work))
        assertEquals("", emailOn(friends))
        assertEquals("", emailOn(family))
        assertEquals("", emailOn(CardAudience.Public))
        assertTrue(rig.item(ProfileAttributeTypes.EMAIL).shown)
        rig.open(friends)
        assertFalse(rig.item(ProfileAttributeTypes.EMAIL).shown)
    }

    private fun Rig.statusOffered() = ProfileAttributeTypes.STATUS !in vm.uiState.value.contentItems.addableTypesPresent(vm.uiState.value.selectedAudience)

    private fun CardWireHarness.body(id: Uuid) = storedBodies[storedIds.indexOf(id.toString())]

    // Seeds [visibility]/[circles] as the existing status (none when null), adds the Friends card's own, and returns the rig.
    private suspend fun addFriendsStatusOver(visibility: String?, circles: List<String>? = null): Rig {
        val wire = CardWireHarness()
        val existing = visibility?.let { wire.seed(ProfileAttributeTypes.STATUS, it, data(ProfileAttributeTypes.KEY_STATUS, "Shared status"), circles) }
        val before = existing?.let { wire.body(it) }
        val rig = rig(wire)
        rig.open(friends)
        assertTrue(rig.statusOffered())

        rig.write { rig.vm.onContentAdded(ProfileAttributeTypes.STATUS, mapOf(ProfileAttributeTypes.KEY_STATUS to "Second breakfast")) }

        assertEquals("connected", wire.putBodies.last().jsonObject.str("visibility"))
        assertEquals(listOf(FRIENDS_CIRCLE_ID), rig.circleIds())
        assertEquals(if (existing == null) 1 else 2, wire.storedBodies.count { it.str("type") == ProfileAttributeTypes.STATUS })
        existing?.let { assertEquals(before, wire.body(it)) }
        assertFalse(rig.statusOffered())
        rig.rendered { it.data.headline == "Second breakfast" }
        return rig
    }

    @Test
    fun aStatusSharedWithSeveralCirclesLeavesRoomForTheFriendsCardsOwn() = runTest(dispatcher) {
        val rig = addFriendsStatusOver("connected", listOf(FRIENDS_CIRCLE_ID, FAMILY_CIRCLE_ID))
        rig.open(family)
        assertEquals("Shared status", rig.rendered { it.data.headline != null }.data.headline)
    }

    @Test
    fun aStatusForEveryConnectionLeavesRoomForTheFriendsCardsOwn() = runTest(dispatcher) {
        val rig = addFriendsStatusOver("connected")
        rig.open(work)
        assertEquals("Shared status", rig.rendered { it.data.headline != null }.data.headline)
    }

    @Test
    fun anInheritedPublicStatusLeavesRoomForTheFriendsCardsOwn() = runTest(dispatcher) {
        val rig = addFriendsStatusOver("anonymous")
        rig.open(CardAudience.Public)
        assertEquals("Shared status", rig.rendered { it.data.headline != null }.data.headline)
        rig.open(family)
        assertEquals("Shared status", rig.rendered { it.data.headline != null }.data.headline)
    }

    @Test
    fun withNoStatusTheFriendsCardCanAddItsOwn() = runTest(dispatcher) {
        val rig = addFriendsStatusOver(null)
        rig.open(family)
        assertNull(rig.rendered { true }.data.headline)
    }

    @Test
    fun aStatusScopedToExactlyTheFriendsCardIsNotOfferedAgainThere() = runTest(dispatcher) {
        val wire = CardWireHarness()
        wire.seed(ProfileAttributeTypes.STATUS, "connected", data(ProfileAttributeTypes.KEY_STATUS, "Friends only"), listOf(FRIENDS_CIRCLE_ID))
        val rig = rig(wire)
        rig.open(friends)
        assertFalse(rig.statusOffered())
        rig.open(family)
        assertTrue(rig.statusOffered())
    }

    @Test
    fun aSecondEmailIsItsOwnItemAndEachGoesOnACardOnItsOwn() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val home = wire.seed(ProfileAttributeTypes.EMAIL, "owner", data(ProfileAttributeTypes.KEY_EMAIL, "frodo@shire.me"))
        val rig = rig(wire)
        rig.open(work)

        rig.write { rig.vm.onContentAdded(ProfileAttributeTypes.EMAIL, mapOf(ProfileAttributeTypes.KEY_EMAIL to "baggins@bagend.me")) }

        assertEquals(2, wire.storedBodies.count { it.str("type") == ProfileAttributeTypes.EMAIL })
        fun emails() = rig.vm.uiState.value.contentItems.filter { it.type == ProfileAttributeTypes.EMAIL }
        assertEquals(setOf("frodo@shire.me", "baggins@bagend.me"), emails().map { it.text }.toSet())
        val work2 = emails().single { it.id != home }
        assertTrue(work2.shown)
        assertFalse(emails().single { it.id == home }.shown)

        rig.open(friends)
        rig.write { rig.vm.toggle(home, true) }
        assertTrue(emails().single { it.id == home }.shown)
        assertFalse(emails().single { it.id == work2.id }.shown)

        rig.open(work)
        assertTrue(emails().single { it.id == work2.id }.shown)
        assertFalse(emails().single { it.id == home }.shown)
        rig.write { rig.vm.toggle(work2.id, false) }
        assertTrue(emails().none { it.shown })
        rig.open(friends)
        assertTrue(emails().single { it.id == home }.shown)
        assertEquals(2, wire.storedBodies.count { it.str("type") == ProfileAttributeTypes.EMAIL })
    }

    @Test
    fun aPublicItemSwitchedOffOnACircleCardStaysOnTheOtherCirclesOnly() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val bio = wire.seed(ProfileAttributeTypes.BIO_SUMMARY, "anonymous", data(ProfileAttributeTypes.KEY_SHORT_BIO, "Second breakfast"))
        val rig = rig(wire)
        rig.open(friends)

        val item = rig.item(ProfileAttributeTypes.BIO_SUMMARY)
        assertTrue(item.shown && item.locked)
        rig.write { rig.vm.toggle(bio, false) }
        assertEquals(setOf(FAMILY_CIRCLE_ID, WORK_CIRCLE_ID), rig.circleIds()?.toSet())
        assertFalse(rig.item(ProfileAttributeTypes.BIO_SUMMARY).shown)
        assertFalse(rig.item(ProfileAttributeTypes.BIO_SUMMARY).locked)
    }

    @Test
    fun publicCardTurnsAnItemOnLiveAndOffToEveryCircle() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val bio = wire.seed(
            ProfileAttributeTypes.BIO_SUMMARY, "connected", data(ProfileAttributeTypes.KEY_SHORT_BIO, "Second breakfast"),
            listOf(FAMILY_CIRCLE_ID, FRIENDS_CIRCLE_ID),
        )
        val rig = rig(wire)
        assertNull(rig.host.rendered.last().data.bio)
        assertFalse(rig.item(ProfileAttributeTypes.BIO_SUMMARY).shown)

        rig.write { rig.vm.toggle(bio, true) }
        assertEquals("anonymous", wire.putBodies.last().jsonObject.str("visibility"))
        assertNull(rig.circleIds())
        assertEquals("Second breakfast", rig.rendered { it.data.bio != null }.data.bio)

        rig.write { rig.vm.toggle(bio, false) }
        assertEquals("connected", wire.putBodies.last().jsonObject.str("visibility"))
        assertEquals(setOf(FAMILY_CIRCLE_ID, FRIENDS_CIRCLE_ID, WORK_CIRCLE_ID), rig.circleIds()!!.toSet())
        assertNull(rig.rendered { it.data.bio == null }.data.bio)
    }

    @Test
    fun legacyConnectedWithNoCirclesShowsOnEveryCircleAndBecomesAnExplicitListOnFirstChange() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val id = wire.seed(ProfileAttributeTypes.PHONE, "connected", data(ProfileAttributeTypes.KEY_PHONE, phone))
        val rig = rig(wire)
        for (card in listOf(family, friends, work)) {
            rig.open(card)
            assertTrue(rig.item(ProfileAttributeTypes.PHONE).shown, "$card")
        }
        assertEquals(0, wire.puts)

        rig.open(friends)
        rig.write { rig.vm.toggle(id, false) }

        assertEquals("connected", wire.putBodies.single().jsonObject.str("visibility"))
        assertEquals(setOf(FAMILY_CIRCLE_ID, WORK_CIRCLE_ID), rig.circleIds()!!.toSet())
    }

    @Test
    fun anExistingTypeIsFilledNotDuplicatedWhenAddedAgain() = runTest(dispatcher) {
        val wire = CardWireHarness()
        wire.seed(ProfileAttributeTypes.PHONE, "owner", JsonObject(emptyMap()))
        val rig = rig(wire)
        rig.open(work)

        rig.write { rig.vm.onContentAdded(ProfileAttributeTypes.PHONE, mapOf(ProfileAttributeTypes.KEY_PHONE to phone)) }

        assertEquals(1, wire.storedBodies.count { it.str("type") == ProfileAttributeTypes.PHONE })
        assertEquals(listOf(WORK_CIRCLE_ID), rig.circleIds())
        assertTrue(rig.item(ProfileAttributeTypes.PHONE).shown)
    }

    private fun CardWireHarness.acls(): Map<String, Pair<String?, List<String>?>> =
        storedBodies.filter { it.str("type") != ProfileAttributeTypes.PROFILE_CARD }.associate {
            "${it.str("type")}:${it.str("data", ProfileAttributeTypes.KEY_LINK_TARGET) ?: ""}" to
                (it.str("visibility") to it["circleIds"]?.jsonArray?.map { id -> id.jsonPrimitive.content })
        }

    private fun CardWireHarness.seedFriendsAndFamilyContent() {
        seed(ProfileAttributeTypes.PHONE, "connected", data(ProfileAttributeTypes.KEY_PHONE, phone), listOf(FRIENDS_CIRCLE_ID))
        // Unsorted on purpose: Undo must put back the order the server held, not a sorted copy.
        seed(ProfileAttributeTypes.EMAIL, "connected", data(ProfileAttributeTypes.KEY_EMAIL, "frodo@shire.me"), listOf(FRIENDS_CIRCLE_ID, FAMILY_CIRCLE_ID))
        seed(ProfileAttributeTypes.LINK, "connected", data(ProfileAttributeTypes.KEY_LINK_TARGET, "https://shire.example/f"), listOf(FRIENDS_CIRCLE_ID))
        seed(ProfileAttributeTypes.TWITTER, "connected", data(ProfileAttributeTypes.KEY_TWITTER, "frodo"), listOf(FAMILY_CIRCLE_ID))
        seed(ProfileAttributeTypes.INSTAGRAM, "owner", data(ProfileAttributeTypes.KEY_INSTAGRAM, "frodo"))
        seed(ProfileAttributeTypes.BIO_SUMMARY, "anonymous", data(ProfileAttributeTypes.KEY_SHORT_BIO, "Second breakfast"))
    }

    private val deletedCircle = "7a1c3e5f9b2d4f6a8c0e1b3d5f7a9c2e"

    @Test
    fun anAclWhoseEveryCircleIsGoneRestoresAsOnlyMeRatherThanEveryConnection() {
        val attribute = id.homebase.api.client.profile.ProfileAttribute(
            id = Uuid.random(),
            type = ProfileAttributeTypes.TWITTER,
            versionTag = Uuid.random(),
            visibility = id.homebase.api.client.profile.ProfileVisibility.CONNECTED,
            data = data(ProfileAttributeTypes.KEY_TWITTER, "frodo"),
            acl = id.homebase.api.client.drives.AccessControlList(requiredSecurityGroup = "connected", circleIdList = listOf(deletedCircle)),
        )
        val kept = attribute.keepingCircles { it != deletedCircle }
        assertEquals(id.homebase.api.client.profile.ProfileVisibility.OWNER, kept.visibility)
        assertNull(kept.acl.circleIdList)
        assertEquals(ProfileAudience.OnlyMe, ProfileAudience.Circles(emptySet(), setOf(deletedCircle)).keepingOtherCircles { it != deletedCircle })
        assertEquals(ProfileAudience.Circles(setOf(FAMILY_CIRCLE_ID)), ProfileAudience.Circles(setOf(FAMILY_CIRCLE_ID), setOf(deletedCircle)).keepingOtherCircles { it != deletedCircle })
    }

    @Test
    fun removingAFriendsItemDropsItFromFriendsAndLeavesThePublicCardUnchanged() = runTest(dispatcher) {
        val wire = CardWireHarness()
        wire.seed(ProfileAttributeTypes.LINK, "connected", data(ProfileAttributeTypes.KEY_LINK_TARGET, "https://shire.example/f"), listOf(FRIENDS_CIRCLE_ID))
        wire.seed(ProfileAttributeTypes.LINK, "anonymous", data(ProfileAttributeTypes.KEY_LINK_TARGET, "https://shire.example/p"))
        val rig = rig(wire, withCards = true)
        rig.open(CardAudience.Public)
        val publicBefore = rig.host.rendered.last()
        rig.open(friends)
        assertEquals(0, wire.puts)
        assertEquals(setOf("https://shire.example/f", "https://shire.example/p"), rig.host.rendered.last().data.links.map { it.target }.toSet())
        val friendsLink = rig.vm.uiState.value.contentItems.single { it.text == "https://shire.example/f" }

        rig.write { rig.vm.toggle(friendsLink.id, false) }

        assertEquals(2, wire.puts)
        val bodies = wire.putBodies.map { it.jsonObject }
        assertEquals(ProfileAttributeTypes.PROFILE_CARD, bodies[0].str("type"))
        assertEquals(listOf(FRIENDS_CIRCLE_ID), bodies[0]["circleIds"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(ProfileAttributeTypes.LINK, bodies[1].str("type"))
        assertEquals("owner", bodies[1].str("visibility"))
        assertEquals(listOf("https://shire.example/p"), rig.rendered { p -> p.data.links.size == 1 }.data.links.map { it.target })
        rig.open(CardAudience.Public)
        assertEquals(publicBefore.data, rig.host.rendered.last().data)
        assertEquals(publicBefore.design, rig.host.rendered.last().design)
    }

    @Test
    fun addingAnExistingHiddenItemShowsItOnFriendsOnly() = runTest(dispatcher) {
        val wire = CardWireHarness()
        wire.seed(ProfileAttributeTypes.LINK, "connected", data(ProfileAttributeTypes.KEY_LINK_TARGET, "https://shire.example/w"), listOf(WORK_CIRCLE_ID))
        val rig = rig(wire)
        rig.open(friends)
        val link = rig.vm.uiState.value.contentItems.single { it.text == "https://shire.example/w" }
        assertFalse(link.shown)

        rig.write { rig.vm.toggle(link.id, true) }

        assertEquals(setOf(FRIENDS_CIRCLE_ID, WORK_CIRCLE_ID), rig.circleIds()!!.toSet())
        assertEquals(listOf("https://shire.example/w"), rig.rendered { p -> p.data.links.size == 1 }.data.links.map { it.target })
        rig.open(family)
        assertTrue(rig.host.rendered.last().data.links.isEmpty())
        rig.open(CardAudience.Public)
        assertTrue(rig.host.rendered.last().data.links.isEmpty())
    }

    @Test
    fun theFirstEditOfAnUnsavedCircleCardSavesItsTemplateSoTheWebServesTheSameCard() = runTest(dispatcher) {
        val wire = CardWireHarness()
        wire.seed(ProfileAttributeTypes.PHONE, "owner", data(ProfileAttributeTypes.KEY_PHONE, phone))
        val rig = rig(wire, withCards = true)
        rig.open(work)
        assertEquals(CardDesign.LINKS, rig.vm.uiState.value.design)
        assertEquals(0, wire.puts)

        rig.write { rig.vm.toggle(rig.item(ProfileAttributeTypes.PHONE).id, true) }
        settle { wire.puts >= 2 }

        val card = wire.putBodies.map { it.jsonObject }.single { it.str("type") == ProfileAttributeTypes.PROFILE_CARD }
        assertEquals(CardDesign.LINKS, card.str("data", "design"))
        assertNull(card.str("data", "overrides", "palette", "ground"))
        assertEquals(listOf(WORK_CIRCLE_ID), card["circleIds"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertFalse(rig.vm.uiState.value.selectedCard!!.isDefault)

        rig.write { rig.vm.toggle(rig.item(ProfileAttributeTypes.PHONE).id, false) }
        assertEquals(1, wire.putBodies.count { it.jsonObject.str("type") == ProfileAttributeTypes.PROFILE_CARD })
    }

    @Test
    fun shownOnTable() {
        val all = setOf(FAMILY_CIRCLE_ID, FRIENDS_CIRCLE_ID)
        assertEquals(ProfileAudience.Circles(setOf(FRIENDS_CIRCLE_ID)), ProfileAudience.OnlyMe.shownOn(friends, true, null))
        assertNull(ProfileAudience.OnlyMe.shownOn(friends, false, null))
        assertNull(ProfileAudience.Public.shownOn(friends, true, null))
        val twoCircles = listOf(CardCircle(FAMILY_CIRCLE_ID, "Family"), CardCircle(FRIENDS_CIRCLE_ID, "Friends"))
        assertEquals(ProfileAudience.Circles(setOf(FAMILY_CIRCLE_ID)), ProfileAudience.Public.shownOn(friends, false, null, twoCircles))
        assertEquals(ProfileAudience.OnlyMe, ProfileAudience.Public.shownOn(friends, false, null, listOf(CardCircle(FRIENDS_CIRCLE_ID, "Friends"))))
        assertEquals(ProfileAudience.OnlyMe, ProfileAudience.Public.shownOn(friends, false, null))
        assertEquals(ProfileAudience.Circles(all), ProfileAudience.Circles(setOf(FAMILY_CIRCLE_ID)).shownOn(friends, true, null))
        assertEquals(ProfileAudience.OnlyMe, ProfileAudience.Circles(setOf(FRIENDS_CIRCLE_ID)).shownOn(friends, false, null))
        assertEquals(
            ProfileAudience.Circles(emptySet(), setOf("x")),
            ProfileAudience.Circles(setOf(FRIENDS_CIRCLE_ID), setOf("x")).shownOn(friends, false, null),
        )
        assertNull(ProfileAudience.Circles(all).shownOn(friends, true, null))
        assertEquals(ProfileAudience.Public, ProfileAudience.OnlyMe.shownOn(CardAudience.Public, true, null))
        assertEquals(ProfileAudience.Public, ProfileAudience.Circles(all).shownOn(CardAudience.Public, true, null))
        assertNull(ProfileAudience.Circles(all).shownOn(CardAudience.Public, false, null))
        assertEquals(ProfileAudience.Circles(all), ProfileAudience.Public.shownOn(CardAudience.Public, false, ProfileAudience.Circles(all)))
        assertEquals(ProfileAudience.OnlyMe, ProfileAudience.Public.shownOn(CardAudience.Public, false, null))
        assertEquals(ProfileAudience.OnlyMe, ProfileAudience.Public.shownOn(CardAudience.Public, false, ProfileAudience.Circles(emptySet())))
    }

    private suspend fun Rig.delete(block: () -> Unit) {
        vm.await { !it.isContentBusy }
        val before = wire.deletes
        block()
        settle { wire.deletes != before }
        vm.await { !it.isContentBusy }
    }

    @Test
    fun hidingAPublicItemFromThePublicCardKeepsItOnEveryCircleCard() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val bio = wire.seed(ProfileAttributeTypes.BIO_SUMMARY, "anonymous", data(ProfileAttributeTypes.KEY_SHORT_BIO, "Second breakfast"))
        val rig = rig(wire)
        rig.open(CardAudience.Public)
        assertEquals(ProfileAudience.Public, rig.item(ProfileAttributeTypes.BIO_SUMMARY).audience)

        rig.write { rig.vm.toggle(bio, false) }

        assertEquals("connected", wire.putBodies.last().jsonObject.str("visibility"))
        assertEquals(listOf(FAMILY_CIRCLE_ID, FRIENDS_CIRCLE_ID, WORK_CIRCLE_ID).sorted(), rig.circleIds()?.sorted())
        assertFalse(rig.item(ProfileAttributeTypes.BIO_SUMMARY).shown)
        for (circle in listOf(friends, family, work)) {
            rig.open(circle)
            assertTrue(rig.item(ProfileAttributeTypes.BIO_SUMMARY).shown, circle.label)
        }
    }

    @Test
    fun hidingFromOneCircleCardLeavesTheOtherCardsAsTheyWere() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val phoneId = wire.seed(ProfileAttributeTypes.PHONE, "connected", data(ProfileAttributeTypes.KEY_PHONE, phone), listOf(FRIENDS_CIRCLE_ID, FAMILY_CIRCLE_ID))
        val rig = rig(wire)
        rig.open(friends)

        rig.write { rig.vm.toggle(phoneId, false) }

        assertEquals("connected", wire.putBodies.last().jsonObject.str("visibility"))
        assertEquals(listOf(FAMILY_CIRCLE_ID), rig.circleIds())
        assertEquals(0, wire.deletes)
        rig.open(family)
        assertTrue(rig.item(ProfileAttributeTypes.PHONE).shown)
    }

    @Test
    fun editingAValueRewritesTheOneRecordAndKeepsWhoSeesIt() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val phoneId = wire.seed(ProfileAttributeTypes.PHONE, "connected", data(ProfileAttributeTypes.KEY_PHONE, phone), listOf(FRIENDS_CIRCLE_ID))
        val rig = rig(wire)
        rig.open(friends)
        val item = rig.item(ProfileAttributeTypes.PHONE)
        assertEquals(phone, item.data[ProfileAttributeTypes.KEY_PHONE])

        rig.write { rig.vm.onContentEdited(phoneId, mapOf(ProfileAttributeTypes.KEY_PHONE to "+4520000000"), item.audience) }

        val put = wire.putBodies.single().jsonObject
        assertEquals(phoneId.toString(), put.str("id"))
        assertEquals("+4520000000", put.str("data", ProfileAttributeTypes.KEY_PHONE))
        assertEquals(listOf(FRIENDS_CIRCLE_ID), rig.circleIds())
        assertEquals(1, wire.storedBodies.count { it.str("type") == ProfileAttributeTypes.PHONE })
    }

    private val sheetItems: List<Pair<String, JsonObject>> = listOf(
        ProfileAttributeTypes.PHONE to data(ProfileAttributeTypes.KEY_PHONE, phone),
        ProfileAttributeTypes.EMAIL to data(ProfileAttributeTypes.KEY_EMAIL, "frodo@shire.me"),
        ProfileAttributeTypes.STATUS to data(ProfileAttributeTypes.KEY_STATUS, "Second breakfast"),
        ProfileAttributeTypes.BIO_SUMMARY to data(ProfileAttributeTypes.KEY_SHORT_BIO, "Ring bearer"),
        ProfileAttributeTypes.DISCORD to data(ProfileAttributeTypes.KEY_DISCORD, "maniac_fighter"),
        ProfileAttributeTypes.TWITTER to data(ProfileAttributeTypes.KEY_TWITTER, "frodo"),
        ProfileAttributeTypes.LINK to JsonObject(
            mapOf(
                ProfileAttributeTypes.KEY_LINK_TEXT to JsonPrimitive("Shire"),
                ProfileAttributeTypes.KEY_LINK_TARGET to JsonPrimitive("shire.me"),
            ),
        ),
    )

    @Test
    fun everyItemOffersNoSaveUntouchedAndAnAudienceOnlyChangeIsWritten() = runTest(dispatcher) {
        for ((type, stored) in sheetItems) {
            val wire = CardWireHarness()
            val id = wire.seed(type, "connected", stored, listOf(FRIENDS_CIRCLE_ID))
            val rig = rig(wire)
            rig.open(friends)
            val item = rig.vm.uiState.value.contentItems.single { it.id == id }.asEdited(null)

            assertFalse(item.differsFrom(item.data, item.audience), "$type untouched")
            val widened = ProfileAudience.Circles(setOf(FRIENDS_CIRCLE_ID, FAMILY_CIRCLE_ID))
            assertTrue(item.differsFrom(item.data, widened), "$type audience")

            rig.write { rig.vm.onContentEdited(id, item.data, widened) }

            assertEquals(1, wire.puts, type)
            assertEquals(setOf(FRIENDS_CIRCLE_ID, FAMILY_CIRCLE_ID), rig.circleIds()?.toSet(), type)
            rig.open(family)
            assertTrue(rig.vm.uiState.value.contentItems.single { it.id == id }.shown, "$type shown on the card it was added to")
        }
    }

    @Test
    fun aPhoneStoredWithSpacesSavesAnAudienceOnlyChangeAsE164() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val id = wire.seed(ProfileAttributeTypes.PHONE, "connected", data(ProfileAttributeTypes.KEY_PHONE, "+91 965 436 7034"), listOf(FRIENDS_CIRCLE_ID))
        val rig = rig(wire)
        rig.open(friends)
        val raw = rig.item(ProfileAttributeTypes.PHONE)
        val item = raw.asEdited(null)
        assertEquals("+919654367034", item.data[ProfileAttributeTypes.KEY_PHONE])
        assertFalse(item.differsFrom(item.data, item.audience))
        val widened = ProfileAudience.Circles(setOf(FRIENDS_CIRCLE_ID, FAMILY_CIRCLE_ID))

        rig.write { rig.vm.onContentEdited(id, item.data, widened) }

        assertEquals("+919654367034", wire.putBodies.single().jsonObject.str("data", ProfileAttributeTypes.KEY_PHONE))
        assertEquals(setOf(FRIENDS_CIRCLE_ID, FAMILY_CIRCLE_ID), rig.circleIds()?.toSet())
    }

    @Test
    fun anEditWithNothingChangedWritesNothing() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val id = wire.seed(ProfileAttributeTypes.DISCORD, "connected", data(ProfileAttributeTypes.KEY_DISCORD, "maniac_fighter"), listOf(FRIENDS_CIRCLE_ID))
        val rig = rig(wire)
        rig.open(friends)
        val item = rig.item(ProfileAttributeTypes.DISCORD)

        rig.vm.onContentEdited(id, item.data, item.audience)
        settle { true }

        assertEquals(0, wire.puts)
    }

    @Test
    fun removingFromACircleCardOnlyTakesThatCircleOffTheItem() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val email = wire.seed(ProfileAttributeTypes.EMAIL, "connected", data(ProfileAttributeTypes.KEY_EMAIL, "frodo@shire.me"), listOf(FRIENDS_CIRCLE_ID, WORK_CIRCLE_ID))
        val rig = rig(wire)
        rig.open(work)
        val removed = async { rig.vm.events.first { it is ProfileCardEvent.ContentRemovedFromCard } }

        rig.write { rig.vm.toggle(email, false) }

        assertIs<ProfileCardEvent.ContentRemovedFromCard>(settled(removed))
        assertEquals(listOf(FRIENDS_CIRCLE_ID), rig.circleIds())
        assertFalse(rig.item(ProfileAttributeTypes.EMAIL).shown)

        rig.write { rig.vm.onAudienceUndone() }
        assertEquals(listOf(FRIENDS_CIRCLE_ID, WORK_CIRCLE_ID).sorted(), rig.circleIds().orEmpty().sorted())
        assertTrue(rig.item(ProfileAttributeTypes.EMAIL).shown)
    }

    @Test
    fun removingAPublicItemFromACircleCardSaysRemovedFromThisCardNotNoLongerPublic() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val bio = wire.seed(ProfileAttributeTypes.BIO_SUMMARY, "anonymous", data(ProfileAttributeTypes.KEY_SHORT_BIO, "Second breakfast"))
        val rig = rig(wire)
        rig.open(work)
        val announced = async { rig.vm.events.first { it is ProfileCardEvent.ContentRemovedFromCard || it is ProfileCardEvent.AudienceChanged } }

        rig.write { rig.vm.toggle(bio, false) }

        assertIs<ProfileCardEvent.ContentRemovedFromCard>(settled(announced))
        assertFalse(rig.item(ProfileAttributeTypes.BIO_SUMMARY).shown)
    }

    @Test
    fun deletingAnItemTakesItOffEveryCard() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val email = wire.seed(ProfileAttributeTypes.EMAIL, "connected", data(ProfileAttributeTypes.KEY_EMAIL, "frodo@shire.me"), listOf(FRIENDS_CIRCLE_ID, WORK_CIRCLE_ID))
        val rig = rig(wire)
        rig.open(work)

        rig.delete { rig.vm.onContentDeleted(email) }

        assertEquals(listOf(email.toString()), wire.deletedIds.toList())
        assertEquals(0, wire.puts)
        assertTrue(rig.vm.uiState.value.contentItems.none { it.type == ProfileAttributeTypes.EMAIL })
        assertTrue(wire.profileRepository().loadAttributes().none { it.type == ProfileAttributeTypes.EMAIL })
    }

    @Test
    fun aFailedDeleteKeepsTheItemAndSaysSo() = runTest(dispatcher) {
        val wire = CardWireHarness(deleteReply = { CardWireHarness.Reply.Problem(500, "{}") })
        val email = wire.seed(ProfileAttributeTypes.EMAIL, "connected", data(ProfileAttributeTypes.KEY_EMAIL, "frodo@shire.me"), listOf(WORK_CIRCLE_ID))
        val rig = rig(wire)
        rig.open(work)
        val failed = async { rig.vm.events.first { it == ProfileCardEvent.ContentSaveFailed } }

        rig.delete { rig.vm.onContentDeleted(email) }

        settled(failed)
        assertTrue(rig.item(ProfileAttributeTypes.EMAIL).shown)
    }

    @Test
    fun hidingAnItemAlsoDeletesASameDataLeftoverThatWouldStillShowIt() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val bio = wire.seed(ProfileAttributeTypes.BIO_SUMMARY, "anonymous", data(ProfileAttributeTypes.KEY_SHORT_BIO, "Second breakfast"))
        val leftover = wire.seed(ProfileAttributeTypes.BIO_SUMMARY, "connected", data(ProfileAttributeTypes.KEY_SHORT_BIO, "Second breakfast"))
        val rig = rig(wire)
        rig.open(CardAudience.Public)

        rig.write { rig.vm.toggle(bio, false) }
        rig.vm.await { state -> state.attributes.none { it.id == leftover } }

        assertEquals(listOf(leftover.toString()), wire.deletedIds.toList())
        assertEquals(listOf(bio), rig.vm.uiState.value.attributes.filter { it.type == ProfileAttributeTypes.BIO_SUMMARY }.map { it.id })
    }

    @Test
    fun aLeftoverWithOtherDataIsShownForTheUserToRemove() = runTest(dispatcher) {
        val wire = CardWireHarness()
        wire.seed(ProfileAttributeTypes.NICKNAME, "anonymous", data(ProfileAttributeTypes.KEY_NICKNAME, "Mr. Underhill"))
        val other = wire.seed(ProfileAttributeTypes.NICKNAME, "connected", data(ProfileAttributeTypes.KEY_NICKNAME, "Ring-bearer"))
        val rig = rig(wire)

        assertEquals(listOf(other), rig.item(ProfileAttributeTypes.NICKNAME).conflicts.map { it.id })
        rig.delete { rig.vm.onContentDeleted(other) }

        assertTrue(rig.item(ProfileAttributeTypes.NICKNAME).conflicts.isEmpty())
        assertEquals("Mr. Underhill", rig.item(ProfileAttributeTypes.NICKNAME).text)
    }

    @Test
    fun detailsNoCardDrawsStillListWithWhoSeesThem() = runTest(dispatcher) {
        val wire = CardWireHarness()
        wire.seed(ProfileAttributeTypes.BIRTHDAY, "owner", data(ProfileAttributeTypes.KEY_BIRTHDAY, "2968-09-22"))
        wire.seed(ProfileAttributeTypes.NICKNAME, "connected", data(ProfileAttributeTypes.KEY_NICKNAME, "Mr. Underhill"), listOf(FRIENDS_CIRCLE_ID))
        val rig = rig(wire)
        rig.open(friends)

        val birthday = rig.item(ProfileAttributeTypes.BIRTHDAY)
        assertEquals(ProfileAudience.OnlyMe, birthday.audience)
        assertFalse(birthday.shown)
        val nickname = rig.item(ProfileAttributeTypes.NICKNAME)
        assertTrue(nickname.shown && nickname.audience != ProfileAudience.Public)
        assertEquals("Mr. Underhill", nickname.text)
    }

    @Test
    fun theSwitcherMovesTheEditorToAnotherCard() = runTest(dispatcher) {
        val wire = CardWireHarness()
        wire.seed(ProfileAttributeTypes.PHONE, "connected", data(ProfileAttributeTypes.KEY_PHONE, phone), listOf(FAMILY_CIRCLE_ID))
        val rig = rig(wire)

        rig.vm.onCardSelected(family)
        rig.vm.await { it.selectedAudience == family }
        assertTrue(rig.item(ProfileAttributeTypes.PHONE).shown)
        rig.vm.onCardSelected(work)
        rig.vm.await { it.selectedAudience == work }
        assertFalse(rig.item(ProfileAttributeTypes.PHONE).shown)
    }

    private val otherAppCircle = "3b9d1f7a5c2e4d6b8a0c1e3f5a7b9d2c"

    private fun ProfileCardViewModel.pending() = uiState.value.pendingPublic

    @Test
    fun choosingPublicAsksFirstAndOnlyTheConfirmationWrites() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val phoneId = wire.seed(ProfileAttributeTypes.PHONE, "connected", data(ProfileAttributeTypes.KEY_PHONE, phone), listOf(FRIENDS_CIRCLE_ID))
        val rig = rig(wire)

        rig.vm.onContentAudienceChosen(phoneId, ProfileAudience.Public)
        assertEquals(0, wire.puts)
        assertNotNull(rig.vm.pending())
        assertFalse(rig.vm.uiState.value.isContentBusy)

        rig.vm.onPublicCancelled()
        assertNull(rig.vm.pending())
        assertEquals(0, wire.puts)

        rig.vm.onContentAudienceChosen(phoneId, ProfileAudience.Public)
        rig.write { rig.vm.onPublicConfirmed() }
        assertNull(rig.vm.pending())
        assertEquals(ProfileVisibility.ANONYMOUS.wireValue, wire.putBodies.single().jsonObject.str("visibility"))
    }

    @Test
    fun takingTheNameOffPublicFromACircleCardAsksFirstAndOnlyTheConfirmationWrites() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val rig = rig(wire)
        rig.open(friends)
        val nameId = rig.item(ProfileAttributeTypes.NAME).id
        val draft = ProfileAudience.Circles(setOf(FRIENDS_CIRCLE_ID))

        rig.vm.onContentAudienceChosen(nameId, draft)
        assertEquals(0, wire.puts)
        assertNotNull(rig.vm.uiState.value.pendingNameless)
        assertNull(rig.vm.pending())

        rig.vm.onNamelessCancelled()
        assertNull(rig.vm.uiState.value.pendingNameless)
        assertEquals(0, wire.puts)
        assertEquals(ProfileAudience.Public, rig.item(ProfileAttributeTypes.NAME).audience)

        rig.vm.onContentAudienceChosen(nameId, draft)
        rig.write { rig.vm.onNamelessConfirmed() }
        assertNull(rig.vm.uiState.value.pendingNameless)
        assertEquals("connected", wire.putBodies.single().jsonObject.str("visibility"))
    }

    @Test
    fun choosingCirclesOrNobodyWritesWithoutAskingAndKeepsOtherAppCircles() = runTest(dispatcher) {
        val all = setOf(FAMILY_CIRCLE_ID, FRIENDS_CIRCLE_ID, WORK_CIRCLE_ID, otherAppCircle)
        val wire = CardWireHarness(circlesOnServer = all)
        val phoneId = wire.seed(ProfileAttributeTypes.PHONE, "connected", data(ProfileAttributeTypes.KEY_PHONE, phone), listOf(FRIENDS_CIRCLE_ID, otherAppCircle))
        val rig = rig(wire, serverCircles = all)

        rig.write { rig.vm.onContentAudienceChosen(phoneId, ProfileAudience.Circles(setOf(FAMILY_CIRCLE_ID), setOf(otherAppCircle))) }
        assertNull(rig.vm.pending())
        assertEquals(listOf(FAMILY_CIRCLE_ID, otherAppCircle).sorted(), rig.circleIds()?.sorted())

        rig.write { rig.vm.onContentAudienceChosen(phoneId, ProfileAudience.OnlyMe) }
        assertNull(rig.vm.pending())
        assertEquals(ProfileVisibility.OWNER.wireValue, wire.putBodies.last().jsonObject.str("visibility"))
    }

    @Test
    fun addingOnThePublicCardAsksForANewItemAndForAnExistingPrivateOne() = runTest(dispatcher) {
        val wire = CardWireHarness()
        wire.seed(ProfileAttributeTypes.PHONE, "owner", JsonObject(emptyMap()))
        val rig = rig(wire)
        rig.open(CardAudience.Public)

        rig.vm.onContentAdded(ProfileAttributeTypes.EMAIL, mapOf(ProfileAttributeTypes.KEY_EMAIL to "frodo@shire.me"))
        assertEquals(0, wire.puts)
        assertEquals(ProfileAudience.Public, rig.vm.pending()?.audience)
        rig.vm.onPublicCancelled()

        rig.vm.onContentAdded(ProfileAttributeTypes.PHONE, mapOf(ProfileAttributeTypes.KEY_PHONE to phone))
        assertEquals(0, wire.puts)
        assertNotNull(rig.vm.pending()?.existing)
        rig.write { rig.vm.onPublicConfirmed() }
        assertEquals(ProfileVisibility.ANONYMOUS.wireValue, wire.putBodies.single().jsonObject.str("visibility"))
    }

    @Test
    fun editingToPublicAsksUnlessTheItemIsAlreadyPublic() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val privatePhone = wire.seed(ProfileAttributeTypes.PHONE, "owner", data(ProfileAttributeTypes.KEY_PHONE, phone))
        val publicEmail = wire.seed(ProfileAttributeTypes.EMAIL, "anonymous", data(ProfileAttributeTypes.KEY_EMAIL, "frodo@shire.me"))
        val rig = rig(wire)

        rig.vm.onContentEdited(privatePhone, mapOf(ProfileAttributeTypes.KEY_PHONE to "+4520000000"), ProfileAudience.Public)
        assertEquals(0, wire.puts)
        assertNotNull(rig.vm.pending())
        rig.vm.onPublicCancelled()

        rig.write { rig.vm.onContentEdited(publicEmail, mapOf(ProfileAttributeTypes.KEY_EMAIL to "baggins@bagend.me"), ProfileAudience.Public) }
        assertNull(rig.vm.pending())
        assertEquals(1, wire.puts)
    }

    @Test
    fun undoAfterAnAudienceChangeRestoresThePreviousAclExactly() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val phoneId = wire.seed(ProfileAttributeTypes.PHONE, "connected", data(ProfileAttributeTypes.KEY_PHONE, phone), listOf(FRIENDS_CIRCLE_ID, FAMILY_CIRCLE_ID))
        val rig = rig(wire)
        val before = rig.vm.uiState.value.attributes.single { it.id == phoneId }.acl
        val changed = async { rig.vm.events.first { it is ProfileCardEvent.AudienceChanged } }

        rig.vm.onContentAudienceChosen(phoneId, ProfileAudience.Public)
        rig.write { rig.vm.onPublicConfirmed() }
        val event = assertIs<ProfileCardEvent.AudienceChanged>(settled(changed))
        assertTrue(event.nowPublic)

        rig.write { rig.vm.onAudienceUndone() }

        assertEquals(before.circleIdList, rig.circleIds())
        assertEquals("connected", wire.putBodies.last().jsonObject.str("visibility"))
        assertEquals(before, rig.vm.uiState.value.attributes.single { it.id == phoneId }.acl)
    }

    private fun Rig.cardPuts() = wire.putBodies.map { it.jsonObject }.filter { it.str("type") == ProfileAttributeTypes.PROFILE_CARD }

    private fun JsonObject.fieldIds(vararg path: String) =
        path.fold(this as JsonElement?) { node, key -> (node as? JsonObject)?.get(key) }?.jsonArray?.map { it.jsonPrimitive.content }

    @Test
    fun hidingAPublicFieldFromTheFriendsCardLeavesItPublicAndOffThatCardOnly() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val bio = wire.seed(ProfileAttributeTypes.BIO_SUMMARY, "anonymous", data(ProfileAttributeTypes.KEY_SHORT_BIO, "Second breakfast"))
        val rig = rig(wire, withCards = true)
        rig.open(friends)
        assertEquals("Second breakfast", rig.rendered { it.data.bio != null }.data.bio)

        rig.vm.onFieldShown(bio, false)
        settle { rig.cardPuts().any { it.fieldIds("data", "overrides", "fields", "hidden") == listOf(bio.toString()) } }

        val item = rig.item(ProfileAttributeTypes.BIO_SUMMARY)
        assertTrue(item.shown && item.hidden && !item.onCard)
        assertEquals(ProfileAudience.Public, item.audience)
        assertNull(rig.rendered { it.data.bio == null }.data.bio)
        assertTrue(wire.putBodies.none { it.jsonObject.str("type") == ProfileAttributeTypes.BIO_SUMMARY })
        assertEquals(listOf(FRIENDS_CIRCLE_ID), rig.cardPuts().last()["circleIds"]!!.jsonArray.map { it.jsonPrimitive.content })

        rig.open(CardAudience.Public)
        assertEquals("Second breakfast", rig.rendered { it.data.bio != null }.data.bio)
        assertTrue(rig.item(ProfileAttributeTypes.BIO_SUMMARY).onCard)
        rig.open(family)
        assertEquals("Second breakfast", rig.rendered { it.data.bio != null }.data.bio)

        rig.open(friends)
        assertNull(rig.rendered { it.data.bio == null }.data.bio)
        rig.vm.onFieldShown(bio, true)
        assertEquals("Second breakfast", rig.rendered { it.data.bio != null }.data.bio)
        settle { rig.cardPuts().last()["data"]!!.jsonObject["overrides"]?.jsonObject?.get("fields") == null }
    }

    @Test
    fun theNameCannotBeSwitchedOffThePublicCard() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val rig = rig(wire, withCards = true)
        rig.open(CardAudience.Public)
        val name = rig.item(ProfileAttributeTypes.NAME)
        assertTrue(name.required && !name.hidden)

        rig.vm.onFieldShown(name.id, false)

        assertEquals(0, wire.puts)
        assertTrue(rig.item(ProfileAttributeTypes.NAME).onCard)
        assertEquals("Frodo", rig.host.rendered.last().data.displayName)
    }

    @Test
    fun hidingTheRestOfThePublicCardStillLeavesAValidCardWithItsName() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val bio = wire.seed(ProfileAttributeTypes.BIO_SUMMARY, "anonymous", data(ProfileAttributeTypes.KEY_SHORT_BIO, "Second breakfast"))
        val status = wire.seed(ProfileAttributeTypes.STATUS, "anonymous", data(ProfileAttributeTypes.KEY_STATUS, "Elevenses"))
        val rig = rig(wire, withCards = true)
        rig.open(CardAudience.Public)

        rig.vm.onFieldShown(bio, false)
        rig.vm.onFieldShown(status, false)

        val card = rig.rendered { it.data.bio == null && it.data.headline == null }
        assertEquals("Frodo", card.data.displayName)
        assertEquals(setOf(bio.toString(), status.toString()), rig.vm.uiState.value.selectedCard!!.overrides.fields!!.hidden!!.toSet())
    }

    @Test
    fun theOrderSetInTheEditorIsTheOrderOnTheCardAndIsStoredWithIt() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val ids = listOf("a", "b", "c").map {
            wire.seed(ProfileAttributeTypes.LINK, "anonymous", JsonObject(mapOf(
                ProfileAttributeTypes.KEY_LINK_TARGET to JsonPrimitive("https://shire.example/$it"),
                ProfileAttributeTypes.KEY_LINK_TEXT to JsonPrimitive(it),
            )))
        }
        val rig = rig(wire, withCards = true)
        rig.open(friends)
        val before = rig.rendered { it.data.links.size == 3 }.data.links.map { it.text }
        val reversed = rig.vm.uiState.value.contentItems.filter { it.type == ProfileAttributeTypes.LINK }.map { it.id }.reversed()

        rig.vm.onFieldsReordered(reversed)
        settle { rig.cardPuts().any { it.fieldIds("data", "overrides", "fields", "order") == reversed.map(Uuid::toString) } }

        assertEquals(before.reversed(), rig.rendered { p -> p.data.links.map { it.text } == before.reversed() }.data.links.map { it.text })
        assertEquals(reversed, rig.vm.uiState.value.contentItems.filter { it.type == ProfileAttributeTypes.LINK }.map { it.id })
        assertTrue(ids.toSet() == reversed.toSet())
        rig.open(CardAudience.Public)
        assertEquals(before, rig.rendered { it.data.links.size == 3 }.data.links.map { it.text })
    }

    @Test
    fun reorderingTwoSocialsChangesTheRenderedSocialsAndIsStoredByAttributeId() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val twitter = wire.seed(ProfileAttributeTypes.TWITTER, "anonymous", data(ProfileAttributeTypes.KEY_TWITTER, "frodo"))
        val instagram = wire.seed(ProfileAttributeTypes.INSTAGRAM, "anonymous", data(ProfileAttributeTypes.KEY_INSTAGRAM, "frodo.b"))
        val rig = rig(wire, withCards = true)
        rig.open(friends)
        assertEquals(
            listOf(ProfileAttributeTypes.KEY_TWITTER, ProfileAttributeTypes.KEY_INSTAGRAM),
            rig.rendered { it.data.socials.size == 2 }.data.socials.map { it.type },
        )

        rig.vm.onFieldsReordered(listOf(instagram, twitter))
        settle { rig.cardPuts().any { it.fieldIds("data", "overrides", "fields", "order") == listOf(instagram.toString(), twitter.toString()) } }

        assertEquals(
            listOf(ProfileAttributeTypes.KEY_INSTAGRAM, ProfileAttributeTypes.KEY_TWITTER),
            rig.rendered { p -> p.data.socials.firstOrNull()?.type == ProfileAttributeTypes.KEY_INSTAGRAM }.data.socials.map { it.type },
        )

        rig.open(CardAudience.Public)
        assertEquals(
            listOf(ProfileAttributeTypes.KEY_TWITTER, ProfileAttributeTypes.KEY_INSTAGRAM),
            rig.rendered { it.data.socials.size == 2 }.data.socials.map { it.type },
        )
    }

    @Test
    fun aLinkStarredInTheEditorIsTheFeaturedLinkOnTheCardScreenWithoutARestart() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val test = wire.seed(ProfileAttributeTypes.LINK, "anonymous", JsonObject(mapOf(
            ProfileAttributeTypes.KEY_LINK_TARGET to JsonPrimitive("https://shire.example/test"),
            ProfileAttributeTypes.KEY_LINK_TEXT to JsonPrimitive("test"),
        )))
        val stored = ProfileCard(Uuid.NIL, Uuid.NIL, CardAudience.Public, CardDesign.LINKS, CardOverrides(fields = CardFields(featured = test.toString())))
        wire.seed(Uuid.random(), Uuid.random(), ProfileAttributeTypes.PROFILE_CARD, "anonymous", stored.toData(), PUBLIC_CARD_PRIORITY, null)
        val rig = rig(wire, withCards = true)
        rig.host.onRender = { rig.host.send(CardEvent.Ready(layout = it.design, ms = 1)) }
        rig.host.onPaintRequest = { rig.host.send(CardEvent.Painted) }
        rig.open(CardAudience.Public)
        fun featured(payload: CardPayload) = payload.data.links.singleOrNull { it.featured == true }?.text
        fun storedFeatured() = rig.cardPuts().lastOrNull()?.str("data", "overrides", "fields", "featured")

        assertEquals("test", featured(rig.host.rendered.last()))
        rig.vm.onContentEditorShown()
        rig.write {
            rig.vm.onContentAdded(ProfileAttributeTypes.LINK, mapOf(
                ProfileAttributeTypes.KEY_LINK_TEXT to "GitHub",
                ProfileAttributeTypes.KEY_LINK_TARGET to "https://github.com/frodo",
            ))
            if (rig.vm.uiState.value.pendingPublic != null) rig.vm.onPublicConfirmed()
        }
        val github = rig.vm.uiState.value.attributes.single { it.string(ProfileAttributeTypes.KEY_LINK_TEXT) == "GitHub" }.id
        rig.vm.captureEditorTiles()

        rig.vm.onLinkFeatured(github, true)
        settle { storedFeatured() == github.toString() }
        assertEquals("GitHub", featured(rig.rendered { featured(it) == "GitHub" }))
        val afterStar = rig.host.rendered.size
        rig.vm.captureEditorTiles()

        rig.vm.onEditorClosed()
        rig.vm.onPreviewDiscarded()
        val loads = rig.source.attributeLoads
        rig.vm.onScreenShown()
        settle { rig.source.attributeLoads > loads }
        rig.vm.captureEditorTiles()

        assertEquals("GitHub", featured(rig.host.rendered.last()))
        val since = rig.host.rendered.drop(afterStar).filter { it.data.links.size == 2 }
        assertEquals(emptyList(), since.filter { featured(it) == "test" }.map { it.audience?.kind })
    }

    @Test
    fun theNameStatusAndBioHaveNoOrderOfTheirOwn() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val bio = wire.seed(ProfileAttributeTypes.BIO_SUMMARY, "anonymous", data(ProfileAttributeTypes.KEY_SHORT_BIO, "Second breakfast"))
        val status = wire.seed(ProfileAttributeTypes.STATUS, "anonymous", data(ProfileAttributeTypes.KEY_STATUS, "Elevenses"))
        val rig = rig(wire, withCards = true)
        rig.open(friends)
        val before = rig.rendered { it.data.bio != null && it.data.headline != null }
        val puts = wire.puts

        rig.vm.onFieldsReordered(listOf(bio, status))
        settle { true }

        assertEquals(puts, wire.puts)
        assertNull(rig.vm.uiState.value.selectedCard!!.overrides.fields)
        assertEquals(before.data, rig.host.rendered.last().data)
    }

    @Test
    fun aFieldAddedAfterTheOrderWasSetAppearsAtTheEnd() {
        val first = Uuid.random()
        val second = Uuid.random()
        val added = Uuid.random()
        val fields = CardFields(order = listOf(second.toString(), first.toString()))
        assertEquals(listOf(second, first, added), listOf(first, added, second).inCardOrder(fields) { it.toString() })
    }

    @Test
    fun fieldChoicesNeverTouchAccessAndPruneIdsOfDeletedFields() {
        val kept = Uuid.random().toString()
        val gone = Uuid.random().toString()
        val hidden = CardFields().withHidden(kept, hidden = true, known = setOf(kept)).withHidden(gone, hidden = true, known = setOf(kept))
        assertEquals(CardFields(hidden = listOf(kept)), hidden)
        assertNull(hidden.withHidden(kept, hidden = false, known = setOf(kept)))
        assertNull(CardFields(order = listOf(kept, gone)).withOrder(listOf(kept), setOf(kept)))
    }

    private val storedThumb = CardOwnPhoto("thumb-stored", LINK_THUMB_KEY)

    private fun CardWireHarness.seedLink(): Uuid = seed(
        ProfileAttributeTypes.LINK,
        "anonymous",
        CardLinkLook.withThumb(
            JsonObject(
                mapOf(
                    ProfileAttributeTypes.KEY_LINK_TEXT to JsonPrimitive("Shire Weekly"),
                    ProfileAttributeTypes.KEY_LINK_TARGET to JsonPrimitive("https://shire.example/weekly"),
                    ProfileAttributeTypes.KEY_LINK_STYLE to JsonPrimitive(CardLinkLook.THUMB),
                ),
            ),
            storedThumb,
        ),
    )

    @Test
    fun aPickedLinkImageIsUploadedUnderTheLinksRulesAndReplacesTheStoredOne() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val id = wire.seedLink()
        val photos = ProfileCardViewModelTest.FakePhotoStore()
        val rig = rig(wire, photos = photos)
        rig.open(CardAudience.Public)
        val item = rig.vm.uiState.value.contentItems.single { it.id == id }

        rig.write { rig.vm.onContentEdited(id, item.data, item.audience, LinkThumbEdit.Picked { byteArrayOf(1) }) }

        val put = wire.putBodies.last().jsonObject
        assertEquals("thumb-1", put.str("data", ProfileAttributeTypes.KEY_LINK_THUMB, "fileId"))
        assertEquals(CardLinkLook.THUMB, put.str("data", ProfileAttributeTypes.KEY_LINK_STYLE))
        assertEquals(ProfileVisibility.ANONYMOUS.wireValue, photos.linkThumbAcls.single().requiredSecurityGroup)
        assertEquals(listOf(storedThumb), photos.deleted.first { it.isNotEmpty() })
    }

    @Test
    fun aLinkTakenOffThePublicCardTakesItsImageAlongUnderItsNewReaders() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val id = wire.seedLink()
        val photos = ProfileCardViewModelTest.FakePhotoStore()
        val rig = rig(wire, photos = photos)
        rig.open(CardAudience.Public)

        rig.write { rig.vm.toggle(id, false) }

        val acl = photos.linkThumbAcls.single()
        assertEquals(ProfileVisibility.CONNECTED.wireValue, acl.requiredSecurityGroup)
        assertEquals(rig.circleIds()?.toSet(), acl.circleIdList?.toSet())
        assertEquals("thumb-1", wire.putBodies.last().jsonObject.str("data", ProfileAttributeTypes.KEY_LINK_THUMB, "fileId"))
        assertEquals(listOf(storedThumb), photos.deleted.first { it.isNotEmpty() })
    }

    @Test
    fun aPageWithNoImageSaysSoAndStillSavesTheLink() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val rig = rig(wire, photos = ProfileCardViewModelTest.FakePhotoStore())
        rig.open(CardAudience.Public)
        val missing = async { rig.vm.events.first { it == ProfileCardEvent.LinkPageImageMissing } }

        rig.write {
            rig.vm.onContentAdded(
                ProfileAttributeTypes.LINK,
                mapOf(
                    ProfileAttributeTypes.KEY_LINK_TEXT to "Shire Weekly",
                    ProfileAttributeTypes.KEY_LINK_TARGET to "https://shire.example/weekly",
                    ProfileAttributeTypes.KEY_LINK_STYLE to CardLinkLook.THUMB,
                ),
                LinkThumbEdit.FromPage,
            )
            if (rig.vm.uiState.value.pendingPublic != null) rig.vm.onPublicConfirmed()
        }

        missing.await()
        val put = wire.putBodies.last().jsonObject
        assertEquals("Shire Weekly", put.str("data", ProfileAttributeTypes.KEY_LINK_TEXT))
        assertEquals("https://shire.example/weekly", put.str("data", ProfileAttributeTypes.KEY_LINK_TARGET))
        assertEquals(CardLinkLook.THUMB, put.str("data", ProfileAttributeTypes.KEY_LINK_STYLE))
        assertNull(put["data"]!!.jsonObject[ProfileAttributeTypes.KEY_LINK_THUMB])
        assertFalse(rig.vm.uiState.value.isContentBusy)
    }

    private suspend fun TestScope.assertAFailedImageKeepsTheStoredOneAndSavesTheLink(photos: ProfileCardViewModelTest.FakePhotoStore, pick: LinkThumbEdit.Picked) {
        val wire = CardWireHarness()
        val id = wire.seedLink()
        val rig = rig(wire, photos = photos)
        rig.open(CardAudience.Public)
        val item = rig.vm.uiState.value.contentItems.single { it.id == id }
        val failed = async { rig.vm.events.first { it is ProfileCardEvent.LinkImageFailed } }

        rig.write { rig.vm.onContentEdited(id, item.data + (ProfileAttributeTypes.KEY_LINK_TEXT to "Shire Daily"), item.audience, pick) }

        failed.await()
        val put = wire.putBodies.last().jsonObject
        assertEquals("Shire Daily", put.str("data", ProfileAttributeTypes.KEY_LINK_TEXT))
        assertEquals(storedThumb.fileId, put.str("data", ProfileAttributeTypes.KEY_LINK_THUMB, "fileId"))
        assertTrue(photos.deleted.value.isEmpty())
    }

    @Test
    fun aPickedImageThatCantBeReadSaysSoAndStillSavesTheLinkWithItsStoredImage() = runTest(dispatcher) {
        assertAFailedImageKeepsTheStoredOneAndSavesTheLink(ProfileCardViewModelTest.FakePhotoStore(), LinkThumbEdit.Picked { error("unreadable") })
    }

    @Test
    fun aLinkImageThatFailsToUploadSaysSoAndStillSavesTheLinkWithItsStoredImage() = runTest(dispatcher) {
        assertAFailedImageKeepsTheStoredOneAndSavesTheLink(
            ProfileCardViewModelTest.FakePhotoStore().apply { failLinkThumbUploads = true },
            LinkThumbEdit.Picked { byteArrayOf(1) },
        )
    }

    @Test
    fun aNewImageThatFailsWithNothingElseChangedSavesNothing() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val id = wire.seedLink()
        val rig = rig(wire, photos = ProfileCardViewModelTest.FakePhotoStore())
        rig.open(CardAudience.Public)
        val item = rig.vm.uiState.value.contentItems.single { it.id == id }
        val failed = async { rig.vm.events.first { it is ProfileCardEvent.LinkImageFailed } }
        val before = wire.puts

        rig.vm.onContentEdited(id, item.data, item.audience, LinkThumbEdit.Picked { error("unreadable") })

        failed.await()
        rig.vm.await { !it.isContentBusy }
        assertEquals(before, wire.puts)
        assertEquals(1, rig.vm.uiState.value.contentFailures)
    }

    @Test
    fun aLinkWhoseStoredImageCantFollowItToNewReadersIsNotSaved() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val id = wire.seedLink()
        val photos = ProfileCardViewModelTest.FakePhotoStore().apply { failLinkThumbUploads = true }
        val rig = rig(wire, photos = photos)
        rig.open(CardAudience.Public)
        val failed = async { rig.vm.events.first { it is ProfileCardEvent.LinkImageFailed } }
        val before = wire.puts

        rig.vm.toggle(id, false)

        failed.await()
        rig.vm.await { !it.isContentBusy }
        assertEquals(before, wire.puts)
    }

    @Test
    fun aSaveCancelledWhileTheLinkWriteIsOutKeepsBothImages() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val id = wire.seedLink()
        val photos = ProfileCardViewModelTest.FakePhotoStore()
        val rig = rig(wire, photos = photos)
        rig.open(CardAudience.Public)
        val item = rig.vm.uiState.value.contentItems.single { it.id == id }
        val sent = CompletableDeferred<Unit>()
        wire.putGate = { sent.complete(Unit); awaitCancellation() }

        rig.vm.onContentEdited(id, item.data, item.audience, LinkThumbEdit.Picked { byteArrayOf(1) })
        sent.await()
        rig.vm.viewModelScope.cancel()

        val deleted = withContext(Dispatchers.Default) { withTimeoutOrNull(2_000) { photos.deleted.first { it.isNotEmpty() } } }
        assertNull(deleted)
    }

    @Test
    fun aThumbnailDeleteThatFailsIsRetriedUntilTheFileIsGone() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val id = wire.seedLink()
        val photos = ProfileCardViewModelTest.FakePhotoStore().apply { failDeletes = 1 }
        val rig = rig(wire, photos = photos)
        rig.open(CardAudience.Public)

        rig.vm.onContentDeleted(id)

        val deleted = withContext(Dispatchers.Default) { withTimeout(15_000) { photos.deleted.first { it.isNotEmpty() } } }
        assertEquals(listOf(storedThumb), deleted)
    }

    @Test
    fun aSaveCancelledWhileTheImageUploadsDeletesTheUploadedFile() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val id = wire.seedLink()
        val gate = CompletableDeferred<Unit>()
        val photos = ProfileCardViewModelTest.FakePhotoStore().apply { uploadGate = gate }
        val rig = rig(wire, photos = photos)
        rig.open(CardAudience.Public)
        val item = rig.vm.uiState.value.contentItems.single { it.id == id }

        rig.vm.onContentEdited(id, item.data, item.audience, LinkThumbEdit.Picked { byteArrayOf(1) })
        photos.uploadStarted.await()
        rig.vm.viewModelScope.cancel()
        gate.complete(Unit)

        val deleted = withContext(Dispatchers.Default) { withTimeout(15_000) { photos.deleted.first { it.isNotEmpty() } } }
        assertEquals(listOf(CardOwnPhoto("thumb-1", LINK_THUMB_KEY)), deleted)
    }

    @Test
    fun aDeletedLinkTakesItsImageWithIt() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val id = wire.seedLink()
        val photos = ProfileCardViewModelTest.FakePhotoStore()
        val rig = rig(wire, photos = photos)
        rig.open(CardAudience.Public)

        rig.vm.onContentDeleted(id)

        assertEquals(listOf(storedThumb), photos.deleted.first { it.isNotEmpty() })
    }

}
