package id.homebase.photobase.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidDeviceChangeSourceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    // MediaStore's row for an asset, answering only the columns asked for, as the real provider does.
    class Media : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor {
            val row = mapOf(
                MediaStore.MediaColumns.MIME_TYPE to "image/png",
                MediaStore.MediaColumns.DISPLAY_NAME to "Screenshot_20241115.png",
                MediaStore.MediaColumns.BUCKET_DISPLAY_NAME to folder,
                MediaStore.MediaColumns.IS_FAVORITE to 1,
            )
            return MatrixCursor(projection).apply { addRow(projection!!.map { row.getValue(it) }) }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

        companion object {
            var folder = "Screenshots"
        }
    }

    class Selections : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor {
            seen += selection.orEmpty()
            return MatrixCursor(projection)
        }
        // MediaStore.getVersion reads EXTRA_TEXT back.
        override fun call(method: String, arg: String?, extras: Bundle?) = Bundle().apply { putString(Intent.EXTRA_TEXT, "1") }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

        companion object {
            val seen = mutableListOf<String>()
        }
    }

    // Album list, scan and deletion listing.
    private suspend fun selections(): List<String> {
        Selections.seen.clear()
        Robolectric.setupContentProvider(Selections::class.java, MediaStore.AUTHORITY)
        val source = AndroidDeviceChangeSource(context)
        source.albums()
        source.changes(emptyMap(), emptySet(), wantCurrentIds = true)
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

    @Test
    @Config(sdk = [28])
    fun android9QueriesNeverNameIsPending() = runTest {
        val selections = selections()
        assertEquals(6, selections.size)
        selections.forEach { assertFalse(it, it.contains(MediaStore.MediaColumns.IS_PENDING)) }
    }

    @Test
    fun android10AndUpQueriesLeaveOutPendingRows() = runTest {
        val primary = StorageVolumeBuilder("primary", File("/sdcard"), "Internal", Process.myUserHandle(), Environment.MEDIA_MOUNTED)
            .setIsPrimary(true).build()
        shadowOf(context.getSystemService(StorageManager::class.java)).addStorageVolume(primary)
        val selections = selections()
        assertEquals(6, selections.size)
        selections.forEach { assertTrue(it, it.contains("${MediaStore.MediaColumns.IS_PENDING} = 0")) }
    }
}
