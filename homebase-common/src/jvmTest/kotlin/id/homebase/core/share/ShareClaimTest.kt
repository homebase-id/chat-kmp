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
    fun aShareStagedForAnAppThisBuildDoesntHaveIsClaimedForChat() = runBlocking<Unit> {
        processor.writeContent(stage("a", "photo.jpg").copy(destination = ShareDestination.WebDrop))
        storage.writeSharedContent(storage.readSharedContent()!!.replace("\"WebDrop\"", "\"Retired\""))

        assertEquals(ShareDestination.Chat, assertNotNull(processor.claimPendingContent()).destination)
    }

    @Test
    fun aRefusedDescriptorStaysClaimable() = runBlocking<Unit> {
        stage("a", "report.pdf")

        assertNull(processor.claimPendingContent { false })
        assertNotNull(processor.claimPendingContent())
    }

    @Test
    fun aClaimGivesFlatStagedFilesTheirCleanedOriginalNames() = runBlocking<Unit> {
        val staged = listOf("share_1_0.pdf", "share_1_1.dat", "share_1_2.vcf", "share_1_3.jpg")
        staged.forEach { File(processor.resolveFilePath(it)).writeText("x") }
        processor.writeContent(
            SharedContentDescriptor(
                contentType = SharedContentType.FILE,
                fileNames = staged,
                mimeTypes = listOf("application/pdf", "application/octet-stream", "text/vcard", "image/jpeg"),
                originalNames = listOf("../a/Q3: plan.pdf", null, "St. John", "IMG_1.JPG"),
            )
        )

        val claimed = assertNotNull(processor.claimPendingContent())

        assertEquals(
            listOf("share_1_0/Q3_ plan.pdf", "share_1_1.dat", "share_1_2/St. John.vcf", "share_1_3/IMG_1.JPG"),
            claimed.fileNames,
        )
        assertTrue(claimed.fileNames.all { File(processor.resolveFilePath(it)).exists() })
        processor.cleanup(claimed)
        assertTrue(claimed.fileNames.none { File(processor.resolveFilePath(it.substringBefore('/'))).exists() })
    }

    private fun exists(share: SharedContentDescriptor) = File(processor.resolveFilePath(share.fileNames.single())).exists()

    @Test
    fun aClaimNeverDeletesAnotherSharesFiles() = runBlocking<Unit> {
        val replaced = stage("a", "report.pdf")
        val claimed = stage("b", "report.pdf")
        val staging = File(processor.resolveFilePath("c/0/report.pdf")).apply { parentFile.mkdirs() }.apply { writeText("x") }

        assertEquals(claimed, processor.claimPendingContent())

        assertTrue(exists(replaced))
        assertTrue(exists(claimed))
        assertTrue(staging.exists())
    }

    @Test
    fun cleanupOfFlatNamesLeavesAnotherSharesFlatFiles() = runBlocking<Unit> {
        listOf("share_1.pdf", "share_2.jpg").forEach { File(processor.resolveFilePath(it)).writeText("x") }
        val first = SharedContentDescriptor(SharedContentType.FILE, fileNames = listOf("share_1.pdf"), mimeTypes = listOf("application/pdf"))

        processor.cleanup(first)

        assertTrue(!File(processor.resolveFilePath("share_1.pdf")).exists())
        assertTrue(File(processor.resolveFilePath("share_2.jpg")).exists())
    }

    @Test
    fun startupRemovesUnreferencedSharesAndKeepsThePendingOne() = runBlocking<Unit> {
        val replaced = stage("a", "report.pdf")
        File(processor.resolveFilePath("share_1.pdf")).writeText("x")
        val pending = stage("b", "report.pdf")

        processor.sweepUnreferencedShares(processStartEpochMs = Long.MAX_VALUE)

        assertTrue(!exists(replaced))
        assertTrue(!File(processor.resolveFilePath("share_1.pdf")).exists())
        assertTrue(exists(pending))
        assertEquals(pending, processor.readPendingContent())
    }

    @Test
    fun startupKeepsAShareThisProcessAlreadyClaimed() = runBlocking<Unit> {
        val claimed = stage("a", "report.pdf")
        processor.claimPendingContent()

        processor.sweepUnreferencedShares(processStartEpochMs = Long.MAX_VALUE)

        assertTrue(exists(claimed))
    }

    @Test
    fun startupKeepsWhatThisProcessWrote() = runBlocking<Unit> {
        val replaced = stage("a", "report.pdf")
        stage("b", "report.pdf")

        processor.sweepUnreferencedShares(processStartEpochMs = 0)

        assertTrue(exists(replaced))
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
