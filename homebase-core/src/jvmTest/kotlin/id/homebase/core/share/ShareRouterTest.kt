package id.homebase.core.share

import id.homebase.core.clipboard.platformFileFromPath
import io.github.vinceglb.filekit.name
import id.homebase.core.di.allModules
import id.homebase.core.notifications.AppNavigator
import id.homebase.core.notifications.NotificationNavigationEvent
import id.homebase.core.notifications.NotificationNavigationEvent.OpenConversation.Source
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.ui.screens.feed.PostComposeShareFlowState
import id.homebase.core.ui.screens.filesync.FilesyncShareFlowState
import id.homebase.core.ui.screens.vault.VaultShareFlowState
import id.homebase.api.file.JvmFileOperationsProvider
import id.homebase.core.ui.screens.webdrop.WebDropShareFlowState
import id.homebase.core.session.get
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import org.koin.dsl.koinApplication
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        override fun navigateToWebDropCompose() {
            events.trySend(NotificationNavigationEvent.OpenWebDropCompose)
        }
        override fun navigateToPostCompose(overCurrent: Boolean) {
            events.trySend(NotificationNavigationEvent.OpenPostCompose(overCurrent))
        }
        override fun navigateToFilesyncShare() {
            events.trySend(NotificationNavigationEvent.OpenFilesyncShare)
        }
        override fun navigateToVaultAdd() {
            events.trySend(NotificationNavigationEvent.OpenVaultAdd)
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
    private val filesyncFlow = FilesyncShareFlowState(processor)
    private val vaultFlow = VaultShareFlowState(processor)
    private val momentFlow = MomentShareFlowState(processor)
    private val feedEnabled = MutableStateFlow(true)
    private val router = ShareRouter(navigator, processor, webDropFlow, filesyncFlow, vaultFlow, momentFlow, feedEnabled, session, CoroutineScope(Dispatchers.Unconfined))
    private val vaultSaver = InAppShare(processor, router, JvmFileOperationsProvider())

    @BeforeTest
    fun setUp() = storage.clearSharedContent()

    @AfterTest
    fun tearDown() {
        storage.clearSharedContent()
        koin.close()
    }

    private suspend fun next() = withTimeout(5_000) { navigator.events.receiveAsFlow().first() }
    private fun postDraft() = session.get<PostComposeShareFlowState>().consume()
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
        session.open("frodo.dotyou.cloud")
        // A moment opens from its draft, with no navigation of its own.
        (ShareDestination.entries - ShareDestination.Chat - ShareDestination.Moments).forEach { destination ->
            // Each app claims the share it opens, so each needs its own.
            processor.writeContent(
                SharedContentDescriptor(contentType = SharedContentType.FILE, text = "x", fileNames = listOf("s1/0/a.pdf"), mimeTypes = listOf("application/pdf"))
            )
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
        assertEquals(listOf("report.pdf", "photo.jpg"), seeded?.files?.map { it.name })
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
        val flow = FilesyncShareFlowState(processor)
        flow.setDraft(listOf(platformFileFromPath("/tmp/a.txt")))
        flow.setDraft(listOf(platformFileFromPath("/tmp/b.txt")))
        assertEquals(listOf("b.txt"), flow.consume()?.files?.map { it.name })
        assertNull(flow.consume())
    }

    @Test
    fun vaultSeedsImagesAndDocumentsSeparatelyAndOpensTheAddFlow() = runBlocking<Unit> {
        val descriptor = SharedContentDescriptor(
            contentType = SharedContentType.FILE,
            fileNames = listOf("s1/0/photo.jpg", "s1/1/report.pdf"),
            mimeTypes = listOf("image/jpeg", "application/pdf"),
        )
        processor.writeContent(descriptor)

        router.route(ShareDestination.Vault)

        val seeded = vaultFlow.consume()
        assertEquals(listOf("photo.jpg" to true, "report.pdf" to false), seeded?.files?.map { it.file.name to it.isImage })
        assertEquals(descriptor, seeded?.share)
        assertNull(processor.readPendingContent(), "the router claims the share")
        assertEquals(NotificationNavigationEvent.OpenVaultAdd, next())
        assertNull(nothingMore())
    }

    @Test
    fun vaultTakesAnIosAppShareWithThePlaceholderTarget() = runBlocking<Unit> {
        processor.writeContent(
            SharedContentDescriptor(
                SharedContentType.IMAGE, fileNames = listOf("share_1.jpg"), mimeTypes = listOf("image/jpeg"),
                targetConversationId = "__moment__",
            )
        )

        router.route(ShareDestination.Vault)

        assertNotNull(vaultFlow.consume())
        assertEquals(NotificationNavigationEvent.OpenVaultAdd, next())
    }

    @Test
    fun vaultLeavesAPendingChatShareForItsConversation() = runBlocking<Unit> {
        processor.writeContent(
            SharedContentDescriptor(
                SharedContentType.FILE, fileNames = listOf("s1/0/report.pdf"), mimeTypes = listOf("application/pdf"),
                targetConversationIds = listOf("11111111-1111-1111-1111-111111111111"),
            )
        )

        router.route(ShareDestination.Vault)

        assertNull(vaultFlow.consume())
        assertNotNull(processor.readPendingContent())
        assertEquals(NotificationNavigationEvent.OpenSharePicker, next())
        assertFalse(isAppShare(assertNotNull(processor.readPendingContent())), "so the picker no longer offers Vault")
    }

    private fun stageMoment(vararg files: Pair<String, String>, text: String? = null) {
        files.forEach { (name, _) -> File(processor.resolveFilePath(name)).apply { parentFile.mkdirs() }.writeText("x") }
        processor.writeContent(
            SharedContentDescriptor(
                SharedContentType.MIXED, text = text, fileNames = files.map { it.first }, mimeTypes = files.map { it.second },
                targetConversationId = "__moment__", destination = ShareDestination.Moments,
            )
        )
    }

    @Test
    fun aMomentShareIsHeldForTheChatPickerAndItsFilesGoOnceTheSheetCloses() = runBlocking<Unit> {
        stageMoment("s1/0/photo.jpg" to "image/jpeg", "s1/1/clip.mp4" to "video/mp4", text = "Kyoto")

        router.route(ShareDestination.Moments)

        val picks = assertNotNull(momentFlow.takePicks())
        assertEquals("Kyoto", picks.description)
        assertEquals(listOf("image/jpeg", "video/mp4"), picks.contentTypes)
        val files = picks.read()
        assertEquals(listOf("photo.jpg", "clip.mp4"), files.map { it.displayName })
        assertTrue(files.all { File(it.filePath).exists() })
        assertNull(nothingMore(), "the app opens the sheet over whatever is on screen")

        picks.onClosed()

        assertFalse(files.any { File(it.filePath).exists() })
    }

    @Test
    fun aMomentShareWithAnythingButPhotosAndVideosOpensThePicker() = runBlocking<Unit> {
        stageMoment("s1/0/photo.jpg" to "image/jpeg", "s1/1/report.pdf" to "application/pdf")

        router.route(ShareDestination.Moments)

        assertNull(momentFlow.takePicks())
        assertNotNull(processor.readPendingContent(), "the picker's other rows can still take it")
        assertEquals(NotificationNavigationEvent.OpenSharePicker, next())
    }

    @Test
    fun moreThanAMomentHoldsOpensThePickerWithTheFilesKept() = runBlocking<Unit> {
        stageMoment(*Array(26) { "s1/$it/photo.jpg" to "image/jpeg" })

        router.route(ShareDestination.Moments)

        assertNull(momentFlow.takePicks())
        assertTrue(assertNotNull(processor.readPendingContent()).fileNames.all { File(processor.resolveFilePath(it)).exists() })
        assertEquals(NotificationNavigationEvent.OpenSharePicker, next())
    }

    @Test
    fun vaultWithNothingStagedOpensThePicker() = runBlocking<Unit> {
        router.route(ShareDestination.Vault)
        assertNull(vaultFlow.consume())
        assertEquals(NotificationNavigationEvent.OpenSharePicker, next())
    }

    @Test
    fun feedSeedsTheMediaAndTextAndOpensThePostComposer() = runBlocking<Unit> {
        session.open("frodo.dotyou.cloud")
        processor.writeContent(
            SharedContentDescriptor(
                contentType = SharedContentType.FILE,
                text = "holiday https://example.org",
                fileNames = listOf("s1/0/photo.jpg"),
                mimeTypes = listOf("image/jpeg"),
            )
        )

        router.route(ShareDestination.Feed)

        val seeded = postDraft()
        assertEquals("holiday https://example.org", seeded?.text)
        assertEquals(1, seeded?.attachments?.size)
        assertNull(postDraft())
        assertEquals(NotificationNavigationEvent.OpenPostCompose(), next())
    }

    @Test
    fun feedOnAColdStartWaitsForTheSession() = runBlocking<Unit> {
        processor.writeContent(SharedContentDescriptor(contentType = SharedContentType.TEXT, text = "https://example.org"))

        router.route(ShareDestination.Feed)
        assertNull(nothingMore())
        session.open("frodo.dotyou.cloud")

        assertEquals(NotificationNavigationEvent.OpenPostCompose(), next())
        assertEquals("https://example.org", postDraft()?.text)
    }

    @Test
    fun feedOnAColdStartOpensOnlyTheNewestShare() = runBlocking<Unit> {
        processor.writeContent(SharedContentDescriptor(contentType = SharedContentType.TEXT, text = "first"))
        router.route(ShareDestination.Feed)
        processor.writeContent(SharedContentDescriptor(contentType = SharedContentType.TEXT, text = "second"))
        router.route(ShareDestination.Feed)

        session.open("frodo.dotyou.cloud")

        assertEquals(NotificationNavigationEvent.OpenPostCompose(), next())
        assertEquals("second", postDraft()?.text)
        assertNull(nothingMore())
    }

    @Test
    fun anotherShareCancelsOneStillWaitingForTheSession() = runBlocking<Unit> {
        processor.writeContent(SharedContentDescriptor(contentType = SharedContentType.TEXT, text = "first"))
        router.route(ShareDestination.Feed)
        router.route(ShareDestination.WebDrop)
        assertEquals(NotificationNavigationEvent.OpenWebDropCompose, next())

        session.open("frodo.dotyou.cloud")

        assertNull(nothingMore())
    }

    @Test
    fun thePickerOffersFeedOnlyForWhatFeedCanPost() {
        processor.writeContent(
            SharedContentDescriptor(contentType = SharedContentType.FILE, fileNames = listOf("s1/0/a.zip"), mimeTypes = listOf("application/zip"))
        )
        assertFalse(router.feedCanTakePendingShare())

        processor.writeContent(SharedContentDescriptor(contentType = SharedContentType.TEXT, text = "https://example.org"))
        assertTrue(router.feedCanTakePendingShare())

        feedEnabled.value = false
        assertFalse(router.feedCanTakePendingShare())
    }

    @Test
    fun feedWithTextOnlyStillOpensThePostComposer() = runBlocking<Unit> {
        session.open("frodo.dotyou.cloud")
        processor.writeContent(SharedContentDescriptor(contentType = SharedContentType.TEXT, text = "https://example.org"))

        router.route(ShareDestination.Feed)

        assertEquals("https://example.org", postDraft()?.text)
        assertEquals(NotificationNavigationEvent.OpenPostCompose(), next())
    }

    @Test
    fun feedKeepsTheLinkOfAPageShare() = runBlocking<Unit> {
        session.open("frodo.dotyou.cloud")
        processor.writeContent(
            SharedContentDescriptor(contentType = SharedContentType.URL, text = "Example Domain", url = "https://example.org/")
        )

        router.route(ShareDestination.Feed)

        assertEquals("Example Domain\nhttps://example.org/", postDraft()?.text)
        assertEquals(NotificationNavigationEvent.OpenPostCompose(), next())
    }

    @Test
    fun feedTakesPhotosVideosAndPdfs() = runBlocking<Unit> {
        session.open("frodo.dotyou.cloud")
        processor.writeContent(
            SharedContentDescriptor(
                contentType = SharedContentType.FILE,
                fileNames = listOf("s1/0/photo.jpg", "s1/0/clip.mkv", "s1/0/report.pdf"),
                mimeTypes = listOf("image/jpeg", "video/x-matroska", "application/pdf"),
            )
        )

        router.route(ShareDestination.Feed)

        assertEquals(3, postDraft()?.attachments?.size)
        assertEquals(NotificationNavigationEvent.OpenPostCompose(), next())
    }

    @Test
    fun feedWithAFileItCantPostOpensThePickerEvenWithText() = runBlocking<Unit> {
        session.open("frodo.dotyou.cloud")
        processor.writeContent(
            SharedContentDescriptor(
                contentType = SharedContentType.FILE,
                text = "notes",
                fileNames = listOf("s1/0/photo.jpg", "s1/0/notes.docx"),
                mimeTypes = listOf("image/jpeg", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            )
        )

        router.route(ShareDestination.Feed)

        assertNull(postDraft())
        assertEquals(NotificationNavigationEvent.OpenSharePicker, next())
    }

    @Test
    fun feedWithNothingItCanPostOpensThePicker() = runBlocking<Unit> {
        session.open("frodo.dotyou.cloud")
        processor.writeContent(
            SharedContentDescriptor(contentType = SharedContentType.FILE, fileNames = listOf("s1/0/a.zip"), mimeTypes = listOf("application/zip"))
        )

        router.route(ShareDestination.Feed)

        assertNull(postDraft())
        assertEquals(NotificationNavigationEvent.OpenSharePicker, next())
    }

    @Test
    fun feedWithAnEmptyShareOpensNothing() = runBlocking<Unit> {
        session.open("frodo.dotyou.cloud")
        processor.writeContent(SharedContentDescriptor(contentType = SharedContentType.TEXT, text = " "))

        router.route(ShareDestination.Feed)

        assertNull(postDraft())
        assertNull(nothingMore())
    }

    @Test
    fun saveToVaultFromChatOpensVaultsAddFlowSoItAsksForTheSection() = runBlocking<Unit> {
        val export = File.createTempFile("vault_", ".jpg").apply { writeText("photo bytes") }

        assertTrue(vaultSaver.openInVault(export.path, "image/jpeg", "IMG_1.jpg"))

        assertEquals(NotificationNavigationEvent.OpenVaultAdd, next())
        val seeded = assertNotNull(vaultFlow.pending.value)
        assertEquals(listOf("IMG_1.jpg" to true), seeded.files.map { it.file.name to it.isImage })
        val staged = File(processor.resolveFilePath(seeded.share!!.fileNames.single()))
        assertEquals("photo bytes", staged.readText())
        assertFalse(export.exists())
        vaultFlow.clear()
        assertFalse(staged.exists(), "dismissing Vault's section picker cleans up the staged copy")
    }

    @Test
    fun saveToVaultFromChatKeepsAShareFromAnotherAppStillWaitingOnVault() = runBlocking<Unit> {
        val waiting = File(processor.resolveFilePath("s1/0/report.pdf")).apply { parentFile.mkdirs(); writeText("report") }
        processor.writeContent(SharedContentDescriptor(SharedContentType.FILE, fileNames = listOf("s1/0/report.pdf"), mimeTypes = listOf("application/pdf")))
        router.route(ShareDestination.Vault)
        assertEquals(NotificationNavigationEvent.OpenVaultAdd, next())
        val export = File.createTempFile("vault_", ".jpg").apply { writeText("photo bytes") }

        assertTrue(vaultSaver.openInVault(export.path, "image/jpeg", "IMG_1.jpg"))

        assertEquals(NotificationNavigationEvent.OpenVaultAdd, next())
        val seeded = assertNotNull(vaultFlow.pending.value)
        assertEquals(listOf("report.pdf" to false, "IMG_1.jpg" to true), seeded.files.map { it.file.name to it.isImage })
        assertTrue(waiting.exists())
        val staged = File(processor.resolveFilePath(seeded.share!!.fileNames.last()))
        vaultFlow.clear()
        assertFalse(waiting.exists(), "one section pick, or one dismiss, covers both")
        assertFalse(staged.exists())
    }

    @Test
    fun aShareFromAnotherAppKeepsASaveToVaultStillWaitingOnVault() = runBlocking<Unit> {
        val export = File.createTempFile("vault_", ".jpg").apply { writeText("photo bytes") }
        assertTrue(vaultSaver.openInVault(export.path, "image/jpeg", "IMG_1.jpg"))
        assertEquals(NotificationNavigationEvent.OpenVaultAdd, next())
        val saved = File(processor.resolveFilePath(assertNotNull(vaultFlow.pending.value).share!!.fileNames.single()))
        processor.writeContent(SharedContentDescriptor(SharedContentType.FILE, fileNames = listOf("s1/0/report.pdf"), mimeTypes = listOf("application/pdf")))

        router.route(ShareDestination.Vault)

        assertEquals(NotificationNavigationEvent.OpenVaultAdd, next())
        assertEquals(listOf("IMG_1.jpg" to true, "report.pdf" to false), vaultFlow.pending.value?.files?.map { it.file.name to it.isImage })
        assertTrue(saved.exists())
        vaultFlow.clear()
        assertFalse(saved.exists())
    }

    @Test
    fun feedWithNothingStagedOpensNothing() = runBlocking<Unit> {
        session.open("frodo.dotyou.cloud")
        router.route(ShareDestination.Feed)
        assertNull(postDraft())
        assertNull(nothingMore())
    }

    @Test
    fun feedTurnedOffOpensThePickerAndSeedsNothing() = runBlocking<Unit> {
        session.open("frodo.dotyou.cloud")
        feedEnabled.value = false
        processor.writeContent(SharedContentDescriptor(contentType = SharedContentType.TEXT, text = "https://example.org"))

        router.route(ShareDestination.Feed)

        assertNull(postDraft())
        assertEquals(NotificationNavigationEvent.OpenSharePicker, next())
    }

    private fun stagedCard(destination: ShareDestination): SharedContentDescriptor {
        val relative = "card1/frodo.dotyou.cloud-card.png"
        File(processor.resolveFilePath(relative)).apply { parentFile.mkdirs() }.writeText("x")
        return SharedContentDescriptor(
            SharedContentType.IMAGE,
            text = "https://frodo.dotyou.cloud/card",
            fileNames = listOf(relative),
            mimeTypes = listOf("image/png"),
            destination = destination,
        )
    }

    @Test
    fun aShareStagedInTheAppOpensThePostComposerOverTheScreenItCameFromWithItsPictureAndText() = runBlocking<Unit> {
        session.open("frodo.dotyou.cloud")

        assertTrue(router.openStaged(stagedCard(ShareDestination.Feed)))

        val seeded = postDraft()
        assertEquals("https://frodo.dotyou.cloud/card", seeded?.text)
        assertEquals(1, seeded?.attachments?.size)
        assertEquals(NotificationNavigationEvent.OpenPostCompose(overCurrent = true), next())
    }

    @Test
    fun aShareStagedInTheAppWhileFeedIsOffOpensNothingAndIsCleanedUp() = runBlocking<Unit> {
        session.open("frodo.dotyou.cloud")
        feedEnabled.value = false
        val share = stagedCard(ShareDestination.Feed)

        assertFalse(router.openStaged(share))

        assertNull(postDraft())
        assertFalse(File(processor.resolveFilePath(share.fileNames.single())).exists())
        assertNull(nothingMore())
    }
}
