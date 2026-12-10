package id.homebase.photobase.gallery

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.files.DriveFileHttpProvider
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.util.truncateToCodePoints
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.photobase.PhotobaseRecord
import id.homebase.photobase.parseRecord
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable

/** [photos] and [cover], the newest of them, count what its gallery shows; [name] is blank for a folder with no record yet. */
data class PhotoAlbum(val id: Uuid, val name: String, val photos: Int = 0, val cover: PhotoGalleryItem? = null)

interface PhotoAlbumList {
    /** In its kind's order, null until read; kept current while collected. */
    val albums: StateFlow<List<PhotoAlbum>?>

    /** Photobase is gone: the albums are read again from scratch. */
    fun forget()
}

/** The albums the user makes. */
interface PhotoAlbumSource : PhotoAlbumList {
    suspend fun create(name: String): Uuid

    suspend fun rename(id: Uuid, name: String)

    /** Takes the album's tag off its photos, then deletes the album; the photos stay where they are. */
    suspend fun delete(id: Uuid)
}

@Serializable
private data class AlbumContent(val name: String)

/** What a record on the Photos drive names, by its unique id; [byName] lists them by name rather than newest made first. */
enum class AlbumKind(val fileType: Int, internal val shown: List<ArchivalStatus>, internal val byName: Boolean) {
    /** One the user makes: the local tag on its photos, in the library and the archive. */
    Album(PhotobaseProtocol.AlbumFileType, PhotoShelf.Library.statuses + PhotoShelf.Archive.statuses, byName = false),

    /** A phone app folder the backup fills: its photos' groupId, set as they're uploaded; it shows those still in it. */
    PhoneFolder(PhotobaseProtocol.PhoneFolderFileType, listOf(PhotoShelf.Library.inPhoneFolder), byName = true),

    /** A chat's moments: the local tag on the copies, named by the chat. */
    Moments(PhotobaseProtocol.MomentsAlbumFileType, PhotoShelf.Library.statuses + PhotoShelf.Archive.statuses, byName = true),
}

