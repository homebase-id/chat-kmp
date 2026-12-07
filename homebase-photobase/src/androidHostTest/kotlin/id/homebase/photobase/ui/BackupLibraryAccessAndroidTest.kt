package id.homebase.photobase.ui

import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import id.homebase.core.permissions.PermissionType
import id.homebase.core.permissions.PermissionsManager
import id.homebase.core.permissions.createPermissionsManager
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

private const val SETTINGS = Settings.ACTION_APPLICATION_DETAILS_SETTINGS

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupLibraryAccessAndroidTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val activity get() = shadowOf(rule.activity)

    private lateinit var manager: PermissionsManager

    @Test
    fun includeLocationsOpensSettingsOnTheFirstTapAfterRecreation() {
        val tap = denyForGood(Manifest.permission.ACCESS_MEDIA_LOCATION) { rememberPhotoLocationAccess {}.let { { it(true) } } }
        tap()
        assertEquals(listOf(SETTINGS), startedActions())
    }

    @Test
    fun libraryAccessOpensSettingsOnTheFirstTapAfterRecreation() {
        val tap = denyForGood(Manifest.permission.READ_MEDIA_IMAGES) { rememberBackupLibraryAccess {} }
        tap()
        assertEquals(listOf(SETTINGS), startedActions())
    }

    @Test
    fun aFreshRequestStillAsks() {
        rule.setContent { Requester { rememberPhotoLocationAccess {}.let { { it(true) } } } }
        tap()
        assertNotNull(activity.lastRequestedPermission)
        assertFalse(SETTINGS in startedActions())
    }

    @Test
    fun theAutomaticRequestNeverOpensSettings() {
        val tap = denyForGood(Manifest.permission.ACCESS_MEDIA_LOCATION) { rememberPhotoLocationAccess {}.let { { it(false) } } }
        val before = activity.lastRequestedPermission
        tap()
        assertNotSame(before, activity.lastRequestedPermission)
        assertFalse(SETTINGS in startedActions())
    }

    @Test
    fun dismissingTheFirstDialogStillAsksNextTime() {
        val tap = deny(Manifest.permission.ACCESS_MEDIA_LOCATION, rationaleBefore = false) {
            rememberPhotoLocationAccess {}.let { { it(true) } }
        }
        val before = activity.lastRequestedPermission
        tap()
        assertNotSame(before, activity.lastRequestedPermission)
        assertFalse(SETTINGS in startedActions())
    }

    @Test
    fun aGrantInSettingsClearsTheDenial() {
        val permission = Manifest.permission.ACCESS_MEDIA_LOCATION
        val tap = denyForGood(permission) { rememberPhotoLocationAccess {}.let { { it(true) } } }
        shadowOf(rule.activity.application).grantPermissions(permission)
        assertFalse(runBlocking { manager.isPermanentlyDenied(PermissionType.MEDIA_LOCATION) })
        shadowOf(rule.activity.application).denyPermissions(permission)
        val before = activity.lastRequestedPermission
        tap()
        assertNotSame(before, activity.lastRequestedPermission)
        assertFalse(SETTINGS in startedActions())
    }

    @Test
    fun aPartialPhotoGrantStillAsks() {
        val tap = denyForGood(Manifest.permission.READ_MEDIA_IMAGES) { rememberBackupLibraryAccess {} }
        shadowOf(rule.activity.application).grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        val before = activity.lastRequestedPermission
        tap()
        assertNotSame(before, activity.lastRequestedPermission)
        assertFalse(SETTINGS in startedActions())
    }

    private fun denyForGood(denied: String, requester: @Composable () -> () -> Unit) =
        deny(denied, rationaleBefore = true, requester)

    private fun deny(denied: String, rationaleBefore: Boolean, requester: @Composable () -> () -> Unit): () -> Unit {
        var generation by mutableIntStateOf(0)
        rule.setContent {
            manager = createPermissionsManager { _, _, _ -> }
            key(generation) { Requester(requester) }
        }
        val packageManager = shadowOf(rule.activity.packageManager)
        packageManager.setShouldShowRequestPermissionRationale(denied, rationaleBefore)
        tap()
        val request = assertNotNull(activity.lastRequestedPermission)
        assertTrue(denied in request.requestedPermissions)
        request.requestedPermissions.forEach { packageManager.setShouldShowRequestPermissionRationale(it, false) }
        rule.activity.onRequestPermissionsResult(
            request.requestCode,
            request.requestedPermissions,
            IntArray(request.requestedPermissions.size) { PackageManager.PERMISSION_DENIED },
        )
        rule.waitForIdle()
        assertFalse(SETTINGS in startedActions())

        generation++
        rule.waitForIdle()
        return ::tap
    }

    private fun tap() {
        val before = activity.lastRequestedPermission
        rule.onNodeWithText("tap").performClick()
        rule.waitUntil { activity.lastRequestedPermission !== before || activity.peekNextStartedActivity() != null }
    }

    private fun startedActions(): List<String?> =
        generateSequence { activity.nextStartedActivity }.map { it.action }.toList()

    @Composable
    private fun Requester(requester: @Composable () -> () -> Unit) {
        val onTap = requester()
        BasicText("tap", Modifier.clickable { onTap() })
    }
}
