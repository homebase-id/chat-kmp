package id.homebase.api.image

import kotlin.math.sqrt
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

internal fun ArgbImage.green(x: Int, y: Int): Int = (pixels[y * width + x] shr 8) and 0xFF

/** The region's average red over its average green. */
internal fun ArgbImage.redness(x: Int, y: Int, w: Int, h: Int): Double {
    assertTrue(x + w <= width && y + h <= height, "Sample region ${w}x$h at ($x,$y) falls outside the ${width}x$height image")
    var red = 0L
    var green = 0L
    for (row in y until y + h) for (col in x until x + w) {
        red += (pixels[row * width + col] shr 16) and 0xFF
        green += green(col, row)
    }
    return red.toDouble() / (green + 1)
}

// Skips the edges, where the filter's window runs off the image.
internal fun middleGreens(bytes: ByteArray): List<Int> {
    val image = assertNotNull(ImageUtils.decodeToArgb(bytes), "Output must decode")
    val row = image.height / 2
    return (image.width / 8 until image.width * 7 / 8).map { image.green(it, row) }
}

internal fun deviation(values: List<Int>): Double {
    val mean = values.average()
    return sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
}
