package id.homebase.photobase.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import id.homebase.core.permissions.PermissionStatus
import id.homebase.core.permissions.PermissionType
import id.homebase.core.permissions.createPermissionsManager

internal enum class LibraryAccessTap { Ask, OpenSettings }

/** Once the system won't ask again, only its settings widen access; an automatic request never opens them. */
internal fun libraryAccessTap(canAsk: Boolean, deniedForGood: Boolean, tapped: Boolean): LibraryAccessTap? = when {
    canAsk && !deniedForGood -> LibraryAccessTap.Ask
    tapped -> LibraryAccessTap.OpenSettings
    else -> null
}

/** Asks for the photo library, then for the original-location grant; a tap after the system stops asking opens its settings. */
@Composable
fun rememberBackupLibraryAccess(canAsk: Boolean, onChanged: () -> Unit): (tapped: Boolean) -> Unit {
    var denied by rememberSaveable { mutableStateOf(false) }
    var manager by remember { mutableStateOf<id.homebase.core.permissions.PermissionsManager?>(null) }
    val permissions = createPermissionsManager { type, status, permanentlyDenied ->
        if (type == PermissionType.GALLERY) {
            denied = permanentlyDenied && status != PermissionStatus.GRANTED
            if (status == PermissionStatus.GRANTED) manager?.askPermission(PermissionType.MEDIA_LOCATION)
        }
        onChanged()
    }
    manager = permissions
    return { tapped ->
        when (libraryAccessTap(canAsk, denied, tapped)) {
            LibraryAccessTap.Ask -> permissions.askPermission(PermissionType.GALLERY)
            LibraryAccessTap.OpenSettings -> permissions.launchSettings()
            null -> {}
        }
    }
}

/** Asks for Android's original-location grant; after a permanent "no", a tap opens system settings. */
@Composable
fun rememberPhotoLocationAccess(onAnswered: (Boolean) -> Unit): (tapped: Boolean) -> Unit {
    var denied by rememberSaveable { mutableStateOf(false) }
    val permissions = createPermissionsManager { type, status, permanentlyDenied ->
        if (type == PermissionType.MEDIA_LOCATION) denied = permanentlyDenied && status != PermissionStatus.GRANTED
        onAnswered(status == PermissionStatus.GRANTED)
    }
    return { tapped ->
        if (denied && tapped) permissions.launchSettings() else permissions.askPermission(PermissionType.MEDIA_LOCATION)
    }
}
