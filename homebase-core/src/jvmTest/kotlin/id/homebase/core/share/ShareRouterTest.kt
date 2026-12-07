package id.homebase.core.share

import id.homebase.core.clipboard.platformFileFromPath
import io.github.vinceglb.filekit.name
import id.homebase.core.di.allModules
import id.homebase.core.moments.services.MomentCreateFlowState
import id.homebase.core.notifications.AppNavigator
import id.homebase.core.notifications.NotificationNavigationEvent
import id.homebase.core.notifications.NotificationNavigationEvent.OpenConversation.Source
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.ui.screens.filesync.FilesyncShareFlowState
import id.homebase.core.ui.screens.webdrop.WebDropShareFlowState
import id.homebase.core.session.get
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.dsl.koinApplication
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ShareRouterTest {

    private class ChannelNavigator : AppNavigator {
        val events = Channel<NotificationNavigationEvent>(Channel.BUFFERED)
        override fun navigateToConversation(conversationId: String, source: Source) {
            events.trySend(NotificationNavigationEvent.OpenConversation(conversationId, source))
        }
        override fun navigateToMomentCompose() {
            events.trySend(NotificationNavigationEvent.OpenMomentCompose)
        }
        override fun navigateToWebDropCompose() {
            events.trySend(NotificationNavigationEvent.OpenWebDropCompose)
        }
        override fun navigateToFilesyncShare() {
            events.trySend(NotificationNavigationEvent.OpenFilesyncShare)
        }
        override fun navigateToSharePicker() {
            events.trySend(NotificationNavigationEvent.OpenSharePicker)
        }
    }

    private val navigator = ChannelNavigator()
    private val storage = ShareCacheStorage()
    private val processor = ShareContentProcessor(storage)
    private val koin = koinApplication(createEagerInstances = false) { modules(allModules) }.koin
    private val session = IdentitySessionScope(koin)
    private val webDropFlow = WebDropShareFlowState()
    private val filesyncFlow = FilesyncShareFlowState()
    private val router = ShareRouter(navigator, processor, webDropFlow, filesyncFlow, session, CoroutineScope(Dispatchers.Unconfined))

    @BeforeTest
    fun setUp() = storage.clearSharedContent()

    @AfterTest
    fun tearDown() {
        storage.clearSharedContent()
        koin.close()
    }

    private suspend fun next() = navigator.events.receiveAsFlow().first()
    private suspend fun nothingMore() = withTimeoutOrNull(100) { navigator.events.receive() }

    @Test
    fun chatWithConversationsOpensTheFirst() = runBlocking<Unit> {
        router.route(ShareDestination.Chat, listOf("a", "b"))
        assertEquals(NotificationNavigationEvent.OpenConversation("a", Source.ShareIntent), next())
        assertNull(nothingMore())
    }

    @Test
    fun chatWithoutConversationsOpensThePicker() = runBlocking<Unit> {
        router.route(ShareDestination.Chat)
        assertEquals(NotificationNavigationEvent.OpenSharePicker, next())
    }

    @Test
    fun everyRoutedAppOpensItsOwnFlow() = runBlocking<Unit> {
        processor.writeContent(SharedContentDescriptor(contentType = SharedContentType.FILE, fileNames = listOf("s1/0/a.pdf")))
        routedShareDestinations.forEach { destination ->
            router.route(destination)
            assertNotEquals(NotificationNavigationEvent.OpenSharePicker, next(), "$destination")
        }
    }

    @Test
    fun androidShareToLinkNamesTheAppTheShareWasStagedFor() {
        ShareDestination.entries.forEach {
            assertEquals(
                IncomingLink.ShareTo(it),
                IncomingLinks.parse("homebase-fchat://share-to/${it.name.lowercase()}"),
            )
        }
        assertNull(IncomingLinks.parse("homebase-fchat://share-to/nowhere"))
        assertNull(IncomingLinks.parse("homebase-fchat://share-to"))
    }

    @Test
    fun missingDestinationOpensThePicker() = runBlocking<Unit> {
        router.route(null)
        assertEquals(NotificationNavigationEvent.OpenSharePicker, next())
        assertNull(nothingMore())
    }

    @Test
    fun momentsSeedsTheDraftAndOpensTheComposer() = runBlocking<Unit> {
        session.open("frodo.dotyou.cloud")
        val relative = "s1/0/photo.jpg"
        java.io.File(processor.resolveFilePath(relative)).apply { parentFile.mkdirs() }.writeText("x")
        processor.writeContent(
            SharedContentDescriptor(
                contentType = SharedContentType.FILE,
                text = "holiday",
                fileNames = listOf(relative),
                mimeTypes = listOf("image/jpeg"),
            )
        )

        router.route(ShareDestination.Moments)

        assertNotNull(session.get<MomentCreateFlowState>().draft.value)
        assertEquals(NotificationNavigationEvent.OpenMomentCompose, next())
    }

    @Test
    fun webDropSeedsTheStagedFilesAndOpensTheComposer() = runBlocking<Unit> {
        processor.writeContent(
            SharedContentDescriptor(
                contentType = SharedContentType.FILE,
                fileNames = listOf("s1/0/report.pdf"),
                mimeTypes = listOf("application/pdf"),
            )
        )

        router.route(ShareDestination.WebDrop)

        val seeded = webDropFlow.consume()
        assertEquals(listOf("report.pdf"), seeded?.map { it.name })
        assertEquals(processor.resolveFilePath("s1/0/report.pdf"), seeded?.single()?.path)
        assertEquals(NotificationNavigationEvent.OpenWebDropCompose, next())
    }

    @Test
    fun filesyncSeedsEveryStagedFileAndOpensFilesync() = runBlocking<Unit> {
        processor.writeContent(
            SharedContentDescriptor(
                contentType = SharedContentType.FILE,
                fileNames = listOf("s1/0/report.pdf", "s1/1/photo.jpg"),
                mimeTypes = listOf("application/pdf", "image/jpeg"),
            )
        )

        router.route(ShareDestination.Filesync)

        val seeded = filesyncFlow.consume()
        assertEquals(listOf("report.pdf", "photo.jpg"), seeded?.map { it.name })
        assertEquals(NotificationNavigationEvent.OpenFilesyncShare, next())
        assertNull(nothingMore())
    }

    @Test
    fun filesyncWithNothingStagedOpensThePicker() = runBlocking<Unit> {
        router.route(ShareDestination.Filesync)
        assertNull(filesyncFlow.consume())
        assertEquals(NotificationNavigationEvent.OpenSharePicker, next())
    }

    @Test
    fun aSecondShareReplacesTheFirstInsteadOfQueueingBehindIt() {
        val flow = FilesyncShareFlowState()
        flow.setDraft(listOf(platformFileFromPath("/tmp/a.txt")))
        flow.setDraft(listOf(platformFileFromPath("/tmp/b.txt")))
        assertEquals(listOf("b.txt"), flow.consume()?.map { it.name })
        assertNull(flow.consume())
    }

    @Test
    fun destinationsWithoutAHandlerYetOpenThePicker() = runBlocking<Unit> {
        listOf(ShareDestination.Vault, ShareDestination.Feed).forEach {
            router.route(it)
            assertEquals(NotificationNavigationEvent.OpenSharePicker, next())
        }
    }
}
