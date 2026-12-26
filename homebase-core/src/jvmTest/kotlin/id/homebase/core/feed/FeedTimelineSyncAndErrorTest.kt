package id.homebase.core.feed

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import id.homebase.api.client.FailureKind
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.api.client.contacts.ContactsProvider
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.FirstSync
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.api.youauth.AppSession
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.core.TestMiniAppSignIn
import id.homebase.core.config.FEED_APP
import id.homebase.core.config.FEED_MINI_APP
import id.homebase.core.config.feedLabeledDrive
import id.homebase.core.contacts.ConnectionCacheRepository
import id.homebase.core.contacts.ConnectionService
import id.homebase.core.contacts.ContactService
import id.homebase.core.feed.services.ChannelDefinitionService
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.FeedTimelineService
import id.homebase.core.feed.services.PostContent
import id.homebase.core.feed.services.PostType
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.ui.screens.feed.FeedTimelineViewModel
import id.homebase.core.ui.screens.privatedrive.AppSetUp
import id.homebase.core.unwired
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlinx.coroutines.test.setMain

// Runs against the REAL in-memory index so the QueryBatch cursors are the real ones — the paging behaviour
// under test is entirely about those.
class FeedTimelineSyncAndErrorTest {

    private val feedDrive = feedLabeledDrive.drive.alias
    private val channelDrive = SystemDriveConstants.publicPostChannelDrive.alias

    /** Mirrors the service's private `PageSize`. */
    private val pageSize = 30

    private val feedCount = 70
    private val channelCount = 5
    private val firstPageSize = pageSize + channelCount


    @Test
    fun stoppedSyncAfterPagingKeepsThePagedPostsAndMergesNewOnesAtTheHead() =
        feedTest { env, service ->
            env.seedBothDrives()
            service.start()
            advanceUntilIdle()
            service.timeline.first { it.isNotEmpty() }
            service.loadMore()
            val paged = service.timeline.value.size
            assertEquals(firstPageSize + pageSize, paged)

            // A bulk sync landed a post that no live push announced.
            env.seed(feedDrive, postFile(Uuid.random(), feedDrive, "synced", createdMs = 9_000_000))
            env.eventBus.emit(stopped(feedDrive, totalCount = 1))
            advanceUntilIdle()

            assertEquals(paged + 1, service.timeline.value.size, "paged posts were not discarded")
            assertEquals("synced", service.timeline.value.first().caption)
            assertFalse(service.endReached.value, "the paging cursor was left where it was")
        }

    @Test
    fun stoppedSyncTopUpWalksDownUntilItOverlapsWhatIsAlreadyLoaded() = feedTest { env, service ->
        env.seedBothDrives()
        service.start()
        advanceUntilIdle()
        service.timeline.first { it.isNotEmpty() }
        service.loadMore()
        val paged = service.timeline.value.size

        // More new posts than one page holds: a single-page top-up would leave a hole between the
        // newest 30 and the pages the user already scrolled through.
        val arrived = pageSize + 10
        env.seedPosts(feedDrive, arrived, baseMs = 9_000_000)
        env.eventBus.emit(stopped(feedDrive, totalCount = arrived))
        advanceUntilIdle()

        assertEquals(paged + arrived, service.timeline.value.size, "no gap below the new posts")
        val createdMs = service.timeline.value.map { it.createdMs }
        assertEquals(createdMs.sortedDescending(), createdMs, "still newest-first after the merge")
    }

    @Test
    fun stoppedSyncBeforeAnyPagingRebuildsTheCursorsSoTheFeedStaysPageable() =
        feedTest { env, service ->
            // Cold-load an empty index: every cursor is recorded as depleted.
            service.start()
            advanceUntilIdle()
            assertTrue(service.endReached.value)

            // The first sync fills the index. Merging alone would leave those depleted cursors in
            // place and the drive unpageable, so this case must still cold-load.
            env.seedBothDrives()
            env.eventBus.emit(stopped(feedDrive, totalCount = feedCount))
            advanceUntilIdle()
            service.timeline.first { it.isNotEmpty() }

            assertEquals(firstPageSize, service.timeline.value.size)
            assertFalse(service.endReached.value, "cursors were rebuilt against the filled index")

            service.loadMore()
            assertEquals(firstPageSize + pageSize, service.timeline.value.size)
        }


    @Test
    fun failedColdLoadIsReportedOnLoadErrorAndClearsWhenRetrySucceeds() = runTest {
        lateinit var driver: FailableReadDriver
        val env = FeedTestEnv(this, wrapDriver = { FailableReadDriver(it).also { d -> driver = d } })
        try {
            env.login()
            val service = newService(env)
            env.seedPosts(feedDrive, 3, baseMs = 1_000_000)

            service.refresh()
            assertEquals(3, service.timeline.value.size)
            assertNull(service.loadError.value, "a load that worked reports no error")

            driver.failReads = true
            service.refresh()

            assertNotNull(
                service.loadError.value,
                "a failed read must be distinguishable from an empty feed",
            )
            assertEquals(3, service.timeline.value.size, "the failure did not wipe the timeline")

            driver.failReads = false
            service.refresh()

            assertNull(service.loadError.value, "retry cleared the error")
            assertEquals(3, service.timeline.value.size)
        } finally {
            env.close()
        }
    }

