package id.homebase.core.permissions

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
actual fun createPermissionsManager(
    onPermissionResult: (PermissionType, PermissionStatus, Boolean) -> Unit
): PermissionsManager {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val denials = remember(context) { PermanentDenials(context) }
    val genericPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        permissions.forEach { (key, value) ->
            var isPermanentlyDenied = false
            if (!value && activity != null) {
                isPermanentlyDenied =
                    !ActivityCompat.shouldShowRequestPermissionRationale(activity, key)
            }

            println(
                "Permission: $key status: $value (isPermanentlyDenied: $isPermanentlyDenied)"
            )
            denials.record(activity, key, value)

            key.toPermissionType()?.let {
                onPermissionResult(
                    it,
                    if (value) PermissionStatus.GRANTED else PermissionStatus.DENIED,
                    isPermanentlyDenied
                )
            }
        }
    }

    return AndroidPermissionsManager(context, activity, denials, genericPermissionLauncher)
}

// "Never asked", a dismissed dialog and "denied for good" all show no rationale; only a denial that ends one marks the last.
internal class PermanentDenials(context: Context) {
    private val prefs = context.getSharedPreferences("permanent_permission_denials", Context.MODE_PRIVATE)

    fun beforeRequest(activity: Activity?, permissions: Array<String>) {
        if (activity == null) return
        prefs.edit {
            permissions.forEach { putBoolean(RATIONALE + it, ActivityCompat.shouldShowRequestPermissionRationale(activity, it)) }
        }
    }

    fun record(activity: Activity?, permission: String, granted: Boolean) {
        val rationaleAfter = activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        val rationaleBefore = prefs.getBoolean(RATIONALE + permission, false)
        prefs.edit {
            if (granted || rationaleAfter) remove(permission) else if (rationaleBefore) putBoolean(permission, true)
            remove(RATIONALE + permission)
        }
    }

    fun recorded(permission: String): Boolean = prefs.getBoolean(permission, false)

    fun forget(permission: String) = prefs.edit { remove(permission) }

    private companion object {
        const val RATIONALE = "rationale_before:"
    }
}

private fun PermissionType.deniableManifestPermission(): String? = when (this) {
    PermissionType.CAMERA -> Manifest.permission.CAMERA
    PermissionType.RECORD_AUDIO -> Manifest.permission.RECORD_AUDIO
    PermissionType.MEDIA_LOCATION -> Manifest.permission.ACCESS_MEDIA_LOCATION.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q }
    PermissionType.GALLERY ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.READ_MEDIA_IMAGES
        else Manifest.permission.READ_EXTERNAL_STORAGE
    PermissionType.GALLERY_LIMITED ->
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE }
    PermissionType.NOTIFICATION ->
        Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU }
    PermissionType.LOCATION -> Manifest.permission.ACCESS_FINE_LOCATION
    PermissionType.LOCATION_ALWAYS ->
        Manifest.permission.ACCESS_BACKGROUND_LOCATION.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q }
    PermissionType.ACTIVITY ->
        Manifest.permission.ACTIVITY_RECOGNITION.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q }
}

private fun String.toPermissionType(): PermissionType? {
    if (this == Manifest.permission.CAMERA) return PermissionType.CAMERA
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && this == Manifest.permission.ACCESS_MEDIA_LOCATION) return PermissionType.MEDIA_LOCATION

    if (this == Manifest.permission.RECORD_AUDIO) return PermissionType.RECORD_AUDIO

    if (this == Manifest.permission.READ_MEDIA_IMAGES || this == Manifest.permission.READ_EXTERNAL_STORAGE) return PermissionType.GALLERY

    if (this == Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) return PermissionType.GALLERY_LIMITED

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && this == Manifest.permission.POST_NOTIFICATIONS) return PermissionType.NOTIFICATION

    if (this == Manifest.permission.ACCESS_FINE_LOCATION || this == Manifest.permission.ACCESS_COARSE_LOCATION) return PermissionType.LOCATION

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && this == Manifest.permission.ACCESS_BACKGROUND_LOCATION) return PermissionType.LOCATION_ALWAYS

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && this == Manifest.permission.ACTIVITY_RECOGNITION) return PermissionType.ACTIVITY

    return null
}

