package id.homebase.photobase.gallery

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.files.FileVersionTag
import id.homebase.api.client.drives.files.LocalAppMetadata
import id.homebase.api.client.drives.files.PerFileResult
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.upload.UpdateFileByUniqueIdRequest
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.photobase.PhotobaseRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** Through the real local index, as the drive sync writes it. */
class PhotoAlbumsTest {
    private val db = DatabaseManager({ JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY) })
    private val identity = Uuid.random()
    private val store = PhotoGalleryStore(db, { identity })

    private val onServer = mutableMapOf<Uuid, HomebaseFile>()
    private val uploads = mutableListOf<UploadFileRequest>()
    private val updates = mutableListOf<UpdateFileByUniqueIdRequest>()
    private val untagged = mutableListOf<Pair<Uuid, List<Uuid>>>()
    private val deleted = mutableListOf<FileVersionTag>()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private var syncs = 0
    private var refuseTags = false
    private val taggedElsewhere = mutableListOf<Uuid>()

    private val server = object : PhotoMoveServer {
        override suspend fun setArchivalStatus(status: ArchivalStatus, files: List<FileVersionTag>) = error("no moves")

        override suspend fun softDelete(files: List<FileVersionTag>) = error("no photo deletes")

        override suspend fun setLocalTag(tag: Uuid, on: Boolean, fileIds: List<Uuid>): List<PerFileResult> {
            check(!on)
            untagged += tag to fileIds
            return fileIds.map { PerFileResult(it, OdinClientErrorCode.ArgumentError.takeIf { refuseTags }) }
        }

        override suspend fun header(fileId: Uuid): HomebaseFile? = null
    }

    private val albums = albums(AlbumKind.Album)

    private fun albums(kind: AlbumKind) = PhotoAlbums(
        store = store,
        record = PhotobaseRecord({ _, uniqueId -> onServer[uniqueId] }, { uploads += it }, { updates += it }) { fileId, versionTag ->
            deleted += FileVersionTag(fileId, versionTag)
            null
        },
        mover = PhotoMover(server, filesOf = store::filesOf, binned = { emptyList() }, sync = {}),
        taggedOnServer = { taggedElsewhere },
        changes = emptyFlow(),
        scope = scope,
        sync = { syncs++ },
        kind = kind,
    )

    @AfterTest
    fun close() {
        scope.cancel()
        db.close()
    }

    private suspend fun synced(vararg files: HomebaseFile) =
        MainIndexMetaHelpers.HomebaseFileProcessor(db).baseUpsertEntryZapZap(identity, PhotobaseProtocol.DriveAlias, files.toList(), cursor = null)

    private fun record(id: Uuid, content: String, made: Long, fileType: Int = PhotobaseProtocol.AlbumFileType) = galleryTestFile(0).let {
        it.copy(
            fileMetadata = it.fileMetadata.copy(
                created = UnixTimeUtc(made),
                appData = it.fileMetadata.appData.copy(uniqueId = id, fileType = fileType, content = content),
                payloads = emptyList(),
            ),
        )
    }

    private fun photo(capturedAtMs: Long, status: ArchivalStatus, vararg tags: Uuid) =
        galleryTestFile(capturedAtMs).at(status).let { it.copy(fileMetadata = it.fileMetadata.copy(localAppData = LocalAppMetadata(tags = tags.toList()))) }

    @Test
    fun albumsComeNewestMadeFirstCountingAndCoveringTheLibraryAndTheArchiveOnly() = runTest {
        val (trip, empty) = List(2) { Uuid.random() }
        val older = photo(1_000, ArchivalStatus.None, trip)
        val newest = photo(2_000, ArchivalStatus.Archived, trip, PhotobaseProtocol.FavoriteTag)
        synced(
            record(trip, """{"name":"Trip"}""", made = 10),
            record(empty, """{"name":"Empty","fromTheFuture":1}""", made = 20),
            record(Uuid.random(), "not json", made = 30),
            older,
            newest,
            photo(3_000, ArchivalStatus.Removed, trip),
        )

        val shown = albums.albums.filterNotNull().first()

        assertEquals(listOf(PhotoAlbum(empty, "Empty"), PhotoAlbum(trip, "Trip", photos = 2, cover = newest.toGalleryItem())), shown)
    }

    @Test
    fun momentsAlbumsComeByNameWithTheirCopiesFromChatThatTheTimelineLeavesOut() = runTest {
        val (japan, anna, userAlbum) = List(3) { Uuid.random() }
        val copy = photo(2_000, ArchivalStatus(PhotobaseProtocol.FromAppStatus), japan)
        val mine = photo(1_000, ArchivalStatus.None, japan, anna)
        synced(
            record(japan, """{"name":"Summer Holiday Japan 26"}""", made = 10, fileType = PhotobaseProtocol.MomentsAlbumFileType),
            record(anna, """{"name":"Anna"}""", made = 20, fileType = PhotobaseProtocol.MomentsAlbumFileType),
            record(userAlbum, """{"name":"Trip"}""", made = 30),
            copy,
            mine,
        )

        val moments = albums(AlbumKind.Moments)
        val shown = moments.albums.filterNotNull().first()

        assertEquals(listOf(PhotoAlbum(anna, "Anna", photos = 1, cover = mine.toGalleryItem()), PhotoAlbum(japan, "Summer Holiday Japan 26", photos = 2, cover = copy.toGalleryItem())), shown)
        assertEquals(mapOf(japan to "Summer Holiday Japan 26", anna to "Anna"), moments.names())
        assertTrue(PhotoGallery.MomentsAlbum(japan).holds(copy))
        assertTrue(!PhotoGallery.Library.holds(copy), "a copy from chat stays out of the timeline")
        assertEquals(PhotoGallery.MomentsAlbum(japan), PhotoGallery.ofKey(PhotoGallery.MomentsAlbum(japan).key))
        assertFailsWith<IllegalStateException>("its chat's id, not a new one") { moments.create("Mine") }
        assertFailsWith<IllegalStateException>("its chat names it") { moments.delete(japan) }
    }

    @Test
    fun phoneFoldersComeByNameCountingOnlyThePhotosStillInThemAndOneWithNoRecordYetToo() = runTest {
        val (whatsApp, screenshots, album, unnamed) = List(4) { Uuid.random() }
        fun HomebaseFile.inGroup(group: Uuid) = copy(fileMetadata = fileMetadata.copy(appData = fileMetadata.appData.copy(groupId = group)))
        val inFolder = photo(2_000, ArchivalStatus(10)).inGroup(whatsApp)
        synced(
            record(whatsApp, """{"name":"WhatsApp"}""", made = 10, fileType = PhotobaseProtocol.PhoneFolderFileType),
            record(screenshots, """{"name":"screenshots"}""", made = 20, fileType = PhotobaseProtocol.PhoneFolderFileType),
            record(album, """{"name":"Trip"}""", made = 30),
            inFolder,
            photo(1_000, ArchivalStatus.None).inGroup(whatsApp),
            photo(3_000, ArchivalStatus(11)).inGroup(whatsApp),
            photo(4_000, ArchivalStatus(10), whatsApp),
            photo(5_000, ArchivalStatus(10)).inGroup(unnamed),
        )

        val shown = albums(AlbumKind.PhoneFolder).albums.filterNotNull().first()

        assertEquals(
            listOf(screenshots to 0, whatsApp to 1, unnamed to 1),
            shown.map { it.id to it.photos },
            "by name, then a folder whose photos came before its record",
        )
        assertEquals(inFolder.toGalleryItem(), shown[1].cover)
        assertEquals("", shown[2].name)
    }

    @Test
    fun aNewAlbumIsAnOwnerOnlyRecordUnderANewIdNamedAsTyped() = runTest {
        val id = albums.create("  Summer  ")

        val request = uploads.single()
        assertEquals(id, request.metadata.appData.uniqueId)
        assertEquals(PhotobaseProtocol.AlbumFileType, request.metadata.appData.fileType)
        assertEquals(SecurityGroupType.Owner.value, request.metadata.accessControlList?.requiredSecurityGroup)
        val content = request.keyHeader.decrypt(Base64.decode(request.metadata.appData.content!!)).decodeToString()
        assertEquals("""{"name":"Summer"}""", content)
        assertEquals(1, syncs, "the album shows once the sync brings it back")
    }

    @Test
    fun anAlbumDeletedElsewhereIsntMadeAgainByARename() = runTest {
        val id = Uuid.random()
        onServer[id] = record(id, """{"name":"Trip"}""", made = 1).copy(fileState = FileState.Deleted)

        assertFailsWith<IllegalStateException> { albums.rename(id, "Journey") }

        assertTrue(uploads.isEmpty() && updates.isEmpty())
    }

    @Test
    fun deletingTakesTheTagOffEveryPhotoCarryingItThenDeletesTheRecord() = runTest {
        val id = Uuid.random()
        val kept = photo(1_000, ArchivalStatus.None, id)
        val binned = photo(2_000, ArchivalStatus.Removed, id)
        synced(kept, binned, photo(3_000, ArchivalStatus.None))
        val notSyncedHere = Uuid.random()
        taggedElsewhere += listOf(kept.fileId, notSyncedHere)
        val versionTag = Uuid.random()
        onServer[id] = record(id, """{"name":"Trip"}""", made = 1).let { it.copy(fileMetadata = it.fileMetadata.copy(versionTag = versionTag)) }

        albums.delete(id)

        assertEquals(id, untagged.single().first)
        assertEquals(setOf(kept.fileId, binned.fileId, notSyncedHere), untagged.single().second.toSet(), "a binned photo that's restored mustn't come back in it")
        assertEquals(listOf(FileVersionTag(onServer.getValue(id).fileId, versionTag)), deleted)
    }

    @Test
    fun anAlbumWhoseTagDidntComeOffEveryPhotoStaysToBeDeletedAgain() = runTest {
        val id = Uuid.random()
        synced(photo(1_000, ArchivalStatus.None, id))
        onServer[id] = record(id, """{"name":"Trip"}""", made = 1).newVersion()
        refuseTags = true

        assertFailsWith<IllegalStateException> { albums.delete(id) }

        assertEquals(emptyList(), deleted)
    }

}
