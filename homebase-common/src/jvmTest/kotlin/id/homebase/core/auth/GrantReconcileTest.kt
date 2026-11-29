package id.homebase.core.auth

import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.common.OdinId
import id.homebase.core.config.LabeledDrive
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

    private fun labeled(alias: Uuid, owner: OdinId? = null) = LabeledDrive(TargetDrive(alias, Uuid.random()), "Drive", owner)

    @Test
    fun aGrantedOrMandatoryDriveA403UnmountedIsMountedAgain() {
        val chatDrive = labeled(chat)
        val vault = labeled(granted1)
        val remount = drivesToRemount(listOf(chatDrive, labeled(contacts)), listOf(vault), active = setOf(contacts), granted = setOf(norm(chat), norm(granted1)))
        assertEquals(listOf(chatDrive, vault), remount)
    }

    @Test
    fun aMandatoryDriveStillWithoutItsGrantStaysOut() {
        // Mounted again, it would only 403 and open the dialog once more.
        assertTrue(drivesToRemount(listOf(labeled(chat)), emptyList(), active = emptySet(), granted = setOf(norm(granted1))).isEmpty())
    }

    @Test
    fun aDriveStillWithoutItsGrantOrStillMountedStaysAsItIs() {
        val registered = listOf(labeled(revoked), labeled(granted1))
        assertTrue(drivesToRemount(emptyList(), registered, active = setOf(granted1), granted = setOf(norm(granted1))).isEmpty())
    }

    @Test
    fun aPeerOwnersDriveIsNotMountedAgainHere() {
        val peer = labeled(granted1, OdinId("frodo.dotyou.cloud"))
        assertTrue(drivesToRemount(emptyList(), listOf(peer), active = emptySet(), granted = setOf(norm(granted1))).isEmpty())
    }

    @Test
    fun aMandatoryDriveAlsoInTheRegistryIsMountedOnce() {
        val chatDrive = labeled(chat)
        assertEquals(listOf(chatDrive), drivesToRemount(listOf(chatDrive), listOf(labeled(chat)), active = emptySet(), granted = setOf(norm(chat))))
    }
}
