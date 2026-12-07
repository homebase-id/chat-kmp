package id.homebase.photobase.ui

import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val SETTINGS = Settings.ACTION_APPLICATION_DETAILS_SETTINGS

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupLibraryAccessAndroidTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val activity get() = shadowOf(rule.activity)

    @Test
    fun includeLocationsOpensSettingsOnTheFirstTapAfterRotation() {
        denyForGoodThenRotate(Manifest.permission.ACCESS_MEDIA_LOCATION) { rememberPhotoLocationAccess {} }
        tap()
        assertEquals(listOf(SETTINGS), startedActions())
    }

    @Test
    fun libraryAccessOpensSettingsOnTheFirstTapAfterRotation() {
        denyForGoodThenRotate(Manifest.permission.READ_MEDIA_IMAGES) { rememberBackupLibraryAccess {} }
        tap()
        assertEquals(listOf(SETTINGS), startedActions())
    }

    @Test
    fun aFreshRequestStillAsks() {
        rule.setContent { Requester { rememberPhotoLocationAccess {} } }
        tap()
        assertNotNull(activity.lastRequestedPermission)
        assertFalse(SETTINGS in startedActions())
    }

    private fun denyForGoodThenRotate(denied: String, requester: @Composable () -> () -> Unit) {
        val restoration = StateRestorationTester(rule)
        restoration.setContent { Requester(requester) }
        tap()
        val request = assertNotNull(activity.lastRequestedPermission)
        assertTrue(denied in request.requestedPermissions)
        val packageManager = shadowOf(rule.activity.packageManager)
        request.requestedPermissions.forEach { packageManager.setShouldShowRequestPermissionRationale(it, false) }
        rule.activity.onRequestPermissionsResult(
            request.requestCode,
            request.requestedPermissions,
            IntArray(request.requestedPermissions.size) { PackageManager.PERMISSION_DENIED },
        )
        rule.waitForIdle()
        assertFalse(SETTINGS in startedActions())
        restoration.emulateSavedInstanceStateRestore()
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
