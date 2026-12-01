package id.homebase.photobase.backup

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import co.touchlab.kermit.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * MediaStore generations on API 30+, full listing below that. An asset id is `volume/kind/rowId`.
 * Checkpoint: one entry per volume, `version|highest generation seen`, and the volumes mounted at the time.
 */
class AndroidDeviceChangeSource(private val context: Context) : DeviceChangeSource {
    private val resolver: ContentResolver get() = context.contentResolver

    private enum class Kind(val tag: String, val mediaType: BackupMediaType) {
        Images("images", BackupMediaType.Image),
        Video("video", BackupMediaType.Video),
    }

    override suspend fun changes(checkpoint: Map<String, String>, albumIds: Set<String>, wantListing: Boolean): DeviceChanges =
        withContext(Dispatchers.IO) {
            val assets = mutableListOf<DeviceAsset>()
            val next = mutableMapOf<String, String>()
            var isFull = false
            val volumes = volumes()
            val unanswered = mutableSetOf<String>()
            // A checkpoint saved before this record existed had every stored volume mounted.
            val wereMounted = checkpoint[MOUNTED_KEY]?.split(SEPARATOR) ?: checkpoint.keys
            for (volume in volumes) {
                val version = versionOf(volume)
                val stored = checkpoint[volume]?.takeIf { volume in wereMounted }?.split(SEPARATOR)
                val sinceGeneration = stored?.takeIf { it.size == 2 && it[0] == version && version != null }?.get(1)?.toLongOrNull()
                if (sinceGeneration == null) isFull = true
                var highest = sinceGeneration ?: 0L
                for (kind in Kind.entries) {
                    query(volume, kind, albumIds, sinceGeneration, unanswered) { asset, added, modified ->
                        highest = maxOf(highest, added, modified)
                        assets += asset
                    }
                }
                if (version != null) next[volume] = "$version$SEPARATOR$highest"
            }
            val listing = if (wantListing || isFull) listing(volumes, albumIds, unanswered) else null
            next[MOUNTED_KEY] = (volumes - unanswered).joinToString(SEPARATOR)
            DeviceChanges(assets, emptyList(), next, listing)
        }

