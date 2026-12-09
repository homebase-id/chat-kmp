package id.homebase.photobase.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.StorageVolumeBuilder
import org.robolectric.util.ReflectionHelpers
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidDeviceChangeSourceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    abstract class FakeMediaStore : ContentProvider() {
        override fun onCreate() = true
        // MediaStore.getVersion, which every scan calls on API 30+, reads EXTRA_TEXT back.
        override fun call(method: String, arg: String?, extras: Bundle?) = Bundle().apply { putString(Intent.EXTRA_TEXT, "1") }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    // MediaStore's row for an asset, answering only the columns asked for, as the real provider does.
    class Media : FakeMediaStore() {
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor {
            val row = mapOf(
                MediaStore.MediaColumns.MIME_TYPE to "image/png",
                MediaStore.MediaColumns.DISPLAY_NAME to "Screenshot_20241115.png",
                MediaStore.MediaColumns.BUCKET_DISPLAY_NAME to folder,
                MediaStore.MediaColumns.IS_FAVORITE to 1,
            )
            return MatrixCursor(projection).apply { addRow(projection!!.map { row.getValue(it) }) }
        }

        companion object {
            var folder = "Screenshots"
        }
    }

    class Selections : FakeMediaStore() {
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor {
            seen += selection.orEmpty()
            seenArgs += args.orEmpty().toList()
            return MatrixCursor(projection)
        }

        companion object {
            val seen = mutableListOf<String>()
            val seenArgs = mutableListOf<List<String>>()
        }
    }

    // Folders outside the camera roll: three in Download (one a video), one in Pictures.
    class Folders : FakeMediaStore() {
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor {
            val rows = if (uri.pathSegments.contains("video")) listOf("d" to "Download") else listOf("d" to "Download", "d" to "Download", "p" to "Pictures")
            return MatrixCursor(projection).apply { rows.forEach { (id, name) -> addRow(arrayOf(id, name)) } }
        }
    }

    // Rows 1 and 2 of each kind, only row 1 in the camera roll; the scan itself finds nothing.
    class Ids : FakeMediaStore() {
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor =
            MatrixCursor(projection).apply {
                if (projection?.toList() == listOf(MediaStore.MediaColumns._ID)) {
                    addRow(arrayOf(1L))
                    if (!selection.orEmpty().contains(MediaStore.MediaColumns.RELATIVE_PATH)) addRow(arrayOf(2L))
                }
            }
    }

    @Test
    fun theListingIsTheWholeDeviceAndReadsOnlyMountedVolumes() = runTest {
        Robolectric.setupContentProvider(Ids::class.java, MediaStore.AUTHORITY)
        addPrimaryVolume()
        val volume = MediaStore.getExternalVolumeNames(context).single()

        val listing = AndroidDeviceChangeSource(context).changes(emptyMap(), emptySet(), wantListing = true).listing!!

        assertEquals(setOf("$volume/images/1", "$volume/images/2", "$volume/video/1", "$volume/video/2"), listing.onDevice)
        assertEquals(setOf("$volume/images/1", "$volume/video/1"), listing.inChoice)
        assertTrue(listing.checked("$volume/images/9"))
        assertFalse("a card that is out", listing.checked("1234-abcd/images/1"))
    }

    // Answers the scan but not the id listings, as a volume ejected mid-listing does: with null, or by throwing.
    class NoIds : FakeMediaStore() {
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor? {
            if (projection?.toList() != listOf(MediaStore.MediaColumns._ID)) return MatrixCursor(projection)
            if (throws) throw IllegalArgumentException("Volume not found")
            return null
        }

        companion object {
            var throws = false
        }
    }

    @Test
    fun aVolumeThatDidNotAnswerTheListingIsNotChecked() = runTest {
        Robolectric.setupContentProvider(NoIds::class.java, MediaStore.AUTHORITY)
        addPrimaryVolume()
        val volume = MediaStore.getExternalVolumeNames(context).single()
        NoIds.throws = false

        val listing = AndroidDeviceChangeSource(context).changes(emptyMap(), emptySet(), wantListing = true).listing!!

        assertFalse(listing.checked("$volume/images/1"))
    }

    @Test
    fun aThrowFromAVolumeStillMountedIsARealError() = runTest {
        Robolectric.setupContentProvider(NoIds::class.java, MediaStore.AUTHORITY)
        addPrimaryVolume()
        NoIds.throws = true

        assertTrue(runCatching { AndroidDeviceChangeSource(context).changes(emptyMap(), emptySet(), wantListing = true) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun aPhotoOnACardThatIsOutWaitsForIt() = runTest {
        addPrimaryVolume()

        assertTrue(runCatching { AndroidDeviceChangeSource(context).export("1234-abcd/images/5", BackupMediaType.Image) }.exceptionOrNull() is StorageOutException)
        assertTrue(runCatching { AndroidDeviceChangeSource(context).export("garbage", BackupMediaType.Image) }.exceptionOrNull() is AssetPermanentlyUnavailableException)
    }

    // One volume, two kinds: albums, the scan, and the device and album-choice listings make eight queries.
    private suspend fun selections(): List<String> {
        Selections.seen.clear()
        Selections.seenArgs.clear()
        Robolectric.setupContentProvider(Selections::class.java, MediaStore.AUTHORITY)
        val source = AndroidDeviceChangeSource(context)
        source.albums()
        source.changes(emptyMap(), emptySet(), wantListing = true)
        assertEquals(8, Selections.seen.size)
        return Selections.seen.toList()
    }

    private fun addPrimaryVolume() {
        val primary = StorageVolumeBuilder("primary", File("/sdcard"), "Internal", Process.myUserHandle(), Environment.MEDIA_MOUNTED)
            .setIsPrimary(true).build()
        shadowOf(context.getSystemService(StorageManager::class.java)).addStorageVolume(primary)
    }

    private suspend fun factsOf(folder: String, kind: String = "images"): LibraryFacts {
        Media.folder = folder
        Robolectric.setupContentProvider(Media::class.java, MediaStore.AUTHORITY)
        return AndroidDeviceChangeSource(context).export("external/$kind/5", BackupMediaType.Image).facts
    }

    @Test
    fun theDefaultScopeIsTheCameraRollAndTheFolderListLeavesItOut() = runTest {
        addPrimaryVolume()
        // Folder list, scan, whole-device listing, album-choice listing: two kinds each.
        val (folders, scan, onDevice, inChoice) = selections().chunked(2)
        val cameraRoll = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        assertTrue(folders.all { it.contains("NOT IFNULL($cameraRoll, 0)") })
        assertTrue((scan + inChoice).all { it.contains(cameraRoll) && !it.contains("NOT IFNULL") })
        assertTrue(onDevice.none { it.contains(cameraRoll) })
        val (folderArgs, scanArgs, onDeviceArgs, inChoiceArgs) = Selections.seenArgs.chunked(2)
        assertTrue((folderArgs + scanArgs + inChoiceArgs).all { "DCIM/%" in it })
        assertTrue(onDeviceArgs.all { it.isEmpty() })
    }

    @Test
    fun eachFolderCountsItsPhotosAndVideos() = runTest {
        addPrimaryVolume()
        Robolectric.setupContentProvider(Folders::class.java, MediaStore.AUTHORITY)
        assertEquals(
            listOf(DeviceAlbum("d", "Download", 3), DeviceAlbum("p", "Pictures", 1)),
            AndroidDeviceChangeSource(context).albums(),
        )
    }

    @Test
    fun anExportCarriesItsFolderItsFavouriteAndAScreenshotsKind() = runTest {
        assertEquals(LibraryFacts("Screenshots", setOf(PhotoKinds.SCREENSHOT), favorite = true), factsOf("Screenshots"))
        assertEquals(LibraryFacts("WhatsApp Images", favorite = true), factsOf("WhatsApp Images"))
        assertEquals("a screen recording is no screenshot", LibraryFacts("Screenshots", favorite = true), factsOf("Screenshots", kind = "video"))
    }

    // SDK_INT is faked on the 34 sandbox, so only the selection is checked, not what that API level's MediaStore accepts.
    private suspend fun selectionsAt(sdkInt: Int): List<String> {
        val sdk = Build.VERSION.SDK_INT
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdkInt)
        try {
            return selections()
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
        }
    }

    @Test
    fun android9QueriesNeverNameIsPending() = runTest {
        selectionsAt(Build.VERSION_CODES.P).forEach { assertFalse(it, it.contains(MediaStore.MediaColumns.IS_PENDING)) }
    }

    @Test
    fun android10AndUpQueriesLeaveOutPendingRows() = runTest {
        addPrimaryVolume()
        (selectionsAt(Build.VERSION_CODES.Q) + selections()).forEach {
            assertTrue(it, it.contains("${MediaStore.MediaColumns.IS_PENDING} = 0"))
        }
    }
}