class PhotoAlbums(
    private val store: PhotoGalleryStore,
    private val record: PhotobaseRecord,
    private val mover: PhotoMover,
    // Photos tagged on another device may not have synced here yet.
    private val taggedOnServer: suspend (tag: Uuid) -> List<Uuid>,
    changes: Flow<PhotoChange>,
    scope: CoroutineScope,
    private val sync: () -> Unit,
    private val kind: AlbumKind,
) : PhotoAlbumSource {
    private val forgotten = MutableStateFlow(0)
    // Read on the one collector stateIn runs.
    private var readFor = 0

    @OptIn(ExperimentalCoroutinesApi::class)
    override val albums: StateFlow<List<PhotoAlbum>?> = forgotten
        .flatMapLatest {
            val reads = changes
                .filter { it.mayTouch(kind) }
                .map { }
                .onStart { emit(Unit) }
                .conflate()
                .mapNotNull {
                    try {
                        list()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Reading throws while nobody is signed in; the next change reads again.
                        Logger.w(tag = TAG, throwable = e) { "couldn't read the albums" }
                        null
                    }
                }
            // Only a forget blanks the list; coming back to a screen keeps the last one while it reads again.
            if (it == readFor) reads else reads.onStart<List<PhotoAlbum>?> { readFor = it; emit(null) }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    override fun forget() {
        forgotten.value++
    }

    override suspend fun create(name: String): Uuid {
        check(kind == AlbumKind.Album) { "a phone folder's id is its name's, a Moments album's its chat's" }
        val id = Uuid.random()
        write(id, name, create = true)
        return id
    }

    // One deleted elsewhere mustn't come back by a rename.
    override suspend fun rename(id: Uuid, name: String) {
        check(kind == AlbumKind.Album) { "a phone folder is named by its phones, a Moments album by its chat" }
        write(id, name, create = false)
    }

    override suspend fun delete(id: Uuid) {
        check(kind == AlbumKind.Album) { "only the user's own albums are deleted" }
        val tagged = (store.taggedFileIds(id) + taggedOnServer(id)).distinct()
        // A record gone first would leave tags no album names, and nothing to delete again to clear them.
        if (tagged.isNotEmpty() && mover.setTag(id, on = false, tagged).failed > 0) throw IllegalStateException("album $id: tags not all taken off")
        try {
            record.delete(id)
        } finally {
            sync()
        }
    }

    private suspend fun write(id: Uuid, name: String, create: Boolean) {
        val content = albumContent(name)
        try {
            record.write(id, kind.fileType, create) { content }
        } finally {
            sync()
        }
    }

    private suspend fun list(): List<PhotoAlbum> {
        val records = store.albumRecords(kind)
        val named = if (kind.byName) records.mapNotNull { it.album() }.sortedBy { it.name.lowercase() }
        else records.sortedByDescending { it.fileMetadata.created.milliseconds }.mapNotNull { it.album() }
        val covers = store.albumCovers(kind, named.map { it.id })
        // A phone folder's photos may arrive before its record, or without one: they're still somewhere to see.
        val albums = named + (covers.keys - named.mapTo(HashSet()) { it.id }).map { PhotoAlbum(it, name = "") }
        return albums.map { album -> covers[album.id]?.let { album.copy(photos = it.photos, cover = it.cover) } ?: album }
    }

    private fun HomebaseFile.album(): PhotoAlbum? {
        val id = fileMetadata.appData.uniqueId ?: return null
        val content = parseRecord<AlbumContent>(fileMetadata.appData.content, "album $id") ?: return null
        return PhotoAlbum(id, content.name)
    }

    private companion object {
        const val TAG = "PhotoAlbums"
    }
}

private fun PhotoChange.mayTouch(kind: AlbumKind): Boolean = when (this) {
    PhotoChange.RoundFinished -> true
    is PhotoChange.FilesArrived -> files.any {
        it.fileMetadata.appData.fileType == kind.fileType || if (kind == AlbumKind.PhoneFolder) it.fileMetadata.appData.groupId != null else it.mayChangeTags()
    }
}

suspend fun PhotobaseRecord.ensurePhoneFolder(id: Uuid, name: String) {
    if (header(id)?.fileState == FileState.Active) return
    write(id, PhotobaseProtocol.PhoneFolderFileType) { albumContent(name) }
}

/**
 * The Moments album [id] named [name]; a name it has already writes nothing. Without [create], one that isn't there
 * stays gone.
 */
suspend fun PhotobaseRecord.nameMomentsAlbum(id: Uuid, name: String, create: Boolean) {
    val existing = header(id)?.takeIf { it.fileState == FileState.Active }
    if (existing == null && !create) return
    if (existing != null && parseRecord<AlbumContent>(existing.fileMetadata.appData.content, "album $id")?.name == albumName(name)) return
    write(id, PhotobaseProtocol.MomentsAlbumFileType, create) { albumContent(name) }
}

/** The Moments albums the device holds, by id, with their names. */
suspend fun PhotoGalleryStore.momentAlbumNames(): Map<Uuid, String> = albumRecords(AlbumKind.Moments).mapNotNull { file ->
    val id = file.fileMetadata.appData.uniqueId ?: return@mapNotNull null
    parseRecord<AlbumContent>(file.fileMetadata.appData.content, "album $id")?.let { id to it.name }
}.toMap()

private fun albumName(name: String) = name.trim().truncateToCodePoints(MAX_NAME)

private fun albumContent(name: String): String = OdinSystemSerializer.serialize(AlbumContent(albumName(name)))

private const val MAX_NAME = 100

/** Every file on the Photos drive carrying [tag], as the server has them. */
suspend fun DriveQueryProvider.photosTagged(tag: Uuid): List<Uuid> = buildList {
    var cursor: String? = null
    do {
        val page = queryBatch(
            PhotobaseProtocol.DriveAlias,
            QueryBatchRequest(
                queryParams = FileQueryParams(localTagsMatchAtLeastOne = listOf(tag), fileState = listOf(FileState.Active, FileState.Deleted)),
                resultOptionsRequest = QueryBatchResultOptionsRequest(cursorState = cursor, maxRecords = DriveFileHttpProvider.FILE_BATCH),
            ),
            // A tag left on a file the drive key can't open does no harm; failing the delete for it would.
            skipUnreadable = true,
        )
        page.searchResults.mapTo(this) { it.fileId }
        cursor = page.cursorState?.takeIf { page.hasMoreRows && it != cursor }
    } while (cursor != null)
}