    // A feed push names the post by globalTransitId (new post, comment) or our own post's fileId (reaction).
    @Test
    fun findStoredPostResolvesNotificationIdsPastTheLoadedPages() = feedTest { env, service ->
        env.seedBothDrives()
        val gtid = Uuid.random()
        val followed = feedReference(gtid, "old followed", createdMs = 1)
        val ownId = Uuid.random()
        val own = postFile(ownId, channelDrive, "old own", createdMs = 2)
        env.seed(feedDrive, followed)
        env.seed(channelDrive, own)
        service.start()
        advanceUntilIdle()
        service.timeline.first { it.isNotEmpty() }
        assertTrue(service.timeline.value.none { it.id == gtid }, "the followed post sits past the first page")

        assertEquals("old followed", service.findStoredPost(gtid)?.caption)
        assertEquals(ownId, service.findStoredPost(own.fileId)?.id)
        assertEquals(ownId, service.findStoredPost(ownId)?.id)
        assertNull(service.findStoredPost(Uuid.random()))
    }

    // The push is tapped before the feed drive has synced the post: the kicked sync lands it, then the lookup hits.
    @Test
    fun syncUntilStoredKicksTheSourceDrivesAndFindsThePostOnceItLands() = feedTest { env, service ->
        val gtid = Uuid.random()
        assertNull(service.findStoredPost(gtid))
        val kicked = mutableListOf<Uuid>()

        val found = service.syncUntilStored(gtid, 10.seconds) { drive ->
            kicked += drive
            if (drive == feedDrive) {
                backgroundScope.launch {
                    env.seed(feedDrive, feedReference(gtid, "just synced", createdMs = 9_000_000))
                    env.eventBus.emit(stopped(feedDrive, totalCount = 1))
                }
            }
        }

        assertEquals("just synced", found?.caption)
        assertEquals(setOf(feedDrive, channelDrive), kicked.toSet())
    }

    @Test
    fun syncUntilStoredGivesUpWhenThePostNeverLands() = feedTest { env, service ->
        val found = service.syncUntilStored(Uuid.random(), 10.seconds) { drive ->
            backgroundScope.launch { env.eventBus.emit(stopped(drive, totalCount = 0)) }
        }
        assertNull(found)
    }

    @Test
    fun successfulButEmptyColdLoadReportsNoError() = feedTest { _, service ->
        service.refresh()

        assertNull(service.loadError.value)
        assertEquals(emptyList(), service.timeline.value)
    }


    private fun stopped(driveId: Uuid, totalCount: Int) = BackendEvent.DriveEvent.Stopped(
        driveId = driveId,
        totalCount = totalCount,
        result = BackendEvent.DriveResult.Completed,
    )

    @Test
    fun aRefreshReturnsWithThePostsInPlaceThoughASyncAsksForThemAtTheSameTime() = feedTest { env, service ->
        service.start()
        advanceUntilIdle()
        env.seedBothDrives()

        val postsAfterRefresh = async(UnconfinedTestDispatcher(testScheduler)) {
            service.refresh()
            service.timeline.value.size
        }
        env.eventBus.emit(stopped(feedDrive, totalCount = feedCount))
        advanceUntilIdle()

        assertEquals(firstPageSize, postsAfterRefresh.await())
    }

