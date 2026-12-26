package id.homebase.chat.miniapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.client.FailureKind
import id.homebase.api.sync.FirstSync
import id.homebase.resources.MR
import id.homebase.resources.vault_label
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class AfterFirstSyncTest {
    @Test
    fun anAppWithNothingToShowLoadsFailsOrIsEmptyAsItsFirstSyncSays() = runComposeUiTest {
        var firstSync by mutableStateOf<FirstSync>(FirstSync.Running)
        var nothing by mutableStateOf(true)
        var retries = 0
        setContent { MaterialTheme { AfterFirstSync(firstSync, nothing, MR.string.vault_label, { retries++ }) { Text("content") } } }
        fun content(shown: Boolean) = onAllNodesWithText("content").assertCountEquals(if (shown) 1 else 0)
        content(shown = false)

        firstSync = FirstSync.Failed(FailureKind.Other)
        onNodeWithText("Couldn't load Vault.").assertExists()
        content(shown = false)
        onNodeWithText("Try again").performClick()
        runOnIdle { assertEquals(1, retries) }

        firstSync = FirstSync.Failed(FailureKind.Network)
        onNodeWithText("Couldn't reach your Homebase. Check your connection and try again.").assertExists()

        nothing = false
        content(shown = true)

        nothing = true
        for (sync in listOf(FirstSync.Ended, FirstSync.NotMounted)) {
            firstSync = sync
            content(shown = true)
        }
    }

    @Test
    fun aFailureOffersOnlyWhatCanHelpWhereItShows() = runComposeUiTest {
        var reason by mutableStateOf(FailureKind.Network)
        var asksForAccess by mutableStateOf(true)
        var retries = 0
        var signIns = 0
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalFirstSyncHelp provides FirstSyncHelp({ signIns++ }, asksForAccess)) {
                    FirstSyncScreen(FirstSync.Failed(reason), MR.string.vault_label) { retries++ }
                }
            }
        }
        for (inGateHost in listOf(true, false)) for (kind in FailureKind.entries) {
            reason = kind
            asksForAccess = inGateHost
            val offered = when (kind) {
                FailureKind.SessionExpired, FailureKind.NoDriveKey -> "Sign in again"
                FailureKind.StorageFull -> null
                FailureKind.PermissionDenied -> "Try again".takeIf { inGateHost }
                else -> "Try again"
            }
            for (label in listOf("Sign in again", "Try again")) onAllNodesWithText(label).assertCountEquals(if (label == offered) 1 else 0)
            offered?.let { onNodeWithText(it).performClick() }
        }
        runOnIdle { assertEquals(listOf(4, 9), listOf(signIns, retries)) }
    }
}
