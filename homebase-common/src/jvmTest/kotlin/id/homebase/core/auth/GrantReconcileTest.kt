package id.homebase.core.auth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class GrantReconcileTest {

    private val chat = Uuid.random()
    private val contacts = Uuid.random()
    private val granted1 = Uuid.random()
    private val revoked = Uuid.random()
    private val mandatory = setOf(chat, contacts)

    private fun norm(u: Uuid) = normalizeDriveId(u.toString())

    @Test
    fun prunesAnActiveOptionalDriveNotInTheGrantSet() {
        val active = setOf(chat, granted1, revoked)
        val granted = setOf(norm(granted1)) // chat is mandatory; revoked has no grant
        assertEquals(listOf(revoked), drivesToPrune(active, mandatory, granted))
    }

    @Test
    fun neverPrunesMandatoryDrivesEvenIfNotGranted() {
        val active = setOf(chat, contacts, granted1)
        val granted = setOf(norm(granted1)) // chat/contacts absent from grants but mandatory
        assertTrue(drivesToPrune(active, mandatory, granted).isEmpty())
    }

    @Test
    fun keepsAllWhenEveryActiveDriveIsGranted() {
        val active = setOf(chat, granted1)
        val granted = setOf(norm(granted1))
        assertTrue(drivesToPrune(active, mandatory, granted).isEmpty())
    }

    @Test
    fun emptyGrantSetPrunesEveryNonMandatoryDrive() {
        val active = setOf(chat, granted1, revoked)
        assertEquals(setOf(granted1, revoked), drivesToPrune(active, mandatory, emptySet()).toSet())
    }

    @Test
    fun grantMatchIsHyphenAndCaseInsensitive() {
        // grant stored normalized (lowercased, hyphen-stripped); active drive id has hyphens/upper.
        val active = setOf(granted1)
        val granted = setOf(granted1.toString().lowercase().replace("-", ""))
        assertTrue(drivesToPrune(active, mandatory, granted).isEmpty())
    }

    @Test
    fun aDeniedDriveWhoseGrantIsBackIsMountedAgainAndOneStillWithoutItIsNot() {
        val denied = mapOf(chat to "Chat", granted1 to "Vault", revoked to "Moments")
        assertEquals(mapOf(chat to "Chat", granted1 to "Vault"), deniedNowGranted(denied, granted = setOf(norm(chat), norm(granted1))))
    }

    @Test
    fun nothingDeniedMountsNothing() {
        assertTrue(deniedNowGranted(emptyMap(), granted = setOf(norm(chat))).isEmpty())
    }
}
