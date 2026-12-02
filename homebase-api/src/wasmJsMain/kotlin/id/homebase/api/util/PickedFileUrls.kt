package id.homebase.api.util

// A picked file's blob: URL, remembered with its File so a range read can slice the File itself: fetching the URL
// may copy the whole file into memory in some engines, and File.slice reads only the bytes asked for.

fun pickedFileUrl(file: JsAny): String =
    js("(function () { var u = URL.createObjectURL(file); (globalThis.__odinPickedFiles = globalThis.__odinPickedFiles || new Map()).set(u, file); return u; })()")

fun revokePickedFileUrl(url: String): Unit =
    js("{ URL.revokeObjectURL(url); if (globalThis.__odinPickedFiles) globalThis.__odinPickedFiles.delete(url); }")

internal fun pickedFile(url: String): JsAny? = js("(globalThis.__odinPickedFiles && globalThis.__odinPickedFiles.get(url)) || null")
