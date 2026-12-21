package id.homebase.core.ui.screens.card

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.core.share.ShareDestination
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class CardShareSheetTest {
    private val picked = mutableListOf<ShareDestination>()
    private var otherApps = 0

    private fun ComposeUiTest.sheet(circleLabel: String? = null, inApp: List<ShareDestination> = listOf(ShareDestination.Moments, ShareDestination.Feed), saveInsteadOfShare: Boolean = false) {
        setContent {
            HomebaseTheme {
                CardShareSheet(
                    link = "https://frodo.dotyou.cloud/card",
                    circleLabel = circleLabel,
                    canExport = true,
                    inAppDestinations = inApp,
                    saveInsteadOfShare = saveInsteadOfShare,
                    onShareInApp = { picked += it },
                    onCopyLink = {},
                    onShowQr = {},
                    onOtherApps = { otherApps++ },
                    onDismiss = {},
                )
            }
        }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Copy link").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun thePublicCardOffersAMomentAPostTheLinkAndOtherApps() = runDesktopComposeUiTest(width = 411, height = 900) {
        sheet()
        listOf("New Moment", "New post", "Copy link", "Show QR code", "Other apps…").forEach { onAllNodesWithText(it).assertCountEquals(1) }
        onAllNodesWithText("Save picture").assertCountEquals(0)
    }

    @Test
    fun onlyTheAppsTurnedOnAreOffered() = runDesktopComposeUiTest(width = 411, height = 900) {
        sheet(inApp = listOf(ShareDestination.Feed))
        onAllNodesWithText("New Moment").assertCountEquals(0)
        onAllNodesWithText("New post").assertCountEquals(1)
    }

    @Test
    fun aCircleCardOffersNoMomentOrPostAndSaysWhoSeesWhat() = runDesktopComposeUiTest(width = 411, height = 900) {
        sheet(circleLabel = "Friends")
        onAllNodesWithText("New Moment").assertCountEquals(0)
        onAllNodesWithText("New post").assertCountEquals(0)
        onAllNodesWithText("Copy link").assertCountEquals(1)
        onAllNodesWithText("Only people in Friends see this card.", substring = true).assertCountEquals(1)
    }

    @Test
    fun withoutAShareSheetThePictureIsSavedInstead() = runDesktopComposeUiTest(width = 411, height = 900) {
        sheet(saveInsteadOfShare = true)
        onAllNodesWithText("Save picture").assertCountEquals(1)
        onAllNodesWithText("Other apps…").assertCountEquals(0)
    }

    @Test
    fun aMomentRowHandsTheCardToMoments() = runDesktopComposeUiTest(width = 411, height = 900) {
        sheet()
        onNodeWithText("New Moment").performClick()
        waitUntil(timeoutMillis = 10_000) { picked.isNotEmpty() }
        assertEquals(listOf(ShareDestination.Moments), picked)
        assertEquals(0, otherApps)
    }
}
