package id.homebase.core.settings

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FrameHitchLoggingPreferenceTest {

    @Test
    fun offByDefault() {
        assertFalse(UserPreferences(InMemorySettings()).frameHitchLogging.value)
    }

    @Test
    fun turningItOnPersists() {
        val settings = InMemorySettings()
        UserPreferences(settings).setFrameHitchLogging(true)

        assertTrue(UserPreferences(settings).frameHitchLogging.value)
    }
}
