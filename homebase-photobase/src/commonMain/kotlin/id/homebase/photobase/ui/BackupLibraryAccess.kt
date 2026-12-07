package id.homebase.photobase.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import id.homebase.core.permissions.PermissionStatus
import id.homebase.core.permissions.PermissionType
import id.homebase.core.permissions.PermissionsManager
import id.homebase.core.permissions.createPermissionsManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Asks for the photo library, then for the original-location grant; a permanent "no" opens system settings. */
@Composable
fun rememberBackupLibraryAccess(onChanged: () -> Unit): () -> Unit {
    var manager by remember { mutableStateOf<PermissionsManager?>(null) }
    val permissions = createPermissionsManager { type, status, _ ->
        if (type == PermissionType.GALLERY && status == PermissionStatus.GRANTED) {
            manager?.askPermission(PermissionType.MEDIA_LOCATION)
        }
        onChanged()
    }
    manager = permissions
    val ask = rememberAskOrOpenSettings(permissions, PermissionType.GALLERY)
    return { ask(true) }
}

/** Asks for Android's original-location grant; after a tap, a permanent "no" opens system settings. */
@Composable
fun rememberPhotoLocationAccess(onAnswered: (Boolean) -> Unit): (tapped: Boolean) -> Unit {
    val permissions = createPermissionsManager { _, status, _ -> onAnswered(status == PermissionStatus.GRANTED) }
    return rememberAskOrOpenSettings(permissions, PermissionType.MEDIA_LOCATION)
}

@Composable
private fun rememberAskOrOpenSettings(permissions: PermissionsManager, type: PermissionType): (tapped: Boolean) -> Unit {
    val scope = rememberCoroutineScope()
    val inFlight = remember { mutableStateOf<Job?>(null) }
    return { tapped ->
        if (inFlight.value?.isActive != true) {
            inFlight.value = scope.launch {
                if (tapped && permissions.isPermanentlyDenied(type)) permissions.launchSettings() else permissions.askPermission(type)
            }
        }
    }
}