    @Test
    fun scrollingWhileTheFirstSyncRunsLeavesNoPostOutOfReach() = feedTest { env, service ->
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            // Here before the sync, which then writes older ones: a page read now would end the feed above them.
            env.seedPosts(feedDrive, pageSize + 10, baseMs = 9_000_000)
            val sync = MutableStateFlow<FirstSync>(FirstSync.Running)
            val feed = feedViewModel(env, service, sync)
            service.timeline.first { it.isNotEmpty() }
            for (state in listOf(FirstSync.Running, FirstSync.Failed(FailureKind.Network))) {
                sync.value = state
                feed.gate.firstSync.first { it == state }
                feed.loadMore()
                advanceUntilIdle()
            }

            env.seedBothDrives()
            sync.value = FirstSync.Ended
            feed.gate.firstSync.first { it == FirstSync.Ended }
            // Asked for during the sync, at the end of the list: nothing asks again until the list moves.
            assertEquals(firstPageSize + pageSize, service.timeline.first { it.size > firstPageSize }.size)

            while (!service.endReached.value) {
                val shown = service.timeline.value.size
                feed.uiState.first { !it.isLoadingMore }
                feed.loadMore()
                service.timeline.first { it.size > shown }
            }
            assertEquals(pageSize + 10 + feedCount + channelCount, service.timeline.value.size)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun TestScope.feedViewModel(env: FeedTestEnv, service: FeedTimelineService, firstSync: MutableStateFlow<FirstSync>): FeedTimelineViewModel {
        val http = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) })
        val connections = ConnectionService(
            ConnectionNetworkProvider(http, env.credentialsManager), env.eventBus, backgroundScope,
            ConnectionCacheRepository(env.databaseManager, env.credentialsManager), appOf = { null }, isOnline = { true },
        )
        val contacts = ContactRepository(
            ContactsProvider(http, env.credentialsManager) { _, _ -> null }, { _, _, _ -> null }, env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope,
        )
        return FeedTimelineViewModel(
            service, unwired(), ChannelDefinitionService(env.databaseManager, env.credentialsManager, env.eventBus, backgroundScope),
            ContactService(contacts, connections, backgroundScope), env.credentialsManager, unwired(), unwired(), unwired(),
            AppSetUp(FEED_MINI_APP, AppSession(FEED_APP), unwired<PrivateDriveOptIn>(), backgroundScope),
            MiniAppGate(unwired(), TestMiniAppSignIn(), backgroundScope, driveSync = firstSync, driveSyncNow = firstSync.value, read = { service.refresh() }),
        )
    }

    private fun TestScope.newService(env: FeedTestEnv) = FeedTimelineService(
        databaseManager = env.databaseManager,
        credentialsManager = env.credentialsManager,
        eventBus = env.eventBus,
        // Unconfined so start()'s EventBus collector subscribes eagerly — on a StandardTestDispatcher
        // it stays unsubscribed and emitted events are dropped (as in FeedTimelinePaginationTest).
        scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
    )

    private fun feedTest(body: suspend TestScope.(FeedTestEnv, FeedTimelineService) -> Unit) =
        runTest {
            val env = FeedTestEnv(this)
            try {
                env.login()
                body(env, newService(env))
            } finally {
                env.close()
            }
        }

    private suspend fun FeedTestEnv.seedBothDrives() {
        seedPosts(feedDrive, feedCount, baseMs = 2_000_000)
        seedPosts(channelDrive, channelCount, baseMs = 1_000_000)
    }

    private suspend fun FeedTestEnv.seedPosts(driveId: Uuid, count: Int, baseMs: Long) {
        repeat(count) { i ->
            val id = Uuid.random()
            seed(driveId, postFile(id, driveId, "post $i", createdMs = baseMs + i))
        }
    }

    private suspend fun FeedTestEnv.seed(driveId: Uuid, file: HomebaseFile) {
        val identityId = credentialsManager.getActiveCredentials()!!.getIdentityId()
        val record = MainIndexMetaHelpers.HomebaseFileProcessor(databaseManager)
            .convertFileHeaderToDriveMainIndexRecord(identityId, driveId, file)
        MainIndexMetaHelpers.upsertDriveMainIndex(databaseManager, record)
    }

    // A followed identity's post lands on the feed drive with a globalTransitId and no uniqueId.
    private fun feedReference(gtid: Uuid, caption: String, createdMs: Long): HomebaseFile {
        val base = postFile(gtid, feedDrive, caption, createdMs)
        return base.copy(
            fileMetadata = base.fileMetadata.copy(
                globalTransitId = gtid,
                appData = base.fileMetadata.appData.copy(uniqueId = null),
            ),
        )
    }

    private fun postFile(
        uniqueId: Uuid,
        driveId: Uuid,
        caption: String,
        createdMs: Long,
    ): HomebaseFile {
        val content = OdinSystemSerializer.serialize(
            PostContent(
                version = FeedProtocol.PostVersion,
                id = uniqueId.toString(),
                channelId = channelDrive.toString(),
                type = PostType.Tweet,
                caption = caption,
                slug = caption,
            )
        )
        return HomebaseFile(
            fileId = Uuid.random(),
            driveId = driveId,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
            fileMetadata = FileMetadata(
                created = UnixTimeUtc(createdMs),
                updated = UnixTimeUtc(createdMs),
                appData = AppFileMetaData(
                    uniqueId = uniqueId,
                    fileType = FeedProtocol.PostFileType,
                    userDate = createdMs,
                    content = content,
                ),
            ),
            serverMetadata = ServerMetadata(),
        )
    }
}

// Passes through to the real in-memory driver until [failReads] is flipped, after which every read throws.
private class FailableReadDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
    var failReads = false

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ): QueryResult<R> =
        if (failReads) {
            throw IllegalStateException("index read refused")
        } else {
            delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }
}
