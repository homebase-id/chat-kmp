package id.homebase.core.ui.screens.moments

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.KeyHeader
import id.homebase.api.common.OdinId
import id.homebase.core.moments.MomentsAlbumZoom
import id.homebase.core.moments.services.MomentFeedItem
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class MomentsAlbumRotationTest {

    private val moment = MomentFeedItem(
        id = Uuid.random(),
        fileId = Uuid.random(),
        driveId = Uuid.random(),
        keyHeader = KeyHeader.empty(),
        isEncrypted = false,
        payloads = emptyList(),
        description = "A note",
        userDateMs = 1_790_000_000_000L,
        createdMs = 1_790_000_000_000L,
        previewThumbnail = null,
        reactionPreview = null,
        senderOdinId = null,
        originalAuthor = OdinId("frodo.baggins.demo.rocks"),
        source = null,
        recipients = emptyList(),
        commentsEnabled = true,
        versionTag = null,
        ownReactions = emptyList(),
    )

    // Rotating a phone from landscape to portrait: the cells' rounded corners animate to square.
    @Test
    fun `the album goes from wide to narrow without crashing`() = runDesktopComposeUiTest(400, 800) {
        var wide by mutableStateOf(true)
        mainClock.autoAdvance = false
        setContent {
            HomebaseTheme(darkTheme = true) {
                MomentsAlbumGrid(listOf(moment), MomentsAlbumZoom.Day, onZoomChange = {}, onOpenMoment = { _, _ -> }, wide = wide)
            }
        }
        mainClock.advanceTimeBy(500)
        wide = false
        repeat(90) { mainClock.advanceTimeByFrame() }
    }
}
