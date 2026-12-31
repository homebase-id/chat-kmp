package id.homebase.core.test

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import java.io.File
import javax.imageio.ImageIO

/** Writes what shows to CARD_SHOTS_DIR, when it is set, to look at. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.saveCardShot(name: String) {
    val dir = System.getenv("CARD_SHOTS_DIR")?.let(::File) ?: return
    dir.mkdirs()
    ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", File(dir, "$name.png"))
}
