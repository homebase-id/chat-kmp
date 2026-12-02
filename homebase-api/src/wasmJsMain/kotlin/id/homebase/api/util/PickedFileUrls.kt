package id.homebase.api.util

// A picked file's blob: URL, remembered with its File so a range read can slice the File itself: fetching the URL
// may copy the whole file into memory in some engines, and File.slice reads only the bytes asked for.
private val pickedFiles = mutableMapOf<String, JsAny>()

fun pickedFileUrl(file: JsAny): String = objectUrl(file).also { pickedFiles[it] = file }

fun revokePickedFileUrl(url: String) {
    pickedFiles.remove(url)
    revokeObjectUrl(url)
}

internal fun pickedFile(url: String): JsAny? = pickedFiles[url]

private fun objectUrl(file: JsAny): String = js("URL.createObjectURL(file)")

private fun revokeObjectUrl(url: String): Unit = js("{ URL.revokeObjectURL(url); }")
