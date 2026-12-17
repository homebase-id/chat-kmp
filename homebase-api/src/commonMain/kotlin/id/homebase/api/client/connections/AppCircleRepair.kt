package id.homebase.api.client.connections

import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.youauth.AppCircleDeclaration
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.DrivePermissionSet
import kotlin.uuid.Uuid

/**
 * This circle widened to what [declared] grants on each of its drives, or null when it already grants that. It never
 * narrows: a grant the circle has beyond the declaration, and any other drive, stay as they are; a grant it can't read
 * in full leaves the circle alone, since the update rewrites every grant.
 */
fun RedactedCircleDefinition.widenedTo(declared: AppCircleDeclaration): CircleDefinitionUpdate? {
    val current = readGrants() ?: return null
    val widened = current.toMutableMap()
    declared.drives.forEach { d ->
        val drive = TargetDrive(Uuid.parse(d.alias), Uuid.parse(d.type))
        widened[drive] = (widened[drive].orEmpty() + d.permissions).distinct()
    }
    return if (widened == current) null else granting(widened)
}

/**
 * This circle with [permission] on [drive] given or taken away, its other grants as they are; null when it is so
 * already, or when a grant can't be read in full.
 */
fun RedactedCircleDefinition.withDrivePermission(drive: TargetDrive, permission: DrivePermission, granted: Boolean): CircleDefinitionUpdate? {
    val current = readGrants() ?: return null
    val held = current[drive].orEmpty()
    if ((permission in held) == granted) return null
    return granting(current + (drive to if (granted) held + permission else held - permission))
}

/** This circle granting exactly [permissions] on [drive], its other grants as they are; null when it does so already, or when a grant can't be read in full. */
fun RedactedCircleDefinition.withDriveGrant(drive: TargetDrive, permissions: List<DrivePermission>): CircleDefinitionUpdate? {
    val current = readGrants() ?: return null
    if (current[drive].orEmpty().toSet() == permissions.toSet()) return null
    return granting(current + (drive to permissions))
}

/** False when a grant can't be read in full: [widenedTo] and [withDrivePermission] then change nothing. */
val RedactedCircleDefinition.grantsReadable: Boolean get() = readGrants() != null

private fun RedactedCircleDefinition.readGrants(): Map<TargetDrive, List<DrivePermission>>? {
    val current = mutableMapOf<TargetDrive, List<DrivePermission>>()
    for (grant in driveGrants.orEmpty()) {
        val drive = grant.permissionedDrive?.drive ?: return null
        val alias = drive.alias?.let(Uuid::parseOrNull) ?: return null
        val type = drive.type?.let(Uuid::parseOrNull) ?: return null
        val names = grant.permissionedDrive.permission.orEmpty()
        if (names.split(",").map { it.trim() }.filter { it.isNotEmpty() && !it.equals("none", ignoreCase = true) }.any { DrivePermission.fromNames(it).isEmpty() }) return null
        val key = TargetDrive(alias, type)
        current[key] = (current[key].orEmpty() + DrivePermission.fromNames(names)).distinct()
    }
    return current
}

private fun RedactedCircleDefinition.granting(grants: Map<TargetDrive, List<DrivePermission>>) = CircleDefinitionUpdate(
    id = id,
    name = name,
    description = description,
    disabled = disabled,
    appId = appId,
    slug = slug,
    grantOn = grantOn,
    designation = designation,
    emoji = emoji,
    // A grant of nothing would go out as "", which the server can't parse; leaving it out grants the same.
    driveGrants = grants.filterValues { it.isNotEmpty() }.map { (drive, permissions) ->
        DriveGrantRequest(PermissionedDrive(drive, DrivePermissionSet(permissions.sortedBy { it.ordinal })))
    },
    permissions = PermissionSet(permissions?.keys.orEmpty()),
)
