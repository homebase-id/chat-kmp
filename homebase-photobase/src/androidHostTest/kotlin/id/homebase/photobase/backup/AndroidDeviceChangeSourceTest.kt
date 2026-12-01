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
            return MatrixCursor(projection)
        }

        companion object {
            val seen = mutableListOf<String>()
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
    fun aVolumeThatDidNotAnswerTheListingIsNotCheckedAndIsScannedInFullNextTime() = runTest {
        Robolectric.setupContentProvider(NoIds::class.java, MediaStore.AUTHORITY)
        addPrimaryVolume()
        val volume = MediaStore.getExternalVolumeNames(context).single()
        for (throws in listOf(false, true)) {
            NoIds.throws = throws

            val changes = AndroidDeviceChangeSource(context).changes(emptyMap(), emptySet(), wantListing = true)

            assertFalse(changes.listing!!.checked("$volume/images/1"))
            assertEquals("", changes.newCheckpoint["mounted"])
        }
    }

    @Test
    fun aVolumeThatWasOutIsScannedInFull() = runTest {
        Selections.seen.clear()
        Robolectric.setupContentProvider(Selections::class.java, MediaStore.AUTHORITY)
        addPrimaryVolume()
        val volume = MediaStore.getExternalVolumeNames(context).single()
        val source = AndroidDeviceChangeSource(context)
        fun sawDelta() = Selections.seen.any { it.contains(MediaStore.MediaColumns.GENERATION_MODIFIED) }

        val next = source.changes(mapOf(volume to "1|5", "mounted" to ""), emptySet(), wantListing = false).newCheckpoint
        assertFalse("its generation was stored while it was out", sawDelta())

        Selections.seen.clear()
        source.changes(next, emptySet(), wantListing = false)
        assertTrue(sawDelta())

        Selections.seen.clear()
        source.changes(mapOf(volume to "1|5"), emptySet(), wantListing = false)
        assertTrue("a checkpoint from before the mounted record", sawDelta())
    }

    // One volume, two kinds: albums, the scan, and the device and album-choice listings make eight queries.
    private suspend fun selections(): List<String> {
        Selections.seen.clear()
        Robolectric.setupContentProvider(Selections::class.java, MediaStore.AUTHORITY)
        val source = AndroidDeviceChangeSource(context)
        source.albums()
        source.changes(emptyMap(), emptySet(), wantListing = true)
        assertEquals(8, Selections.seen.size)
        return Selections.seen.toList()
    }

    private suspend fun factsOf(folder: String, kind: String = "images"): LibraryFacts {
        Media.folder = folder
        Robolectric.setupContentProvider(Media::class.java, MediaStore.AUTHORITY)
        return AndroidDeviceChangeSource(context).export("external/$kind/5", BackupMediaType.Image).facts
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

    private fun addPrimaryVolume() {
        val primary = StorageVolumeBuilder("primary", File("/sdcard"), "Internal", Process.myUserHandle(), Environment.MEDIA_MOUNTED)
            .setIsPrimary(true).build()
        shadowOf(context.getSystemService(StorageManager::class.java)).addStorageVolume(primary)
    }

    @Test
    fun android10AndUpQueriesLeaveOutPendingRows() = runTest {
        addPrimaryVolume()
        (selectionsAt(Build.VERSION_CODES.Q) + selections()).forEach {
            assertTrue(it, it.contains("${MediaStore.MediaColumns.IS_PENDING} = 0"))
        }
    }
}
