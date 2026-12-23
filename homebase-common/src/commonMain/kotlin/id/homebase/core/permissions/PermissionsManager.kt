package id.homebase.core.permissions

import androidx.compose.runtime.Composable

@Composable
expect fun createPermissionsManager(
    onPermissionResult: (PermissionType, PermissionStatus, Boolean) -> Unit
): PermissionsManager

/**
 * The system permissions the app asks for, through the same calls on every platform.
 *
 * - [askPermission] shows the platform's own prompt without blocking the calling thread, and reports later through the
 *   `onPermissionResult` given to [createPermissionsManager]: the permission, its status, and whether it is denied for
 *   good (the system won't prompt again, so only its settings can change it). Android and iOS ask for every [PermissionType]. Desktop (macOS) and web ask
 *   only for [PermissionType.NOTIFICATION] and ignore the rest; on web it must run from a user gesture.
 * - It reports under the permission asked for. Asked for [PermissionType.GALLERY] with only some photos allowed, it reports
 *   [PermissionType.GALLERY] as denied and [PermissionType.GALLERY_LIMITED] as granted. On iOS, where the system never
 *   asks again once answered, that denial and a plain "no" are denied for good.
 * - [isPermissionGranted] answers without prompting. On desktop a permission other than notifications counts as granted; on
 *   web too, except recording audio, which has no browser recorder in this build.
 * - [launchSettings] opens where the user can change it: the app's settings page on Android and iOS, notification settings
 *   on desktop. Web does nothing: only the browser's own site settings undo a denial.
 * - [askPermissions] asks several at once and reports each as [askPermission] does. Android shows them as one prompt;
 *   elsewhere they are asked one after another without waiting for an answer, so ask them in order instead where the
 *   order matters.
 */
interface PermissionsManager {
    fun askPermission(permission: PermissionType)
    fun askPermissions(permissions: List<PermissionType>) = permissions.forEach(::askPermission)
    suspend fun isPermissionGranted(permission: PermissionType): Boolean
    fun launchSettings()
}
