package id.homebase.api.image

/**
 * The photos in `homebase-api/src/testPhotos`, which every platform's tests share: what wrote each, and what it holds.
 * [PhotoLibraryContractTest] runs each through iOS's and Android's own decoders, so each phone is tested on the
 * other's photos.
 */
internal enum class LibraryPhoto(
    val file: String,
    /** Upright, after the photo's orientation. */
    val displayed: ImageSize,
    /** The EXIF orientation, or null when the photo has none: read as 1 or as null, as the platform reads it. */
    val orientation: Int?,
    /** The gain map's headroom in stops, or null for an SDR photo. HDR photos are brighter on top, upright. */
    val hdrStops: Double? = null,
    val hasLocation: Boolean = false,
) {
    /**
     * ImageIO on macOS 27, iPhone-style: 64x48 stored, an Apple gain map with MakerNote tags 33 = 1.01 and 48 = 0.005
     * (headroom 2^2.65), GPS, a capture time and the body serial "SERIAL123".
     */
    HEIC_APPLE_GAINMAP("heic_apple_gainmap.heic", ImageSize(48, 64), 6, hdrStops = 2.65, hasLocation = true),

    /** The same, with an ISO 21496-1 gain map whose metadata is in a `tmap` item. */
    HEIC_ISO_GAINMAP("heic_iso_gainmap.heic", ImageSize(48, 64), 6, hdrStops = 2.0, hasLocation = true),

    /**
     * Android 14's own encoder on a Pixel 5: `Bitmap.compress` of a gradient with a quarter-size `Gainmap`, ratio
     * max 8. As Android writes it, the MPF index is after the tables.
     */
    ANDROID_ULTRA_HDR("android_ultrahdr.jpg", ImageSize(4032, 3024), null, hdrStops = 3.0),

    /** jvmTest's `orientation/Landscape_6.jpg` through macOS `sips`: 450x600 stored, red flowers bottom left upright. */
    LANDSCAPE_6_HEIC("Landscape_6.heic", ImageSize(600, 450), 6),

    /** A 48 MP gradient in a grid of HEVC tiles, as an iPhone's 48 MP photos are. */
    GRADIENT_48MP_HEIC("Gradient_48mp.heic", ImageSize(8064, 6048), null),
    ;

    val bytes: ByteArray get() = TestPhotoFiles.bytes(file)
    val isHeic: Boolean get() = file.endsWith(".heic")
}
