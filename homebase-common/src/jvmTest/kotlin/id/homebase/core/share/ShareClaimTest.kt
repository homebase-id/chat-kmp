package id.homebase.core.share

import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShareClaimTest {
    private val storage = ShareCacheStorage()
    private val processor = ShareContentProcessor(storage)

    @AfterTest
    fun tearDown() = storage.clearSharedContent()

    private fun stage(shareId: String, name: String): SharedContentDescriptor {
        val relative = "$shareId/0/$name"
        File(processor.resolveFilePath(relative)).apply { parentFile.mkdirs() }.writeText("x")
        return SharedContentDescriptor(
            contentType = SharedContentType.FILE,
            fileNames = listOf(relative),
            mimeTypes = listOf("application/pdf"),
            targetConversationIds = listOf("c1"),
        ).also { processor.writeContent(it) }
    }

    @Test
    fun aSecondClaimOfTheSameShareFindsNothing() = runBlocking<Unit> {
        stage("a", "report.pdf")

        assertNotNull(processor.claimPendingContent())
        assertNull(processor.claimPendingContent())
    }

    @Test
    fun cleanupOfOneShareLeavesAnotherSharesFiles() = runBlocking<Unit> {
        val first = stage("a", "report.pdf")
        val claimed = processor.claimPendingContent()
        val second = stage("b", "report.pdf")

        processor.cleanup(claimed!!)

        assertEquals(first, claimed)
        assertTrue(File(processor.resolveFilePath(second.fileNames.single())).exists())
        assertTrue(!File(processor.resolveFilePath(first.fileNames.single())).exists())
        assertNotNull(processor.claimPendingContent())
    }

    @Test
    fun aRefusedDescriptorStaysClaimable() = runBlocking<Unit> {
        stage("a", "report.pdf")

        assertNull(processor.claimPendingContent { false })
        assertNotNull(processor.claimPendingContent())
    }

    @Test
    fun stagedFilesCarryTheCleanedOriginalNameOrNone() {
        val descriptor = SharedContentDescriptor(
            contentType = SharedContentType.FILE,
            fileNames = listOf("share_1_0.pdf", "share_1_1.dat"),
            mimeTypes = listOf("application/pdf", "application/octet-stream"),
            originalNames = listOf("a/b/Q3 report.pdf", null),
        )

        val staged = processor.stagedFiles(descriptor)

        assertEquals(listOf("Q3 report.pdf", null), staged.map { it.name })
        assertEquals(processor.resolveFilePath("share_1_0.pdf"), staged.first().path)
    }

    private fun exists(share: SharedContentDescriptor) = File(processor.resolveFilePath(share.fileNames.single())).exists()

    @Test
    fun sweepRemovesAbandonedSharesButKeepsTheClaimedOne() = runBlocking<Unit> {
        val abandoned = stage("a", "report.pdf")
        val inFlight = stage("b", "report.pdf")
        val claimed = processor.claimPendingContent()!!
        val replaced = stage("c", "report.pdf")

        processor.sweepOrphanedShares()

        assertTrue(!exists(abandoned))
        assertTrue(!exists(replaced))
        assertTrue(exists(inFlight))
        processor.cleanup(claimed)
        assertTrue(!exists(inFlight))
    }

    @Test
    fun sweepCanKeepThePendingShare() = runBlocking<Unit> {
        stage("a", "report.pdf")
        val pending = stage("b", "report.pdf")

        processor.sweepOrphanedShares(keepPending = true)

        assertTrue(exists(pending))
        assertTrue(processor.readPendingContent() != null)
    }

    @Test
    fun discardShareRemovesAPartiallyStagedDirectoryAndNothingElse() = runBlocking<Unit> {
        val partial = stage("a", "report.pdf")
        val other = stage("b", "report.pdf")

        processor.discardShare("a")

        assertTrue(!exists(partial))
        assertTrue(exists(other))
    }
}
