package id.homebase.api.image

import android.graphics.BitmapFactory
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import id.homebase.api.lib.image.ImageFormatDetector
import java.io.ByteArrayInputStream
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [LibraryPhoto.LANDSCAPE_6_HEIC] through Android's own HEIC path. Must run on a device: the bug is
 * `BitmapFactory` + `Bitmap.compress`, both of which are stubs on the host JVM, and the jvm/skia actuals take an
 * entirely different (Skia, EXIF-aware) path. CI doesn't run `connectedAndroidDeviceTest`, so run it locally with a booted device:
 *
 *   ./gradlew homebase-api:connectedAndroidDeviceTest
 */
@RunWith(AndroidJUnit4::class)
class HeicOrientationAndroidTest {

    private fun fixture(): ByteArray = LibraryPhoto.LANDSCAPE_6_HEIC.bytes

    @Test
    fun fixture_isHeicTaggedRotate90() {
        val heic = fixture()
        assertTrue(ImageFormatDetector.isHeic(heic), "$FIXTURE must be detected as HEIC")
        assertEquals(
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface(ByteArrayInputStream(heic))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED),
            "$FIXTURE must carry EXIF orientation 6",
        )
    }

    /**
     * The premise of the fix. If a platform ever starts applying the tag inside `BitmapFactory`,
     * `convertHeicToJpeg` would rotate a second time — this fails first and says so.
     */
    @Test
    fun bitmapFactory_returnsSensorPixels_notDisplayPixels() {
        val heic = fixture()
        val raw = assertNotNull(
            BitmapFactory.decodeByteArray(heic, 0, heic.size, null),
            "Device cannot decode HEIC at all — HEIF decode needs API 28+ and an HEVC decoder",
        )
        assertEquals(SENSOR_W to SENSOR_H, raw.width to raw.height, "BitmapFactory must hand back the un-rotated sensor frame")
        raw.recycle()
    }

    @Test
    fun convertHeicToJpeg_bakesOrientationIntoPixels() {
        val jpeg = assertNotNull(convertHeicToJpeg(fixture()), "HEIC conversion returned null")

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        assertEquals(
            DISPLAY_W to DISPLAY_H,
            bounds.outWidth to bounds.outHeight,
            "Converted JPEG must be upright ${DISPLAY_W}x$DISPLAY_H, not the ${SENSOR_W}x$SENSOR_H sensor frame",
        )

        assertEquals(
            ExifInterface.ORIENTATION_UNDEFINED,
            ExifInterface(ByteArrayInputStream(jpeg))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED),
            "Converted JPEG must be self-describing — no leftover tag for a consumer to re-apply",
        )
    }

    /** Proves the rotation went 90 clockwise rather than counter-clockwise. */
    @Test
    fun convertHeicToJpeg_putsRedFlowersAtBottomLeft() {
        val jpeg = assertNotNull(convertHeicToJpeg(fixture()), "HEIC conversion returned null")
        val upright = assertNotNull(ImageUtils.decodeToArgb(jpeg))
        val flowers = upright.redness(0, 350, 150, 100)
        val trees = upright.redness(450, 0, 150, 100)
        assertTrue(flowers > trees, "Bottom-left (flowers, ratio=$flowers) should out-red top-right (trees, ratio=$trees)")
    }

    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.R)
    @RequiresApi(Build.VERSION_CODES.R)
    fun imagePipeline_doesNotRotateTwice() {
        val result = ImageUtils.compressOnly(fixture(), ImageFormat.JPEG, 90)
        assertEquals(
            DISPLAY_W to DISPLAY_H,
            result.size.pixelWidth to result.size.pixelHeight,
            "A second rotation would land back on ${SENSOR_W}x$SENSOR_H",
        )
    }

    private companion object {
        val FIXTURE = LibraryPhoto.LANDSCAPE_6_HEIC.file
        val DISPLAY_W = LibraryPhoto.LANDSCAPE_6_HEIC.displayed.pixelWidth
        val DISPLAY_H = LibraryPhoto.LANDSCAPE_6_HEIC.displayed.pixelHeight
        val SENSOR_W = DISPLAY_H
        val SENSOR_H = DISPLAY_W
    }
}
