package id.homebase.api.image

import android.graphics.BitmapFactory
import android.os.Build

/** Android's side of [PhotoLibraryContractTest]. */
internal object ThisPhone {
    /** An Ultra HDR JPEG's only: an HEIC's gain map goes out as SDR (THUMBNAILS.md, "HDR"). */
    fun readsGainmapOf(photo: LibraryPhoto): Boolean = photo.hdrStops != null && !photo.isHeic

    /** Whether Android's decoder finds the gain map in [jpeg]; null before Android 14, which has none. */
    fun decoderSeesGainmap(jpeg: ByteArray): Boolean? =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) null
        else BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.hasGainmap() == true
}
