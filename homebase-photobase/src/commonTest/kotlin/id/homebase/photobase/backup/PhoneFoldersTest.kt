package id.homebase.photobase.backup

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.photobase.PhotobaseRecord
import id.homebase.photobase.gallery.ensurePhoneFolder
import id.homebase.photobase.gallery.galleryTestFile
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
    private var albumsFail = false
    private val deviceAlbums = mutableListOf(DeviceAlbum("wa-img", "WhatsApp Images", 3), DeviceAlbum("wa-vid", "WhatsApp Video", 1), DeviceAlbum("shots", "Screenshots", 2))

    private val folders = PhoneFolders(
        albums = { reads++; if (albumsFail) throw IllegalStateException("MediaStore") else deviceAlbums.toList() },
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
    fun anAlbumShownInTheLibraryHasNoFolderEvenBesideAnotherAlbum() = runTest {
        settings = BackupSettings(timelineAlbumIds = setOf("shots"))
        assertNull(folders.of(listOf("shots")))
        assertNull(folders.of(listOf("wa-img", "shots")), "iOS albums overlap: the library choice wins")
        assertEquals(0, reads, "kept albums aren't looked up")
    }

    @Test
    fun aFailedAlbumReadIsTriedAgain() = runTest {
        albumsFail = true
        assertFailsWith<IllegalStateException> { folders.of(listOf("wa-img")) }
        albumsFail = false

        assertEquals(phoneFolderId("WhatsApp"), folders.of(listOf("wa-img")))
    }

    @Test
    fun afterAResetAFoldersRecordIsWrittenAgain() = runTest {
        folders.of(listOf("wa-img"))
        folders.forget()
        folders.of(listOf("wa-img"))

        assertEquals(2, ensured.size)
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

    private fun iphoneAlbum(id: String, name: String) = DeviceAlbum(id, name, 1, libraryByDefault = appOf(name) == null)

    @Test
    fun onAnIphoneOnlyAnAppNamedAlbumIsAFolderByDefault() = runTest {
        deviceAlbums += listOf(iphoneAlbum("ios-wa", "WhatsApp"), iphoneAlbum("holiday", "Holiday"))

        assertEquals(phoneFolderId("WhatsApp"), folders.of(listOf("ios-wa")))
        assertNull(folders.of(listOf("holiday")), "the owner's own album stays in the library")
        assertNull(folders.of(listOf("ios-wa", "holiday")), "a library album wins")
        assertNull(folders.of(emptyList()), "a camera photo")
        deviceAlbums += DeviceAlbum("android-holiday", "Holiday", 1)
        assertEquals(phoneFolderId("Holiday"), folders.of(listOf("android-holiday")), "Android: every listed album is a folder")
    }

    @Test
    fun theOwnersChoiceOverridesEitherDefault() = runTest {
        deviceAlbums += listOf(iphoneAlbum("ios-wa", "WhatsApp"), iphoneAlbum("holiday", "Holiday"))
        val (wa, holiday) = deviceAlbums.takeLast(2)
        settings = settings.withAlbumInLibrary(wa, true).withAlbumInLibrary(holiday, false)

        assertNull(folders.of(listOf("ios-wa")))
        assertEquals(phoneFolderId("Holiday"), folders.of(listOf("holiday")))

        deviceAlbums += iphoneAlbum("trip", "Trip")
        assertEquals(phoneFolderId("Holiday"), folders.of(listOf("trip", "holiday")), "a folder the owner chose beats a library default")

        settings = settings.withAlbumInLibrary(wa, false)
        assertEquals(phoneFolderId("WhatsApp"), folders.of(listOf("ios-wa")))
        assertEquals(BackupSettings(folderAlbumIds = setOf("holiday")), settings, "back to its default is no choice")
    }

    @Test
    fun anAppsFoldersAreOneNameOnEveryPhoneAndTheIdIgnoresCase() {
        assertEquals("WhatsApp", phoneFolderName("WhatsApp Images"))
        assertEquals("WhatsApp", phoneFolderName("WhatsApp"))
        assertEquals("WhatsApp", phoneFolderName("whatsapp animated gifs"))
        assertEquals("Telegram", phoneFolderName("Telegram Video"))
        assertEquals("Holiday Photos", phoneFolderName(" Holiday Photos "))
        assertEquals("Signal Hill Hike", phoneFolderName("Signal Hill Hike"), "only an app's own folder names")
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

    @Test
    fun aFoldersRecordIsWrittenOnlyWhenItHasNone() = runTest {
        val id = phoneFolderId("WhatsApp")
        var held: HomebaseFile? = null
        val uploads = mutableListOf<UploadFileRequest>()
        val record = PhotobaseRecord({ _, _ -> held }, { uploads += it }, { error("no update") }) { _, _ -> null }

        record.ensurePhoneFolder(id, "WhatsApp")
        assertEquals(id, uploads.single().metadata.appData.uniqueId)
        assertEquals(PhotobaseProtocol.PhoneFolderFileType, uploads.single().metadata.appData.fileType)

        held = galleryTestFile(0)
        record.ensurePhoneFolder(id, "WhatsApp")
        assertEquals(1, uploads.size, "another phone's record stands")
    }
}
