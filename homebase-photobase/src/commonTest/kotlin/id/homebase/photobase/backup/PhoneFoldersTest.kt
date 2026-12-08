package id.homebase.photobase.backup

import id.homebase.api.client.drives.files.ArchivalStatus
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class PhoneFoldersTest {
    private var reads = 0
    private var settings = BackupSettings()
    private val ensured = mutableListOf<Pair<Uuid, String>>()
    private var ensureFails = false
    private val deviceAlbums = mutableListOf(DeviceAlbum("wa-img", "WhatsApp Images", 3), DeviceAlbum("wa-vid", "WhatsApp Video", 1), DeviceAlbum("shots", "Screenshots", 2))

    private val folders = PhoneFolders(
        albums = { reads++; deviceAlbums.toList() },
        settings = { settings },
        ensure = { id, name -> if (ensureFails) throw IllegalStateException("offline"); ensured += id to name },
    )

    @Test
    fun aCameraPhotoStaysOnTheTimelineAndAsksForTheAlbumsOnce() = runTest {
        assertNull(folders.of(listOf("camera-bucket")))
        assertNull(folders.of(listOf("camera-bucket")))
        assertNull(folders.of(emptyList()))
        assertEquals(1, reads)
    }

    @Test
    fun anAppsImagesAndVideosShareOneFolderWhoseRecordIsWrittenOnce() = runTest {
        val images = folders.of(listOf("wa-img"))
        val videos = folders.of(listOf("wa-vid"))

        assertEquals(phoneFolderId("WhatsApp"), images)
        assertEquals(images, videos)
        assertEquals(listOf(phoneFolderId("WhatsApp") to "WhatsApp"), ensured)
        assertEquals(phoneFolderId("Screenshots"), folders.of(listOf("shots")))
    }

    @Test
    fun anAlbumShownInTheLibraryHasNoFolder() = runTest {
        settings = BackupSettings(timelineAlbumIds = setOf("shots"))
        assertNull(folders.of(listOf("shots")))
        assertEquals(0, reads, "kept albums aren't looked up")
    }

    @Test
    fun anAlbumMadeSinceTheLastReadIsFound() = runTest {
        assertNull(folders.of(listOf("camera-bucket")))
        deviceAlbums += DeviceAlbum("tg", "Telegram Images", 1)

        assertEquals(phoneFolderId("Telegram"), folders.of(listOf("tg")))
        assertEquals(2, reads)
    }

    @Test
    fun noPhotoGoesIntoAFolderWhoseRecordCouldntBeWritten() = runTest {
        ensureFails = true
        assertFailsWith<IllegalStateException> { folders.of(listOf("wa-img")) }
        ensureFails = false

        assertEquals(phoneFolderId("WhatsApp"), folders.of(listOf("wa-img")))
        assertEquals(1, ensured.size, "written on the next try")
    }

    @Test
    fun anAppsFoldersAreOneNameOnEveryPhoneAndTheIdIgnoresCase() {
        assertEquals("WhatsApp", phoneFolderName("WhatsApp Images"))
        assertEquals("WhatsApp", phoneFolderName("WhatsApp"))
        assertEquals("WhatsApp", phoneFolderName("whatsapp animated gifs"))
        assertEquals("Telegram", phoneFolderName("Telegram Video"))
        assertEquals("Holiday Photos", phoneFolderName(" Holiday Photos "))
        assertEquals(phoneFolderId("WhatsApp"), phoneFolderId("whatsapp"))
    }

    @Test
    fun aFoldersPhotoIsUploadedInItsFolderAndOffTheTimeline() {
        val folder = Uuid.random()
        val inFolder = photoMetadata(Uuid.random(), 1, 0, PhotoContent(), folder = folder).appData
        val onTimeline = photoMetadata(Uuid.random(), 1, 0, PhotoContent()).appData

        assertEquals(folder, inFolder.groupId)
        assertEquals(ArchivalStatus(10), inFolder.archivalStatus)
        assertNull(onTimeline.groupId)
        assertNull(onTimeline.archivalStatus)
    }
}
