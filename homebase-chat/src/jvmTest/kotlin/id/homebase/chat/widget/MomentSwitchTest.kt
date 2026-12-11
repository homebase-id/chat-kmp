package id.homebase.chat.widget

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mohamedrejeb.richeditor.model.rememberRichTextState
import id.homebase.api.image.SendQuality
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.core.settings.UserPreferences
import id.homebase.core.ui.theme.HomebaseTheme
import org.koin.compose.KoinIsolatedContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class MomentSwitchTest {

    private val koin = attachmentEditorKoin()

    private val photo = testPhoto()
    private val overlay = AttachmentPendingFile.FileImage(id = Uuid.random(), file = photo).let {
        FullScreenOverlay.AttachmentData(it.attachmentId, "Family", Uuid.random(), listOf(it))
    }

    private val sent = mutableListOf<String>()
    private var sharing by mutableStateOf(false)

    private fun ComposeUiTest.editor(offersMoments: Boolean = true, fontScale: Float = 1f) = setContent {
        CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) { KoinIsolatedContext(koin) {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false, updatesSystemChrome = false) {
                AttachmentEditorHost(
                    data = overlay,
                    sendQuality = SendQuality.Standard,
                    textFieldState = rememberRichTextState(),
                    revealed = true,
                    currentPage = 0,
                    onPageChanged = {},
                    onAddFile = {},
                    onAddImage = {},
                    onCameraClick = {},
                    onContentShown = {},
                    onUiAction = {},
                    onSend = { _, viewOnce -> sent += if (viewOnce) "view once" else "message" },
                    onShareMoment = if (offersMoments) { _, _ -> sent += "moment" } else null,
                    momentSharing = sharing,
                )
            }
        } }
    }

    @Test
    fun switchingOnSendsAMomentAndSaysSoOnTheScreen() = runDesktopComposeUiTest(width = 412, height = 900) {
        editor()
        onNodeWithTag(MOMENT_SWITCH_TAG).assertIsOff()
        onNodeWithText("Share as moment", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Family").assertIsDisplayed()
        onNodeWithText("Message", useUnmergedTree = true).assertIsDisplayed()

        onNodeWithTag(MOMENT_SWITCH_TAG).performClick()
        onNodeWithTag(MOMENT_SWITCH_TAG).assertIsOn()
        onNodeWithText("Share as moment", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Moment for Family").assertIsDisplayed()
        onNodeWithText("Describe this moment", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithContentDescription("Send message").performClick()
        assertEquals(listOf("moment"), sent)
    }

    @Test
    fun switchingBackOffSendsAMessage() = runDesktopComposeUiTest(width = 412, height = 900) {
        editor()
        onNodeWithTag(MOMENT_SWITCH_TAG).performClick()
        onNodeWithTag(MOMENT_SWITCH_TAG).performClick()
        onNodeWithTag(MOMENT_SWITCH_TAG).assertIsOff()
        onNodeWithContentDescription("Send message").performClick()
        assertEquals(listOf("message"), sent)
    }

    @Test
    fun theSwitchIsLockedWhileTheMomentIsShared() = runDesktopComposeUiTest(width = 412, height = 900) {
        editor()
        onNodeWithTag(MOMENT_SWITCH_TAG).performClick().assertIsEnabled()
        sharing = true
        onNodeWithTag(MOMENT_SWITCH_TAG).assertIsOn().assertIsNotEnabled()
    }

    @Test
    fun viewOnceTakesTheSwitchAwayAndStaysViewOnce() = runDesktopComposeUiTest(width = 412, height = 900) {
        koin.koin.get<UserPreferences>().viewOnceIntroSeen = true
        editor()
        onNodeWithTag(VIEW_ONCE_TOGGLE_TAG).performClick()
        onNodeWithTag(MOMENT_SWITCH_TAG).assertDoesNotExist()
        onNodeWithContentDescription("Send message").performClick()
        assertEquals(listOf("view once"), sent)
    }

    @Test
    fun theSwitchSharesOneLineWithTheOtherControls() {
        for (width in listOf(360, 390, 412, 900)) for (on in listOf(false, true)) runDesktopComposeUiTest(width = width, height = 900) {
            editor()
            if (on) onNodeWithTag(MOMENT_SWITCH_TAG).performClick()
            waitForIdle()
            val quality = onNodeWithTag("mediaQualityChip").getBoundsInRoot()
            val switch = onNodeWithTag(MOMENT_SWITCH_TAG).getBoundsInRoot()
            assertEquals(quality.top + quality.bottom, switch.top + switch.bottom, "width=$width on=$on")
            assertTrue(switch.right <= width.dp - 16.dp, "width=$width on=$on: $switch")
        }
    }

    @Test
    fun aLargeFontNeverSplitsAWordOfTheLabel() {
        for (fontScale in listOf(1f, 1.3f, 1.6f, 2f)) runDesktopComposeUiTest(width = 360, height = 900) {
            editor(fontScale = fontScale)
            val layouts = mutableListOf<TextLayoutResult>()
            onNodeWithText("Share as moment", useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(2, layouts.single().lineCount, "fontScale=$fontScale")
        }
    }

    @Test
    fun noSwitchWhereMomentsArentOffered() = runDesktopComposeUiTest(width = 412, height = 900) {
        editor(offersMoments = false)
        onNodeWithTag(MOMENT_SWITCH_TAG).assertDoesNotExist()
        onNodeWithText("Message", useUnmergedTree = true).assertIsDisplayed()
    }
}
