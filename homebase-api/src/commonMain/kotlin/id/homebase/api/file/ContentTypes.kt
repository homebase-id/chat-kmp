package id.homebase.api.file

import io.github.vinceglb.filekit.name
import io.github.vinceglb.filekit.mimeType
import io.github.vinceglb.filekit.PlatformFile
import co.touchlab.kermit.Logger
import id.homebase.api.lib.image.ImageFormatDetector
import kotlinx.coroutines.CancellationException

// The one place a file's content type is decided (UPLOADS.md section 3.1): from its bytes, the platform's type, or its name.

const val CONTENT_TYPE_JSON = "application/json"
const val CONTENT_TYPE_MARKDOWN = "text/markdown"
const val CONTENT_TYPE_MP4 = "video/mp4"
const val OCTET_STREAM = "application/octet-stream"

fun isUntyped(contentType: String?): Boolean = contentType.isNullOrBlank() || contentType == OCTET_STREAM

/** The type the bytes name ([OCTET_STREAM] when they name none): images, by their signatures. */
fun contentTypeFromBytes(header: ByteArray): String = ImageFormatDetector.detectFormat(header)

/** [contentTypeFromBytes] for the file at [path]; [OCTET_STREAM] when it can't be read. */
suspend fun contentTypeOfFile(path: String, fileOps: FileOperationsProvider): String =
    headerOf(path, fileOps)?.let(::contentTypeFromBytes) ?: OCTET_STREAM

/**
 * A video's container type, for a file a photo library calls a video but gives no type: by the `ftyp` brand of an ISO
 * media file, QuickTime when its first boxes have none. [OCTET_STREAM] for anything else, a HEIF or AVIF image included.
 */
fun videoContentTypeFromBytes(header: ByteArray): String {
    if (ImageFormatDetector.isImageContainer(header)) return OCTET_STREAM
    var at = 0
    while (at + 8 <= header.size) {
        when (header.decodeToString(at + 4, at + 8)) {
            "ftyp" -> {
                if (at + 12 > header.size) return OCTET_STREAM
                val brand = header.decodeToString(at + 8, at + 12)
                return when {
                    brand == "qt  " -> "video/quicktime"
                    brand.startsWith("3gp") -> "video/3gpp"
                    brand.startsWith("3g2") -> "video/3gpp2"
                    else -> CONTENT_TYPE_MP4
                }
            }
            "moov", "mdat" -> return "video/quicktime"
            "wide", "free", "skip", "pnot", "uuid" -> Unit
            else -> return OCTET_STREAM
        }
        val size = ((header[at].toInt() and 0xFF) shl 24) or ((header[at + 1].toInt() and 0xFF) shl 16) or
            ((header[at + 2].toInt() and 0xFF) shl 8) or (header[at + 3].toInt() and 0xFF)
        if (size < 8 || size > header.size - at) return OCTET_STREAM
        at += size
    }
    return OCTET_STREAM
}

/** An audio file's type by its container: MPEG-4 and WAV, the formats the recorders write; [OCTET_STREAM] otherwise. */
fun audioContentTypeFromBytes(header: ByteArray): String = when {
    header.size < 12 -> OCTET_STREAM
    header.decodeToString(4, 8) == "ftyp" -> "audio/mp4"
    header.decodeToString(0, 4) == "RIFF" && header.decodeToString(8, 12) == "WAVE" -> "audio/wav"
    else -> OCTET_STREAM
}

/** [audioContentTypeFromBytes] for the file at [path]; [OCTET_STREAM] when it can't be read. */
suspend fun audioContentTypeOfFile(path: String, fileOps: FileOperationsProvider): String =
    headerOf(path, fileOps)?.let(::audioContentTypeFromBytes) ?: OCTET_STREAM

/** [videoContentTypeFromBytes] for the file at [path]; [OCTET_STREAM] when it can't be read. */
suspend fun videoContentTypeOfFile(path: String, fileOps: FileOperationsProvider): String =
    headerOf(path, fileOps)?.let(::videoContentTypeFromBytes) ?: OCTET_STREAM

