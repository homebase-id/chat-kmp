@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package id.homebase.api.image

import kotlin.test.assertNotNull

/** iOS's side of [PhotoLibraryContractTest]. */
internal object ThisPhone {
    /** ImageIO reads every gain map: an Ultra HDR JPEG's and an iPhone HEIC's. */
    fun readsGainmapOf(photo: LibraryPhoto): Boolean = photo.hdrStops != null

    /** Whether ImageIO finds the gain map in [jpeg]. */
    fun decoderSeesGainmap(jpeg: ByteArray): Boolean? {
        val source = assertNotNull(ImageIoDecode.open(jpeg))
        try {
            return platform.ImageIO.CGImageSourceCopyAuxiliaryDataInfoAtIndex(source, 0u, platform.ImageIO.kCGImageAuxiliaryDataTypeISOGainMap)
                ?.also { platform.CoreFoundation.CFRelease(it) } != null
        } finally {
            platform.CoreFoundation.CFRelease(source)
        }
    }
}
