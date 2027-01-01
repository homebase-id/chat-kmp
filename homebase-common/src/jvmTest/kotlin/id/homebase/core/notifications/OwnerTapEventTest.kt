package id.homebase.core.notifications

import id.homebase.core.config.MAIL_APP_ID
import id.homebase.core.config.OWNER_APP_ID
import id.homebase.core.notifications.NotificationNavigationEvent.OpenApp
import id.homebase.core.notifications.NotificationNavigationEvent.OpenContact
import id.homebase.core.notifications.NotificationNavigationEvent.OpenNewContacts
import id.homebase.core.notifications.NotificationNavigationEvent.OpenSecurity
import id.homebase.core.ui.navigation.Route
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The ids are the server's own, written out: a typo in the app's constants has to fail here. */
class OwnerTapEventTest {
    private val sam = "sam.dotyou.cloud"

    private val aboutAPerson = mapOf(
        "follower" to "2cc468af-109b-4216-8119-542401e32f4d",
        "connection request" to "8ee62e9e-c224-47ad-b663-21851207f768",
        "connection accepted" to "79f0932a-056e-490b-8208-3a820ad7c321",
        "location accessed" to "b6f6a8f2-3a1e-4c2a-9d3e-2f0a7c9e1b44",
    )

    @Test
    fun aNotificationAboutAPersonOpensTheirContactPage() {
        // Contacts are keyed by the lowercased domain.
        for ((name, typeId) in aboutAPerson) assertEquals(OpenContact(sam), buildOwnerTapEvent(typeId, " Sam.DotYou.Cloud "), name)
    }

    @Test
    fun withoutASenderItOpensContacts() {
        for ((name, typeId) in aboutAPerson) for (sender in listOf(null, "  ")) {
            assertEquals(OpenNewContacts, buildOwnerTapEvent(typeId, sender), name)
        }
    }

    @Test
    fun anIntroductionOpensContactsAndNotTheIntroducer() {
        for (typeId in listOf("f100bfa0-ac4e-468a-9322-bdaf6059ec8a", "f56ee792-56dd-45fd-8f9e-f96bb5d0e3de")) {
            assertEquals(OpenNewContacts, buildOwnerTapEvent(typeId, sam))
        }
    }

    @Test
    fun helpingAFriendRecoverOpensSecurityAtTheirRequests() {
        for (typeId in listOf("c5e3a188-487f-4162-8b37-ee6c6f4a27ef", "260e370d-85d5-4ed9-92ed-bb2b36b0f73c")) {
            assertEquals(OpenSecurity(helpOthers = true), buildOwnerTapEvent(typeId, sam))
        }
    }

    @Test
    fun yourOwnRecoveryOpensSecurity() {
        for (typeId in listOf("e1cb2e75-2002-4ce0-a2e3-f228579229ef", "0df41b47-939e-47c0-8439-d38ce8b4d048", "959f197f-4f97-4ff1-b36e-eb237b79eda1")) {
            assertEquals(OpenSecurity(helpOthers = false), buildOwnerTapEvent(typeId, sam))
        }
    }

    @Test
    fun anUnknownTypeOpensTheAppsHome() =
        assertEquals(OpenApp(Route.Home), buildOwnerTapEvent("11111111-2222-4333-8444-555555555555", sam))

    @Test
    fun tappingAnOwnerOrMailNotificationStaysInTheApp() = runTest {
        val service = notificationService(backgroundScope)
        service.handleNotificationClicked(push(OWNER_APP_ID, "2cc468af-109b-4216-8119-542401e32f4d", senderId = sam))
        assertEquals(OpenContact(sam), service.navigationEvents.first())
        service.handleNotificationClicked(push(MAIL_APP_ID, "11111111-2222-4333-8444-555555555555"))
        assertEquals(OpenApp(Route.Email), service.navigationEvents.first())
    }
}
