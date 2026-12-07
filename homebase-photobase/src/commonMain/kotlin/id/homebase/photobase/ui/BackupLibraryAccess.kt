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
    return rememberAskOrOpenSettings(permissions, PermissionType.GALLERY)
}

/** Asks for Android's original-location grant; a permanent "no" opens system settings. */
@Composable
fun rememberPhotoLocationAccess(onAnswered: (Boolean) -> Unit): () -> Unit {
    val permissions = createPermissionsManager { _, status, _ -> onAnswered(status == PermissionStatus.GRANTED) }
    return rememberAskOrOpenSettings(permissions, PermissionType.MEDIA_LOCATION)
}

@Composable
private fun rememberAskOrOpenSettings(permissions: PermissionsManager, type: PermissionType): () -> Unit {
    val scope = rememberCoroutineScope()
    return {
        scope.launch {
            if (permissions.isPermanentlyDenied(type)) permissions.launchSettings() else permissions.askPermission(type)
        }
    }
}
