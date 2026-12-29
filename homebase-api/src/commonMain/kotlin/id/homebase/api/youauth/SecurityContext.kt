package id.homebase.api.youauth

import id.homebase.api.util.compareStringUuId
import kotlinx.serialization.Serializable

/**
 * Security context returned by the API, containing permission information for the current session.
 */
@Serializable
data class SecurityContext(val caller: CallerContext, val permissionContext: PermissionContext)

/** Information about the caller of the API. */
@Serializable
data class CallerContext(
    val odinId: String? = null,
    val securityLevel: String,
)

/** Container for permission groups granted to the caller. */
@Serializable
data class PermissionContext(val permissionGroups: List<PermissionGroup>)

/** A permission group containing drive grants and permission sets. */
@Serializable
data class PermissionGroup(
    val driveGrants: List<DriveGrant>? = null,
    val permissionSet: PermissionSet? = null
)

/** A grant for a specific drive with permissions. */
@Serializable
data class DriveGrant(
    val permissionedDrive: PermissionedDrive,
    val hasStorageKey: Boolean = false,
    /** On a zero-knowledge drive only: its key, `zkLock`ed with the app's zero-knowledge key. */
    val zkAppKeyEncryptedStorageKey: String? = null,
    /** With [zkAppKeyEncryptedStorageKey]: the drive's write-only private key (PKCS8), `zkLock`ed with the drive key; opens sealed key headers. */
    val zkStorageKeyEncryptedWriteOnlyPrivateKey: String? = null,
    /** Set on a zero-knowledge drive even before the app has a copy of its key. */
    val isZeroKnowledge: Boolean = false,
)

private fun DriveGrant.isFor(alias: String, type: String): Boolean =
    compareStringUuId(permissionedDrive.drive.alias, alias) && compareStringUuId(permissionedDrive.drive.type, type)

internal val SecurityContext.driveGrants: List<DriveGrant>
    get() = permissionContext.driveGrants

internal val PermissionContext.driveGrants: List<DriveGrant>
    get() = permissionGroups.flatMap { it.driveGrants.orEmpty() }

/**
 * The server grants Read on every anonymous drive without its storage key, so only a keyed Read decrypts. On a
 * zero-knowledge drive the app's key is its locked copy, which this device opens if it signed in for it.
 */
fun SecurityContext.canDecrypt(alias: String, type: String): Boolean =
    driveGrants.any {
        it.isFor(alias, type) && (it.hasStorageKey || it.zkAppKeyEncryptedStorageKey != null) &&
            DrivePermission.Read in it.permissionedDrive.permission
    }

fun SecurityContext.drivePermissions(alias: String, type: String): List<DrivePermission> =
    driveGrants.filter { it.isFor(alias, type) }.flatMap { it.permissionedDrive.permission }.distinct()

/**
 * A drive reference with permissions. The permission field may be a string or list from the API.
 */
@Serializable
data class PermissionedDrive(
    val drive: DriveReference,
    /**
     * Permissions for this drive. After parsing, this contains the permission types. The raw
     * API may return a string like "ReadWrite" which needs conversion.
     */
    val permission: List<DrivePermission>
)

/** A reference to a drive by alias and type. */
@Serializable
data class DriveReference(val alias: String, val type: String)

/** A set of permission keys granted. */
@Serializable
data class PermissionSet(val keys: List<Int> = emptyList())
