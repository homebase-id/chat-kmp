package id.homebase.chat.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

// chat_gif_paste_as_gif's English text: the second, and lower, of the sheet's two choices.
private const val SEND_AS_GIF = "Send as GIF"

@OptIn(ExperimentalTestApi::class)
class GifPasteSheetTest {

    @BeforeTest
    fun koin() {
        stopKoin()
        startKoin { modules(module { single { ImageLoader.Builder(PlatformContext.INSTANCE).build() } }) }
    }

    @AfterTest
    fun stop() = stopKoin()

    // A phone on its side is the wide (dialog) branch at about 360 dp tall.
    @Test
    fun onAShortScreenBothChoicesAreShownWhole() = runDesktopComposeUiTest(800, 360) {
        setContent { MaterialTheme { GifPasteSheet(ByteArray(0), onSendAsSticker = {}, onSendAsGif = {}, onDismiss = {}) } }
        val row = onNodeWithText(SEND_AS_GIF).assertIsDisplayed().fetchSemanticsNode()
        // boundsInRoot is what's left after clipping; size is what it measured.
        assertEquals(row.size.height.toFloat(), row.boundsInRoot.height, "Send as GIF is cut off")
    }
}
