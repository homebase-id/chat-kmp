package id.homebase.api.file

import io.ktor.http.decodeURLPart

/**
 * The file [path] names: itself, or a `file://` URL's path with its %-escapes decoded. Everything after the scheme
 * is the path, `#` and `?` included, and a URL whose escapes don't decode is taken as written.
 */
fun plainFilePath(path: String): String {
    if (!path.startsWith("file://")) return path
    val rest = path.removePrefix("file://").let { if (it.startsWith("localhost/")) it.removePrefix("localhost") else it }
    return runCatching { rest.decodeURLPart() }.getOrDefault(rest)
}
