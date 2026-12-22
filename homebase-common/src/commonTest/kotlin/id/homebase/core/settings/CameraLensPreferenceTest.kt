package id.homebase.core.settings

import id.homebase.core.camera.CameraLens
import kotlin.test.Test
import kotlin.test.assertEquals

class CameraLensPreferenceTest {

    @Test
    fun theCameraOpensOnTheBackLensUntilAFlip() {
        assertEquals(CameraLens.Back, UserPreferences(InMemorySettings()).cameraLens)
    }

    @Test
    fun theLastLensSurvivesAReopen() {
        val settings = InMemorySettings()
        UserPreferences(settings).cameraLens = CameraLens.Front

        assertEquals(CameraLens.Front, UserPreferences(settings).cameraLens)
    }
}
