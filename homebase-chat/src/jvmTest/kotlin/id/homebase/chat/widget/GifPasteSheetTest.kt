package id.homebase.chat.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import id.homebase.resources.MR
import id.homebase.resources.chat_gif_paste_as_gif
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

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
        // Send as GIF is the lower of the two choices.
        val row = onNodeWithText(runBlocking { getString(MR.string.chat_gif_paste_as_gif) }).assertIsDisplayed().fetchSemanticsNode()
        // boundsInRoot is what's left after clipping; size is what it measured.
        assertEquals(row.size.height.toFloat(), row.boundsInRoot.height, "Send as GIF is cut off")
    }
}
