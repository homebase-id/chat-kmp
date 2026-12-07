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
    fun includeLocationsOpensSettingsOnTheFirstTapAfterRecreation() =
        firstTapAfterRecreationOpensSettings(Manifest.permission.ACCESS_MEDIA_LOCATION) { rememberPhotoLocationAccess {} }

    @Test
    fun libraryAccessOpensSettingsOnTheFirstTapAfterRecreation() =
        firstTapAfterRecreationOpensSettings(Manifest.permission.READ_MEDIA_IMAGES) { rememberBackupLibraryAccess {} }

    @Test
    fun aFreshRequestStillAsks() {
        rule.setContent { Requester { rememberPhotoLocationAccess {} } }
        rule.onNodeWithText("tap").performClick()
        rule.waitForIdle()
        assertNotNull(activity.lastRequestedPermission)
        assertFalse(SETTINGS in startedActions())
    }

    private fun firstTapAfterRecreationOpensSettings(denied: String, requester: @Composable () -> () -> Unit) {
        var generation by mutableIntStateOf(0)
        rule.setContent { key(generation) { Requester(requester) } }
        rule.onNodeWithText("tap").performClick()
        rule.waitForIdle()
        val request = assertNotNull(activity.lastRequestedPermission)
        // No rationale after a denial: Android won't prompt again.
        rule.activity.onRequestPermissionsResult(
            request.requestCode,
            request.requestedPermissions,
            IntArray(request.requestedPermissions.size) { PackageManager.PERMISSION_DENIED },
        )
        rule.waitForIdle()
        assertTrue(denied in request.requestedPermissions)
        assertFalse(SETTINGS in startedActions())

        generation++
        rule.waitForIdle()
        rule.onNodeWithText("tap").performClick()
        rule.waitForIdle()

        assertEquals(listOf(SETTINGS), startedActions())
    }

    private fun startedActions(): List<String?> =
        generateSequence { activity.nextStartedActivity }.map { it.action }.toList()

    @Composable
    private fun Requester(requester: @Composable () -> () -> Unit) {
        val onTap = requester()
        BasicText("tap", Modifier.clickable { onTap() })
    }
}
