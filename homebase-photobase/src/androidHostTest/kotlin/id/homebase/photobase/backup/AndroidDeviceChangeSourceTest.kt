package id.homebase.photobase.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
}
