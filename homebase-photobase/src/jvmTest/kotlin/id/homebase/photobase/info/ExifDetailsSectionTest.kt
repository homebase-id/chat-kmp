package id.homebase.photobase.info

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.image.ImageMetadata
import kotlin.test.Test
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class ExifDetailsSectionTest {
    private val withDetails = ImageMetadata(cameraMake = "Leica", cameraModel = "Q3", software = "Darkroom 7")

    @Test
    fun nothingOutsideTheHeaderLeavesTheSectionOut() = runComposeUiTest {
        setContent { Column { ExifDetailsSection(Uuid.random(), ImageMetadata(cameraMake = "Leica", cameraModel = "Q3", lensModel = "Summilux 28"), showGpsFix = false) } }

        onNodeWithTag(EXIF_DETAILS_HEADER_TAG).assertDoesNotExist()
    }

    @Test
    fun startsFoldedAndATapOpensAndClosesIt() = runComposeUiTest {
        setContent { Column { ExifDetailsSection(Uuid.random(), withDetails, showGpsFix = false) } }

        onNodeWithText("Darkroom 7").assertDoesNotExist()
        onNodeWithTag(EXIF_DETAILS_HEADER_TAG).performClick()
        onNodeWithText("Darkroom 7").assertExists()
        onNodeWithTag(EXIF_DETAILS_HEADER_TAG).performClick()
        onNodeWithText("Darkroom 7").assertDoesNotExist()
    }

    @Test
    fun anotherPhotoOpensFolded() = runComposeUiTest {
        var photo by mutableStateOf(Uuid.random())
        setContent { Column { ExifDetailsSection(photo, withDetails, showGpsFix = false) } }

        onNodeWithTag(EXIF_DETAILS_HEADER_TAG).performClick()
        onNodeWithText("Darkroom 7").assertExists()
        photo = Uuid.random()
        onNodeWithText("Darkroom 7").assertDoesNotExist()
    }
}
