package id.homebase.api.file

import io.ktor.http.decodeURLPart

/**
 * The file [path] names: itself, or a `file:` URL's path (`file:/p`, `file:///p`, `file://host/p`) with its
 * %-escapes decoded. Everything after the host is the path, `#` and `?` included, and a URL whose escapes don't
 * decode to UTF-8 is taken as written.
 */
fun plainFilePath(path: String): String {
    if (!path.startsWith("file:/")) return path
    val afterScheme = path.removePrefix("file:")
    val rest = if (afterScheme.startsWith("//")) afterScheme.drop(2).let { it.substring(it.indexOf('/').coerceAtLeast(0)) } else afterScheme
    val decoded = runCatching { rest.decodeURLPart() }.getOrNull()
    return if (decoded == null || (REPLACEMENT in decoded && REPLACEMENT !in rest)) rest else decoded
}

private const val REPLACEMENT = '�'