    override suspend fun export(assetId: String, mediaType: BackupMediaType): ExportedAsset = withContext(Dispatchers.IO) {
        val parts = assetId.split("/")
        val kind = Kind.entries.firstOrNull { it.tag == parts.getOrNull(1) }
            ?: throw AssetPermanentlyUnavailableException("unknown asset id $assetId")
        val rowId = parts[2].toLong()
        val base = contentUri(parts[0], kind)
        val uri = ContentUris.withAppendedId(base, rowId)
        val withFavorites = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val projection = listOfNotNull(
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            if (withFavorites) MediaStore.MediaColumns.IS_FAVORITE else null,
        ).toTypedArray()
        resolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val folder = cursor.getString(2)?.takeIf { it.isNotBlank() }
            val facts = LibraryFacts(
                folder = folder,
                kinds = if (kind == Kind.Images && folder == SCREENSHOTS_FOLDER) setOf(PhotoKinds.SCREENSHOT) else emptySet(),
                favorite = if (withFavorites) cursor.getInt(3) == 1 else null,
            )
            val primary = ExportedPart(ExportedPartRole.Primary, originalUri(uri).toString(), cursor.getString(0).orEmpty(), isTemporary = false)
            ExportedAsset(listOf(primary), cursor.getString(1).orEmpty(), facts = facts)
        } ?: throw AssetPermanentlyUnavailableException("asset gone")
    }

    override suspend fun albums(): List<DeviceAlbum> = withContext(Dispatchers.IO) {
        val found = linkedMapOf<String, String>()
        val projection = arrayOf(MediaStore.MediaColumns.BUCKET_ID, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
        // The camera roll's own folders are chosen as Camera, not one by one.
        val (camera, cameraArg) = cameraSelection()
        // A row with no folder path isn't in the camera roll, so it is listed (NOT of NULL would drop it).
        val selection = notPending("NOT IFNULL($camera, 0)")
        for (volume in volumes()) {
            for (kind in Kind.entries) {
                resolver.query(contentUri(volume, kind), projection, selection, arrayOf(cameraArg), null)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0) ?: continue
                        found.getOrPut(id) { cursor.getString(1).orEmpty() }
                    }
                }
            }
        }
        found.map { (id, name) -> DeviceAlbum(id, name) }
    }

    private fun volumes(): Set<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.getExternalVolumeNames(context) else setOf(MediaStore.VOLUME_EXTERNAL)

    private fun versionOf(volume: String): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) MediaStore.getVersion(context, volume) else null

    private fun contentUri(volume: String, kind: Kind): Uri = when (kind) {
        Kind.Images -> MediaStore.Images.Media.getContentUri(volume)
        Kind.Video -> MediaStore.Video.Media.getContentUri(volume)
    }

    // Without this Android redacts GPS from the EXIF; it needs ACCESS_MEDIA_LOCATION, and refuses without it.
    private fun originalUri(uri: Uri): Uri {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
        return if (granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.setRequireOriginal(uri) else uri
    }

    private fun scopeSelection(albumIds: Set<String>): Pair<String, List<String>> {
        val scope = AlbumScope.of(albumIds)
        if (scope.all) return "1" to emptyList()
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (scope.camera) {
            val (clause, arg) = cameraSelection()
            clauses += clause
            args += arg
        }
        if (scope.albumIds.isNotEmpty()) {
            clauses += "${MediaStore.MediaColumns.BUCKET_ID} IN (${scope.albumIds.joinToString(",") { "?" }})"
            args += scope.albumIds
        }
        return clauses.joinToString(" OR ", prefix = "(", postfix = ")") to args
    }

    private fun cameraSelection(): Pair<String, String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" to "$CAMERA_PATH%"
        } else {
            "${MediaStore.MediaColumns.BUCKET_DISPLAY_NAME} = ?" to CAMERA_BUCKET
        }

    // IS_PENDING arrived in API 29; Android 9 rejects the column and has no pending state to filter on.
    private fun notPending(selection: String): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "$selection AND ${MediaStore.MediaColumns.IS_PENDING} = 0" else selection

    private fun query(
        volume: String,
        kind: Kind,
        albumIds: Set<String>,
        sinceGeneration: Long?,
        unanswered: MutableSet<String>,
        onRow: (asset: DeviceAsset, generationAdded: Long, generationModified: Long) -> Unit,
    ) {
        val withGenerations = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DATE_ADDED)
            add(MediaStore.MediaColumns.DATE_MODIFIED)
            add(MediaStore.MediaColumns.DATE_TAKEN)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.BUCKET_ID)
            if (withGenerations) {
                add(MediaStore.MediaColumns.GENERATION_ADDED)
                add(MediaStore.MediaColumns.GENERATION_MODIFIED)
            }
        }.toTypedArray()
        val (scope, scopeArgs) = scopeSelection(albumIds)
        var selection = notPending(scope)
        var args = scopeArgs
        if (sinceGeneration != null && withGenerations) {
            selection += " AND (${MediaStore.MediaColumns.GENERATION_MODIFIED} > ? OR ${MediaStore.MediaColumns.GENERATION_ADDED} > ?)"
            args = args + sinceGeneration.toString() + sinceGeneration.toString()
        }
        answered(volume, unanswered) { resolver.query(contentUri(volume, kind), projection, selection, args.toTypedArray(), null) }?.use { cursor ->
            while (cursor.moveToNext()) {
                val rowId = cursor.getLong(0)
                val addedSeconds = cursor.getLong(1)
                val modifiedSeconds = cursor.getLong(2)
                val takenMs = cursor.getLong(3)
                val asset = DeviceAsset(
                    id = "$volume/${kind.tag}/$rowId",
                    mediaType = kind.mediaType,
                    createdAtMs = if (takenMs > 0) takenMs else addedSeconds * 1000,
                    modifiedAtMs = modifiedSeconds * 1000,
                    sizeBytes = cursor.getLong(4),
                    albumIds = listOfNotNull(cursor.getString(5)),
                )
                onRow(asset, if (withGenerations) cursor.getLong(6) else 0, if (withGenerations) cursor.getLong(7) else 0)
            }
        }
    }

    private fun listing(volumes: Set<String>, albumIds: Set<String>, unanswered: MutableSet<String>): DeviceListing {
        val onDevice = ids(volumes, setOf(AlbumScope.ALL), unanswered)
        val inChoice = if (AlbumScope.of(albumIds).coversAll(cameraCoversAllAlbums)) onDevice else ids(volumes, albumIds, unanswered)
        unanswered += volumes - volumes()
        val read = volumes - unanswered
        return DeviceListing(onDevice, inChoice) { id ->
            val volume = id.substringBefore('/')
            // Android 9's single volume name, which 10+ replaces: those ids are relisted under the new names.
            volume in read || (volume == MediaStore.VOLUME_EXTERNAL && volume !in volumes)
        }
    }

    private fun ids(volumes: Set<String>, albumIds: Set<String>, unanswered: MutableSet<String>): Set<String> {
        val ids = mutableSetOf<String>()
        val (scope, args) = scopeSelection(albumIds)
        val queryArgs = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, notPending(scope))
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args.toTypedArray())
        }
        for (volume in volumes) {
            for (kind in Kind.entries) {
                answered(volume, unanswered) { resolver.query(contentUri(volume, kind), arrayOf(MediaStore.MediaColumns._ID), queryArgs, null) }?.use { cursor ->
                    while (cursor.moveToNext()) ids += "$volume/${kind.tag}/${cursor.getLong(0)}"
                }
            }
        }
        return ids
    }

    // MediaProvider throws for a volume ejected after volumes() named it.
    private fun answered(volume: String, unanswered: MutableSet<String>, query: () -> Cursor?): Cursor? {
        val cursor = try {
            query()
        } catch (e: IllegalArgumentException) {
            Logger.w(tag = TAG, throwable = e) { "volume $volume didn't answer" }
            null
        }
        if (cursor == null) unanswered += volume
        return cursor
    }

    private companion object {
        const val SEPARATOR = "|"
        const val MOUNTED_KEY = "mounted"
        const val TAG = "AndroidDeviceChangeSource"
        const val CAMERA_BUCKET = "Camera"
        const val CAMERA_PATH = "DCIM/"
        // Environment.DIRECTORY_SCREENSHOTS, which needs API 29.
        const val SCREENSHOTS_FOLDER = "Screenshots"
    }
}
