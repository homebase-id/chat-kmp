package id.homebase.api.client.connections

import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.youauth.AppCircleDeclaration
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.DrivePermissionSet
import kotlin.uuid.Uuid

/**
 * This circle widened to what [declared] grants on each of its drives, or null when it already grants that. It never
 * narrows: a grant the circle has beyond the declaration, and any other drive, stay as they are.
 */
fun RedactedCircleDefinition.widenedTo(declared: AppCircleDeclaration): CircleDefinitionUpdate? {
    val current = driveGrants.orEmpty().mapNotNull { it.permissionedDrive }.mapNotNull { granted ->
        val drive = granted.drive ?: return@mapNotNull null
        val alias = drive.alias ?: return@mapNotNull null
        val type = drive.type ?: return@mapNotNull null
        TargetDrive(Uuid.parse(alias), Uuid.parse(type)) to DrivePermission.fromNames(granted.permission.orEmpty())
    }.toMap()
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
        driveGrants = widened.map { (drive, permissions) ->
            DriveGrantRequest(PermissionedDrive(drive, DrivePermissionSet(permissions.sortedBy { it.ordinal })))
        },
        permissions = PermissionSet(permissions?.keys.orEmpty()),
    )
}
