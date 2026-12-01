package id.homebase.core.feed

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PeerCommentsDiskCache
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem

class PeerCommentsDiskCacheTest {

    private class FakeClock(var now: Instant) : Clock {
        override fun now() = now
        operator fun plusAssign(d: Duration) {
            now += d
        }
    }

    // A relaunch opens the directory while the old instance still holds its journal, as a killed process would.
    private val fileSystem = FakeFileSystem().apply {
        allowReadsWhileWriting = true
        allowWritesWhileWriting = true
        allowDeletingOpenFiles = true
        allowMovingOpenFiles = true
    }
    private val clock = FakeClock(Instant.fromEpochMilliseconds(1_800_000_000_000))
    private val directory = "/comments".toPath()

    private var cache = PeerCommentsDiskCache(directory, fileSystem, clock)

    private fun relaunch() {
        cache = PeerCommentsDiskCache(directory, fileSystem, clock)
    }

    private fun comment(postId: Uuid) = HomebaseFile(
        fileId = Uuid.random(),
        driveId = FeedProtocol.PublicChannelDriveAlias,
        fileState = FileState.Active,
        fileSystemType = FileSystemType.Comment,
        keyHeader = KeyHeader.empty(),
        fileMetadata = FileMetadata(
            appData = AppFileMetaData(
                uniqueId = Uuid.random(),
                groupId = postId,
                fileType = FeedProtocol.CommentFileType,
                content = "hello",
            ),
        ),
        serverMetadata = ServerMetadata(),
    )

    private val recentPost get() = clock.now.toEpochMilliseconds() - 1.days.inWholeMilliseconds

    @Test
    fun aWrittenThread_isReadBackAfterARestart() = runTest {
        val postId = Uuid.random()
        val files = listOf(comment(postId))
        cache.write(postId, recentPost, files, cache.generation)
        relaunch()

        assertEquals(files.map { it.fileMetadata.appData.uniqueId }, cache.read(postId)?.map { it.fileMetadata.appData.uniqueId })
    }

    @Test
    fun aThreadNotAccessedFor7Days_isDeletedOnTheNextLaunch() = runTest {
        val stale = Uuid.random()
        val recent = Uuid.random()
        cache.write(stale, recentPost, listOf(comment(stale)), cache.generation)
        clock += 5.days
        cache.write(recent, recentPost, listOf(comment(recent)), cache.generation)

        clock += 3.days
        relaunch()

        assertNull(cache.read(stale))
        assertNotNull(cache.read(recent))
    }

    @Test
    fun aReadCountsAsAccess() = runTest {
        val postId = Uuid.random()
        cache.write(postId, recentPost, listOf(comment(postId)), cache.generation)
        clock += 6.days
        relaunch()
        assertNotNull(cache.read(postId))

        clock += 6.days
        relaunch()

        assertNotNull(cache.read(postId))
    }

    @Test
    fun aPostOlderThan30Days_isNotWritten() = runTest {
        val postId = Uuid.random()
        val oldPost = clock.now.toEpochMilliseconds() - 31.days.inWholeMilliseconds
        cache.write(postId, oldPost, listOf(comment(postId)), cache.generation)

        assertNull(cache.read(postId))
    }

    @Test
    fun clear_removesEveryThread() = runTest {
        val postId = Uuid.random()
        cache.write(postId, recentPost, listOf(comment(postId)), cache.generation)

        cache.clear()
        relaunch()

        assertNull(cache.read(postId))
    }

    @Test
    fun aWriteFromALoadStartedBeforeClear_isDropped() = runTest {
        val postId = Uuid.random()
        val startedUnder = cache.generation

        cache.clear()
        cache.write(postId, recentPost, listOf(comment(postId)), startedUnder)

        assertNull(cache.read(postId))
    }

    @Test
    fun aPostThatCrosses30Days_dropsItsOldCopy() = runTest {
        val postId = Uuid.random()
        val created = clock.now.toEpochMilliseconds()
        cache.write(postId, created, listOf(comment(postId)), cache.generation)

        clock += 31.days
        cache.write(postId, created, listOf(comment(postId)), cache.generation)

        assertNull(cache.read(postId))
    }
}
