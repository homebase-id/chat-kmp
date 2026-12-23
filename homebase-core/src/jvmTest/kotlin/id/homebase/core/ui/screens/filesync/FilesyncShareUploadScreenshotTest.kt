@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.filesync

import androidx.compose.material3.SnackbarHostState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.core.clipboard.platformFileFromPath
import id.homebase.core.filesync.FilesyncProtocol
import id.homebase.core.share.SharePickerDialog
import id.homebase.core.ui.theme.HomebaseTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class FilesyncShareUploadScreenshotTest {
    private val outDir = File("../build/polish-shots").apply { mkdirs() }

    private val root = FilesyncCrumb(FilesyncProtocol.RootNodeId, null)

    private fun folder(name: String) =
        FilesyncNode(Uuid.random(), FilesyncProtocol.RootNodeId, isFolder = true, name = name, modifiedMs = null, sizeBytes = null)

    private val picker = FilesyncMovePicker(
        nodes = emptyList(),
        path = listOf(root),
        folders = listOf(folder("Documents"), folder("Photos"), folder("Receipts")),
        loading = false,
        incoming = listOf(platformFileFromPath("/tmp/a.pdf"), platformFileFromPath("/tmp/b.jpg")),
    )

    private fun shoot(prefix: String, expected: String, content: @Composable () -> Unit) {
        for ((label, width) in listOf("phone" to 411, "wide" to 1000)) {
            for (dark in listOf(false, true)) {
                runDesktopComposeUiTest(width, 800) {
                    setContent {
                        HomebaseTheme(darkTheme = dark, followsSystemTheme = false) {
                            Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) { content() }
                        }
                    }
                    onNodeWithText(expected).assertExists()
                    val image = onAllNodes(isRoot()).onLast().captureToImage().toAwtImage()
                    ImageIO.write(image, "png", File(outDir, "$prefix-$label-${if (dark) "dark" else "light"}.png"))
                }
            }
        }
    }

    @Test
    fun uploadPicker() = shoot("filesync-upload-picker", "Upload here") { FilesyncMoveSheet(picker, SnackbarHostState()) {} }

    @Test
    fun sharePicker() = shoot("share-picker-filesync", "Upload to Drive") {
        SharePickerDialog(filesyncAvailable = true, vaultAvailable = true, offerFeed = false, onPick = {}, onDismiss = {})
    }
}
