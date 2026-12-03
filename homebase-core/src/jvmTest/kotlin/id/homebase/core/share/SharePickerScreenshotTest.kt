package id.homebase.core.share

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.theme.HomebaseTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class, ExperimentalMaterial3Api::class)
class SharePickerScreenshotTest {
    private val outDir = File("../build/polish-shots").apply { mkdirs() }

    private val inApp = listOf(ShareDestination.Moments, ShareDestination.WebDrop)
    private val android = listOf(ShareDestination.Feed, ShareDestination.Vault, ShareDestination.WebDrop, ShareDestination.Filesync, ShareDestination.Moments)

    private fun shot(name: String, width: Int, height: Int, content: @Composable () -> Unit) {
        for (dark in listOf(false, true)) {
            runDesktopComposeUiTest(width, height) {
                setContent {
                    HomebaseTheme(darkTheme = dark, updatesSystemChrome = false) {
                        Surface(Modifier.fillMaxSize(), content = content)
                    }
                }
                waitForIdle()
                val image = onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage()
                ImageIO.write(image, "png", File(outDir, "share-$name-${if (dark) "dark" else "light"}.png"))
            }
        }
    }

    // The Android picker's destinations, between its shared-content preview and its conversation list; given out of order on purpose.
    @Composable
    private fun AndroidPicker() = Column {
        HorizontalDivider()
        ShareDestinationGroup(android, onPick = {}, containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    }

    // The sheet's and dialog's own windows aren't in the captured scene, so their surfaces are drawn here.
    @Composable
    private fun PhoneSheet() = Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)), contentAlignment = Alignment.BottomCenter) {
        Surface(color = BottomSheetDefaults.ContainerColor, shape = BottomSheetDefaults.ExpandedShape, modifier = Modifier.fillMaxWidth()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                BottomSheetDefaults.DragHandle()
                SharePickerContent(inApp, fileCount = 3, onDialog = false, onPick = {})
                // The gesture bar the real sheet insets its content above.
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    @Composable
    private fun WideDialog() = Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)), contentAlignment = Alignment.Center) {
        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp, modifier = Modifier.padding(24.dp).widthIn(max = 520.dp)) {
            Box(Modifier.padding(top = 24.dp)) { SharePickerContent(inApp, fileCount = 1, onDialog = true, onPick = {}) }
        }
    }

    @Test
    fun phone() {
        shot("phone-android-picker", 412, 600) { AndroidPicker() }
        shot("phone-picker-sheet", 412, 900) { PhoneSheet() }
    }

    @Test
    fun wide() {
        shot("wide-picker-dialog", 1100, 760) { WideDialog() }
    }
}
