package id.homebase.api.youauth

import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class ChatGrantTrimTest {
    private val vault = Uuid.random()
    private val photos = Uuid.random()
    private val chat = Uuid.random()
    private val anonymous = Uuid.random()

    private fun grant(alias: Uuid, permission: List<DrivePermission> = listOf(DrivePermission.Read, DrivePermission.Write), storageKey: Boolean = true) =
        DriveGrant(PermissionedDrive(DriveReference(alias.toString(), Uuid.random().toString()), permission), hasStorageKey = storageKey)

    private fun read(vararg grants: DriveGrant) =
        SecurityContext(CallerContext(securityLevel = "app"), PermissionContext(listOf(PermissionGroup(driveGrants = grants.toList()))))

    @Test
    fun onlyTheMiniAppsDrivesThisAppStillHoldsAreDroppedAndNothingIsSentOnceItHoldsNone() = runTest {
        val dropped = mutableListOf<Set<Uuid>>()
        val trim = ChatGrantTrim({ it in setOf(vault, photos, anonymous) }, emptySet(), { ids -> dropped += ids.toSet(); error("refused") }, backgroundScope)

        trim.trim(read(grant(vault), grant(chat), grant(anonymous, listOf(DrivePermission.Read), storageKey = false)))
        runCurrent()
        trim.trim(read(grant(vault), grant(photos, listOf(DrivePermission.Write), storageKey = false)))
        runCurrent()
        trim.trim(read(grant(chat)))
        runCurrent()

        assertEquals(listOf(setOf(vault), setOf(vault, photos)), dropped)
    }

    @Test
    fun aKeptMiniAppDriveIsNeverDropped() = runTest {
        val feed = Uuid.random()
        val dropped = mutableListOf<Set<Uuid>>()
        val trim = ChatGrantTrim({ it in setOf(vault, feed) }, setOf(feed), { ids -> dropped += ids.toSet() }, backgroundScope)

        trim.trim(read(grant(feed), grant(vault)))
        runCurrent()
        trim.trim(read(grant(feed)))
        runCurrent()

        assertEquals(listOf(setOf(vault)), dropped)
    }
}
