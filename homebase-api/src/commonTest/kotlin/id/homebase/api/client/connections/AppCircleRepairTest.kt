package id.homebase.api.client.connections

import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.youauth.AppCircleDeclaration
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.TargetDriveAccessRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class AppCircleRepairTest {
    private val drive = "a1b2c3d4e5f60718293a4b5c6d7e8f90"
    private val type = "0f1e2d3c4b5a69788796a5b4c3d2e1f0"
    private val other = "11112222333344445555666677778888"

    private val declared = AppCircleDeclaration(
        slug = "filesync",
        name = "Filesync",
        description = "",
        emoji = "",
        drives = listOf(TargetDriveAccessRequest(drive, type, "Filesync", "", listOf(DrivePermission.Read, DrivePermission.React, DrivePermission.Comment))),
    )

    private fun circle(vararg grants: Pair<String, String>) = RedactedCircleDefinition(
        id = "00112233445566778899aabbccddeeff",
        name = "Filesync",
        slug = "filesync",
        permissions = RedactedPermissionSet(listOf(10)),
        driveGrants = grants.map { (alias, permission) -> RedactedCircleDriveGrant(RedactedPermissionedDrive(RedactedTargetDrive(alias, type), permission)) },
    )

    private fun CircleDefinitionUpdate.permissionsOn(alias: String) =
        driveGrants.single { it.permissionedDrive.drive.alias.toHexString() == alias }.permissionedDrive.permission.values

    @Test
    fun aReadOnlyCircleIsWidenedInPlace() {
        val update = assertNotNull(circle(drive to "read").widenedTo(declared))
        assertEquals(listOf(DrivePermission.Read, DrivePermission.React, DrivePermission.Comment), update.permissionsOn(drive))
        assertEquals("00112233445566778899aabbccddeeff", update.id)
        assertEquals("filesync", update.slug)
        assertEquals(listOf(10), update.permissions.keys)
    }

    @Test
    fun aCircleAtItsDeclarationIsLeftAlone() {
        assertNull(circle(drive to "read,react,comment").widenedTo(declared))
    }

    @Test
    fun nothingIsNarrowedAndOtherDrivesStay() {
        val update = assertNotNull(circle(drive to "read,write", other to "read").widenedTo(declared))
        assertEquals(readWrite, update.permissionsOn(drive))
        assertEquals(listOf(DrivePermission.Read), update.permissionsOn(other))
    }

    @Test
    fun aDeclaredDriveTheCircleLacksIsAdded() {
        val update = assertNotNull(circle(other to "read").widenedTo(declared))
        assertEquals(listOf(DrivePermission.Read, DrivePermission.React, DrivePermission.Comment), update.permissionsOn(drive))
    }

    @Test
    fun onePermissionIsGivenAndTakenLeavingTheRest() {
        val target = TargetDrive(Uuid.parse(drive), Uuid.parse(type))
        val given = assertNotNull(circle(drive to "read,react,comment", other to "read").withDrivePermission(target, DrivePermission.Write, granted = true))
        assertEquals(readWrite, given.permissionsOn(drive))
        assertEquals(listOf(DrivePermission.Read), given.permissionsOn(other))

        val taken = assertNotNull(circle(drive to "read,write,react,comment", other to "read").withDrivePermission(target, DrivePermission.Write, granted = false))
        assertEquals(listOf(DrivePermission.Read, DrivePermission.React, DrivePermission.Comment), taken.permissionsOn(drive))
        assertEquals(listOf(DrivePermission.Read), taken.permissionsOn(other))

        assertNull(circle(drive to "read,write").withDrivePermission(target, DrivePermission.Write, granted = true), "already so")
        assertNull(circle(drive to "read").withDrivePermission(target, DrivePermission.Write, granted = false), "already so")
        assertNull(circle(drive to "read", other to "read,someFutureFlag").withDrivePermission(target, DrivePermission.Write, granted = true), "unreadable")
    }

    @Test
    fun aDriveIsSetToExactlyTheGrantAskedLeavingTheRest() {
        val target = TargetDrive(Uuid.parse(drive), Uuid.parse(type))
        val timeBoxed = listOf(DrivePermission.ConditionalTemporalRead)
        val update = assertNotNull(circle(drive to "read", other to "read").withDriveGrant(target, timeBoxed))
        assertEquals(timeBoxed, update.permissionsOn(drive))
        assertEquals(listOf(DrivePermission.Read), update.permissionsOn(other))

        assertNull(circle(drive to "conditionalTemporalRead").withDriveGrant(target, timeBoxed), "already so")
        assertNull(circle(drive to "read", other to "read,someFutureFlag").withDriveGrant(target, timeBoxed), "unreadable")
    }

    // The update rewrites every grant, so one it can't read in full would be dropped or cut.
    @Test
    fun aGrantItCantReadLeavesTheCircleAlone() {
        assertNull(circle(drive to "read", other to "read,someFutureFlag").widenedTo(declared))
        assertNull(circle(drive to "read", "not-a-uuid" to "read").widenedTo(declared))
    }

    @Test
    fun anEmptyGrantIsReadNotRefused() {
        val update = assertNotNull(circle(drive to "read", other to "none").widenedTo(declared))
        assertEquals(listOf(drive), update.driveGrants.map { it.permissionedDrive.drive.alias.toHexString() })
    }

    @Test
    fun twoGrantsOnOneDriveAreMergedNotDropped() {
        val update = assertNotNull(circle(drive to "read,write", drive to "read").widenedTo(declared))
        assertEquals(readWrite, update.permissionsOn(drive))
    }

    // The server sends no permission set for a circle without one: that's no keys, not an unreadable circle.
    @Test
    fun aCircleWithoutPermissionsIsWidenedWithNone() {
        val update = assertNotNull(circle(drive to "read").copy(permissions = null).widenedTo(declared))
        assertEquals(emptyList(), update.permissions.keys)
    }

    private val readWrite = listOf(DrivePermission.Read, DrivePermission.Write, DrivePermission.React, DrivePermission.Comment)
}
