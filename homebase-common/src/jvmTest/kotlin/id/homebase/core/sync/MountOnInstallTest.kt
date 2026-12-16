package id.homebase.core.sync

import id.homebase.core.config.photosLabeledDrive
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class MountOnInstallTest {
    private val activated = mutableListOf<Any>()

    @Test
    fun aRegisteredDriveIsLeftToTheLoginPreMount() = runTest {
        mountUnlessRegistered(photosLabeledDrive, mounted = false, registered = { true }, activate = { activated += it })

        assertEquals(emptyList(), activated)
    }

    @Test
    fun anUnregisteredDriveIsActivated() = runTest {
        mountUnlessRegistered(photosLabeledDrive, mounted = false, registered = { false }, activate = { activated += it })

        assertEquals(listOf<Any>(photosLabeledDrive), activated)
    }

    @Test
    fun aMountedDriveIsNotActivatedAgain() = runTest {
        mountUnlessRegistered(photosLabeledDrive, mounted = true, registered = { false }, activate = { activated += it })

        assertEquals(emptyList(), activated)
    }
}