private suspend fun headerOf(path: String, fileOps: FileOperationsProvider): ByteArray? = try {
    fileOps.readFileHeaderBytes(path)
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Logger.w(tag = "ContentTypes", throwable = e) { "Couldn't read $path to check its type" }
    null
}

fun detectContentTypeFromExtensionOrHint(nameOrPath: String?): String {
    val ext = nameOrPath?.substringAfterLast('.')?.lowercase()?.takeIf { it.isNotBlank() }
        ?: return OCTET_STREAM
    return commonExtToMime[ext] ?: OCTET_STREAM
}

fun extensionForMimeType(mimeType: String): String? = commonMimeToExt[mimeType]

/** A sender's content type can be anything, so only a plain subtype is used as an extension; "bin" otherwise. */
fun extensionForContentType(contentType: String?): String {
    val type = contentType?.substringBefore(';')?.trim()?.lowercase()
    return type?.let { extensionForMimeType(it) }
        ?: type?.substringAfter('/', "")
            ?.takeIf { it.length in 1..16 && it != "octet-stream" && it.all { c -> c.isLetterOrDigit() || c == '-' } }
        ?: "bin"
}

// For a temp file of edited image bytes: the send path types it by its name.
fun fileSuffixFromBytes(bytes: ByteArray): String = "." + extensionForContentType(contentTypeFromBytes(bytes))

/** The platform's type when it gives one, else the name's. */
fun resolveContentType(fileName: String?, platformMimeType: String? = null): String =
    platformMimeType?.takeUnless(::isUntyped) ?: detectContentTypeFromExtensionOrHint(fileName)

// On the originally picked handle only: a sandbox copy has lost the platform's type and often the extension too.
fun PlatformFile.contentType(): String = resolveContentType(fileName = name, platformMimeType = mimeType()?.toString())

