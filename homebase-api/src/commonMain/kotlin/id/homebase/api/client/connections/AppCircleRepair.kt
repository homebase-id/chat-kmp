package id.homebase.api.client.connections

import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.util.compareStringUuId
import id.homebase.api.youauth.AppCircleDeclaration
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.DrivePermissionSet
import kotlin.uuid.Uuid

/**
 * [circle] widened to what [declared] grants on each of its drives, or null when it already grants that. It never
 * narrows: a grant the circle has beyond the declaration, and any other drive, stay as they are.
 */
fun RedactedCircleDefinition.widenedTo(declared: AppCircleDeclaration): CircleDefinitionUpdate? {
    val current = driveGrants.orEmpty().mapNotNull { grant ->
        val drive = grant.permissionedDrive ?: return@mapNotNull null
        val alias = drive.drive?.alias ?: return@mapNotNull null
        val type = drive.drive.type ?: return@mapNotNull null
        Triple(alias, type, DrivePermission.fromNames(drive.permission.orEmpty()))
    }
    var widened = false
    val grants = current.map { (alias, type, permissions) ->
        val wanted = declared.drives.firstOrNull { compareStringUuId(it.alias, alias) && compareStringUuId(it.type, type) }?.permissions.orEmpty()
        if (!permissions.containsAll(wanted)) widened = true
        Triple(alias, type, (permissions + wanted).distinct())
    } + declared.drives
        .filter { d -> current.none { compareStringUuId(it.first, d.alias) && compareStringUuId(it.second, d.type) } }
        .also { if (it.isNotEmpty()) widened = true }
        .map { Triple(it.alias, it.type, it.permissions) }
    if (!widened) return null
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
        driveGrants = grants.map { (alias, type, permissions) ->
            DriveGrantRequest(PermissionedDrive(TargetDrive(Uuid.parse(alias), Uuid.parse(type)), DrivePermissionSet(permissions.sortedBy { it.ordinal })))
        },
        permissions = PermissionSet(permissions?.keys.orEmpty()),
    )
}
