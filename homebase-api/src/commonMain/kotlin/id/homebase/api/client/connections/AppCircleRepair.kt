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
    val widened = current.toMutableMap()
    declared.drives.forEach { d ->
        val drive = TargetDrive(Uuid.parse(d.alias), Uuid.parse(d.type))
        widened[drive] = (widened[drive].orEmpty() + d.permissions).distinct()
    }
    if (widened == current) return null
    return CircleDefinitionUpdate(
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
        driveGrants = widened.filterValues { it.isNotEmpty() }.map { (drive, permissions) ->
            DriveGrantRequest(PermissionedDrive(drive, DrivePermissionSet(permissions.sortedBy { it.ordinal })))
        },
        permissions = PermissionSet(permissions?.keys.orEmpty()),
    )
}