class AndroidPermissionsManager internal constructor(
    val context: Context,
    private val activity: Activity?,
    private val denials: PermanentDenials,
    val genericPermissionLauncher: ActivityResultLauncher<Array<String>>,
) : PermissionsManager {
    private fun request(permissions: Array<String>) {
        denials.beforeRequest(activity, permissions)
        genericPermissionLauncher.launch(permissions)
    }

    override fun askPermission(permission: PermissionType) {
        when (permission) {
            PermissionType.CAMERA -> {
                request(arrayOf(Manifest.permission.CAMERA))
            }

            PermissionType.RECORD_AUDIO -> {
                request(arrayOf(Manifest.permission.RECORD_AUDIO))
            }

            PermissionType.MEDIA_LOCATION -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    request(arrayOf(Manifest.permission.ACCESS_MEDIA_LOCATION))
                }
            }

            PermissionType.GALLERY -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    request(
                        arrayOf(
                            Manifest.permission.READ_MEDIA_IMAGES,
                            Manifest.permission.READ_MEDIA_VIDEO,
                            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
                        )
                    )
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    request(
                        arrayOf(
                            Manifest.permission.READ_MEDIA_IMAGES,
                            Manifest.permission.READ_MEDIA_VIDEO,
                        )
                    )
                } else {
                    request(
                        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                    )
                }
            }

            PermissionType.GALLERY_LIMITED -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    request(
                        arrayOf(
                            Manifest.permission.READ_MEDIA_IMAGES,
                            Manifest.permission.READ_MEDIA_VIDEO,
                            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
                        )
                    )
                }
            }

            PermissionType.NOTIFICATION -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    request(
                        arrayOf(Manifest.permission.POST_NOTIFICATIONS)
                    )
                }
            }

            PermissionType.LOCATION -> {
                request(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    )
                )
            }

            PermissionType.LOCATION_ALWAYS -> {
                // Background location is a separate runtime permission from API 29 and
                // may only be requested once foreground location is already granted —
                // callers gate the request on isPermissionGranted(LOCATION).
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    request(
                        arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    )
                }
            }

            PermissionType.ACTIVITY -> {
                // Runtime permission from API 29; below that the step sensor
                // needs no grant.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    request(
                        arrayOf(Manifest.permission.ACTIVITY_RECOGNITION)
                    )
                }
            }
        }
    }

    override suspend fun isPermissionGranted(permission: PermissionType): Boolean {
        return when (permission) {
            PermissionType.MEDIA_LOCATION -> {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_MEDIA_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
            }

            PermissionType.CAMERA -> {
                ContextCompat.checkSelfPermission(
                    context, Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
            }

            PermissionType.RECORD_AUDIO -> {
                ContextCompat.checkSelfPermission(
                    context, Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
            }

            PermissionType.GALLERY -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val hasImagePermission = ContextCompat.checkSelfPermission(
                        context, Manifest.permission.READ_MEDIA_IMAGES
                    ) == PackageManager.PERMISSION_GRANTED

                    val hasVideoPermission = ContextCompat.checkSelfPermission(
                        context, Manifest.permission.READ_MEDIA_VIDEO
                    ) == PackageManager.PERMISSION_GRANTED

                    hasImagePermission && hasVideoPermission  // ← Check both
                } else {
                    ContextCompat.checkSelfPermission(
                        context, Manifest.permission.READ_EXTERNAL_STORAGE
                    ) == PackageManager.PERMISSION_GRANTED
                }
            }

            PermissionType.GALLERY_LIMITED -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ContextCompat.checkSelfPermission(
                        context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
                    ) == PackageManager.PERMISSION_GRANTED
                } else {
                    false
                }
            }

            PermissionType.NOTIFICATION -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ContextCompat.checkSelfPermission(
                        context, Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                } else {
                    true
                }
            }

            PermissionType.LOCATION -> {
                // Coarse-only ("approximate") still counts as while-in-use access.
                ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(
                        context, Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
            }

            PermissionType.LOCATION_ALWAYS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContextCompat.checkSelfPermission(
                        context, Manifest.permission.ACCESS_BACKGROUND_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
                } else {
                    isPermissionGranted(PermissionType.LOCATION)
                }
            }

            PermissionType.ACTIVITY -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContextCompat.checkSelfPermission(
                        context, Manifest.permission.ACTIVITY_RECOGNITION
                    ) == PackageManager.PERMISSION_GRANTED
                } else {
                    true
                }
            }
        }
    }

    override suspend fun isPermanentlyDenied(permission: PermissionType): Boolean {
        val key = permission.deniableManifestPermission() ?: return false
        if (isPermissionGranted(permission)) {
            withContext(Dispatchers.IO) { denials.forget(key) }
            return false
        }
        // Android 14 shows its photo picker again to a partial grant.
        if (permission == PermissionType.GALLERY && isPermissionGranted(PermissionType.GALLERY_LIMITED)) return false
        return withContext(Dispatchers.IO) { denials.recorded(key) } &&
            (activity == null || !ActivityCompat.shouldShowRequestPermissionRationale(activity, key))
    }

    override fun launchSettings() {
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).also { context.startActivity(it) }
    }
}
