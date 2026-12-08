package id.homebase.api.media

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import id.homebase.api.file.AndroidFileOperationsProvider
import java.io.FileNotFoundException
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidMediaMetadataReaderTest {

    class NoFiles : ContentProvider() {
        override fun onCreate() = true
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = throw FileNotFoundException("no $uri")
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sortOrder: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    @Test
    fun aContentUriThatCantBeOpenedThrowsAndOnlyTheSoftReadTakesItForNone() = runTest {
        Robolectric.setupContentProvider(NoFiles::class.java, AUTHORITY)
        val reader = MediaMetadataReader(AndroidFileOperationsProvider(ApplicationProvider.getApplicationContext()))
        val missing = "content://$AUTHORITY/photo.jpg"

        assertFailsWith<FileNotFoundException> { reader.imageOrThrow(missing) }
        assertNull(reader.image(missing))
    }

    private companion object {
        const val AUTHORITY = "id.homebase.api.test.nofiles"
    }
}