private val commonExtToMime: Map<String, String> = mapOf(
    // Images
    "png" to "image/png",
    "jpg" to "image/jpeg",
    "jpeg" to "image/jpeg",
    "gif" to "image/gif",
    "webp" to "image/webp",
    "svg" to "image/svg+xml",
    "bmp" to "image/bmp",
    "ico" to "image/x-icon",
    "avif" to "image/avif",
    "heic" to "image/heic",
    "heif" to "image/heif",
    "tiff" to "image/tiff",
    "tif" to "image/tiff",

    // Video
    "mp4" to "video/mp4",
    "mov" to "video/quicktime",
    "webm" to "video/webm",
    "avi" to "video/x-msvideo",
    "mkv" to "video/x-matroska",
    "m4v" to "video/x-m4v",
    "3gp" to "video/3gpp",
    "flv" to "video/x-flv",
    "wmv" to "video/x-ms-wmv",
    // "ts" intentionally omitted — ambiguous between TypeScript and MPEG transport stream

    // Audio
    "mp3" to "audio/mpeg",
    "wav" to "audio/wav",
    "ogg" to "audio/ogg",
    "m4a" to "audio/mp4",
    "flac" to "audio/flac",
    "aac" to "audio/aac",
    "opus" to "audio/opus",
    "weba" to "audio/webm",
    "wma" to "audio/x-ms-wma",
    "mid" to "audio/midi",
    "midi" to "audio/midi",
    "aiff" to "audio/aiff",
    "aif" to "audio/aiff",

    // Documents — Office
    "doc" to "application/msword",
    "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "xls" to "application/vnd.ms-excel",
    "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "ppt" to "application/vnd.ms-powerpoint",
    "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "odt" to "application/vnd.oasis.opendocument.text",
    "ods" to "application/vnd.oasis.opendocument.spreadsheet",
    "odp" to "application/vnd.oasis.opendocument.presentation",
    "rtf" to "application/rtf",
    "pages" to "application/x-iwork-pages-sffpages",
    "numbers" to "application/x-iwork-numbers-sffnumbers",
    "key" to "application/x-iwork-keynote-sffkey",

    // Documents — Other
    "pdf" to "application/pdf",
    "epub" to "application/epub+zip",

    // Text / Plain
    "txt" to "text/plain",
    "log" to "text/plain",
    "md" to "text/markdown",
    "markdown" to "text/markdown",
    "cfg" to "text/plain",
    "conf" to "text/plain",
    "ini" to "text/plain",
    "env" to "text/plain",
    "properties" to "text/plain",

    // Text / Markup & Stylesheets
    "html" to "text/html",
    "htm" to "text/html",
    "xml" to "application/xml",
    "xhtml" to "application/xhtml+xml",
    "css" to "text/css",
    "scss" to "text/x-scss",
    "less" to "text/x-less",
    "yaml" to "application/x-yaml",
    "yml" to "application/x-yaml",
    "toml" to "application/toml",

    // Text / Source Code
    "js" to "application/javascript",
    "mjs" to "application/javascript",
    "jsx" to "text/jsx",
    "tsx" to "text/tsx",
    "json" to "application/json",
    "csv" to "text/csv",
    "tsv" to "text/tab-separated-values",
    "sh" to "application/x-sh",
    "bash" to "application/x-sh",
    "zsh" to "application/x-sh",
    "py" to "text/x-python",
    "kt" to "text/x-kotlin",
    "kts" to "text/x-kotlin",
    "java" to "text/x-java-source",
    "swift" to "text/x-swift",
    "c" to "text/x-c",
    "cpp" to "text/x-c++src",
    "h" to "text/x-c",
    "hpp" to "text/x-c++hdr",
    "cs" to "text/x-csharp",
    "go" to "text/x-go",
    "rs" to "text/x-rustsrc",
    "rb" to "text/x-ruby",
    "php" to "application/x-httpd-php",
    "pl" to "text/x-perl",
    "lua" to "text/x-lua",
    "r" to "text/x-r",
    "sql" to "application/sql",
    "graphql" to "application/graphql",
    "proto" to "text/x-protobuf",
    "gradle" to "text/x-groovy",
    "groovy" to "text/x-groovy",
    "dart" to "text/x-dart",

    // Archives
    "zip" to "application/zip",
    "rar" to "application/x-rar-compressed",
    "7z" to "application/x-7z-compressed",
    "tar" to "application/x-tar",
    "gz" to "application/gzip",
    "tgz" to "application/gzip",
    "bz2" to "application/x-bzip2",
    "xz" to "application/x-xz",
    "zst" to "application/zstd",
    "dmg" to "application/x-apple-diskimage",
    "iso" to "application/x-iso9660-image",

    // Executables / Packages
    "apk" to "application/vnd.android.package-archive",
    "ipa" to "application/x-itunes-ipa",
    "exe" to "application/x-msdownload",
    "msi" to "application/x-msi",
    "deb" to "application/x-debian-package",
    "rpm" to "application/x-rpm",
    "jar" to "application/java-archive",
    "war" to "application/java-archive",
    "wasm" to "application/wasm",

    // Fonts
    "ttf" to "font/ttf",
    "otf" to "font/otf",
    "woff" to "font/woff",
    "woff2" to "font/woff2",

    // Data / Database
    "sqlite" to "application/x-sqlite3",
    "db" to "application/x-sqlite3",
    "plist" to "application/x-plist",

    // Other
    // An armored OpenPGP key or message. Without this the saved mail key file goes out as
    // octet-stream, and the apps that import keys do not offer to open it.
    "asc" to "application/pgp-keys",
    "ics" to "text/calendar",
    "vcf" to "text/vcard",
    "eml" to "message/rfc822",
    "msg" to "application/vnd.ms-outlook",
)

/** Reverse map: MIME type → preferred file extension (without dot). */
private val commonMimeToExt: Map<String, String> by lazy {
    val reverse = mutableMapOf<String, String>()
    // Build reverse, preferring shorter/canonical extensions when duplicates exist
    val preferred = setOf(
        "jpg", "htm", "js", "kt", "ts", "c", "h", "mid", "aif", "tif",
        "mp4", "mp3", "wav", "ogg", "pdf", "zip", "txt", "html", "json",
        "csv", "xml", "yaml", "sh", "py", "java", "swift", "go", "rs",
        "rb", "css", "sql", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "apk", "gz", "rar", "7z",
    )
    for ((ext, mime) in commonExtToMime) {
        if (!reverse.containsKey(mime) || ext in preferred) {
            reverse[mime] = ext
        }
    }
    reverse
}
