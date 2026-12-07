package id.homebase.core.share

import id.homebase.core.di.allModules
import id.homebase.core.moments.services.MomentCreateFlowState
import id.homebase.core.notifications.AppNavigator
import id.homebase.core.notifications.NotificationNavigationEvent
import id.homebase.core.notifications.NotificationNavigationEvent.OpenConversation.Source
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.ui.screens.webdrop.WebDropShareFlowState
import id.homebase.core.session.get
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import org.koin.dsl.koinApplication
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
        override fun navigateToSharePicker() {
            events.trySend(NotificationNavigationEvent.OpenSharePicker)
        }
    }

    private val navigator = ChannelNavigator()
    private val storage = ShareCacheStorage()
    private val processor = ShareContentProcessor(storage)
    private val koin = koinApplication(createEagerInstances = false) { modules(allModules) }.koin
    private val session = IdentitySessionScope(koin)
    private val webDropFlow = WebDropShareFlowState(processor)
    private val router = ShareRouter(navigator, processor, webDropFlow, session, CoroutineScope(Dispatchers.Unconfined))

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
        routedShareDestinations.forEach { destination ->
            router.route(destination)
            assertNotEquals(NotificationNavigationEvent.OpenSharePicker, next(), "$destination")
        }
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
        File(processor.resolveFilePath(relative)).apply { parentFile.mkdirs() }.writeText("x")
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
        assertEquals(listOf("report.pdf"), seeded?.files?.map { it.name })
        assertEquals(processor.resolveFilePath("s1/0/report.pdf"), seeded?.files?.single()?.path)
        assertEquals(NotificationNavigationEvent.OpenWebDropCompose, next())
    }

    private fun stage(shareId: String, name: String, destination: ShareDestination, targets: List<String> = emptyList()) =
        "$shareId/0/$name".let { relative ->
            File(processor.resolveFilePath(relative)).apply { parentFile.mkdirs() }.writeText("x")
            processor.writeContent(
                SharedContentDescriptor(
                    contentType = SharedContentType.FILE,
                    fileNames = listOf(relative),
                    mimeTypes = listOf("application/pdf"),
                    targetConversationIds = targets,
                    destination = destination,
                )
            )
        }

    private suspend fun sendToChat() = processor.cleanup(assertNotNull(processor.claimPendingContent()))

    @Test
    fun aLaterChatShareLeavesTheOpenWebDropDraftsFiles() = runBlocking<Unit> {
        stage("a", "report.pdf", ShareDestination.WebDrop)
        router.route(ShareDestination.WebDrop)
        val draft = assertNotNull(webDropFlow.consume()).files.single().path

        stage("b", "photo.jpg", ShareDestination.Chat, listOf("c1"))
        sendToChat()

        assertTrue(File(draft).exists())
    }

    @Test
    fun aLaterChatShareLeavesTheOpenWebDropDraftsFlatFiles() = runBlocking<Unit> {
        listOf("share_1.pdf", "share_2.jpg").forEach { File(processor.resolveFilePath(it)).writeText("x") }
        processor.writeContent(SharedContentDescriptor(SharedContentType.FILE, fileNames = listOf("share_1.pdf"), mimeTypes = listOf("application/pdf"), destination = ShareDestination.WebDrop))
        router.route(ShareDestination.WebDrop)
        val draft = assertNotNull(webDropFlow.consume()).files.single().path

        processor.writeContent(SharedContentDescriptor(SharedContentType.IMAGE, fileNames = listOf("share_2.jpg"), mimeTypes = listOf("image/jpeg"), targetConversationIds = listOf("c1")))
        sendToChat()

        assertTrue(File(draft).exists())
    }

    @Test
    fun aSecondWebDropLinkDoesNotBringBackAnEarlierShare() = runBlocking<Unit> {
        stage("a", "report.pdf", ShareDestination.WebDrop)
        router.route(ShareDestination.WebDrop)
        assertNotNull(webDropFlow.consume())

        router.route(ShareDestination.WebDrop)

        assertNull(webDropFlow.consume())
    }

    @Test
    fun anAppLinkLeavesAPendingChatShareForItsConversation() = runBlocking<Unit> {
        stage("a", "report.pdf", ShareDestination.Chat, listOf("11111111-1111-1111-1111-111111111111"))

        router.route(ShareDestination.WebDrop)
        router.route(ShareDestination.Moments)

        assertNull(webDropFlow.consume())
        assertNotNull(processor.readPendingContent())
    }

    @Test
    fun aWebDropShareReplacedBeforeTheComposerOpenedIsCleanedUp() = runBlocking<Unit> {
        stage("a", "report.pdf", ShareDestination.WebDrop)
        router.route(ShareDestination.WebDrop)
        stage("b", "photo.jpg", ShareDestination.WebDrop)

        router.route(ShareDestination.WebDrop)

        assertTrue(!File(processor.resolveFilePath("a/0/report.pdf")).exists())
        assertEquals(processor.resolveFilePath("b/0/photo.jpg"), webDropFlow.consume()?.files?.single()?.path)
    }

    @Test
    fun aMomentShareIsCleanedUpOnceThePostHasReadItsFiles() = runBlocking<Unit> {
        session.open("frodo.dotyou.cloud")
        stage("a", "report.pdf", ShareDestination.Moments)
        router.route(ShareDestination.Moments)
        val flow = session.get<MomentCreateFlowState>()
        val composed = assertNotNull(flow.draft.value)
        flow.setDraft(composed.copy(description = "edited"))

        val afterSourcesRead = flow.takeShareCleanup()
        assertTrue(File(processor.resolveFilePath("a/0/report.pdf")).exists())
        afterSourcesRead()

        assertTrue(!File(processor.resolveFilePath("a/0/report.pdf")).exists())
    }

    @Test
    fun anIosAppShareWithThePlaceholderTargetOpensTheComposer() = runBlocking<Unit> {
        File(processor.resolveFilePath("share_1.jpg")).writeText("x")
        processor.writeContent(
            SharedContentDescriptor(
                SharedContentType.IMAGE, fileNames = listOf("share_1.jpg"), mimeTypes = listOf("image/jpeg"),
                targetConversationId = "__moment__", destination = ShareDestination.WebDrop,
            )
        )

        router.route(ShareDestination.WebDrop)

        assertNotNull(webDropFlow.consume())
    }

    @Test
    fun destinationsWithoutAHandlerYetOpenThePicker() = runBlocking<Unit> {
        listOf(ShareDestination.Filesync, ShareDestination.Vault, ShareDestination.Feed).forEach {
            router.route(it)
            assertEquals(NotificationNavigationEvent.OpenSharePicker, next())
        }
    }
}
