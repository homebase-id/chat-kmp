package id.homebase.core.ui.screens.nudge

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.core.security.SecurityHint
import id.homebase.core.security.SecurityHintLevel
import id.homebase.core.test.saveCardShot
import id.homebase.core.test.setTestLocale
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class SecurityCardTest {

    @Test
    fun theCardOffersReviewAndLaterAndGoesWithItsProblem() = runDesktopComposeUiTest(width = 412, height = 800) {
        setTestLocale("en-US")
        var hint by mutableStateOf<SecurityHint?>(SecurityHint.FriendWaiting)
        val reviewed = mutableListOf<SecurityHint>()
        var later = 0
        setContent { HomebaseTheme(updatesSystemChrome = false) { SecurityCard(hint, { reviewed += it }, { later++ }) } }
        onNodeWithText("Someone needs your help to recover their account").assertExists()
        onNodeWithText("Review").performClick()
        onNodeWithText("Later").performClick()
        assertEquals(listOf(SecurityHint.FriendWaiting), reviewed)
        assertEquals(1, later)
        hint = null
        waitForIdle()
        onNodeWithTag("securityCard").assertDoesNotExist()
    }

    @Test
    fun aVeryShortWindowKeepsItsRoom() = runDesktopComposeUiTest(width = 800, height = 300) {
        setContent { HomebaseTheme(updatesSystemChrome = false) { SecurityCard(SecurityHint.FriendWaiting, {}, {}) } }
        waitForIdle()
        onNodeWithTag("securityCard").assertDoesNotExist()
    }

    @Test
    fun everyCardShot() = runDesktopComposeUiTest(width = 412, height = 1200) {
        setTestLocale("en-US")
        val cards = SecurityHint.entries.filter { it.level == SecurityHintLevel.Card }
        setContent { HomebaseTheme(updatesSystemChrome = false) { Column { cards.forEach { SecurityCard(it, {}, {}) } } } }
        waitForIdle()
        saveCardShot("security-cards")
        assertEquals(6, cards.size)
    }
}
