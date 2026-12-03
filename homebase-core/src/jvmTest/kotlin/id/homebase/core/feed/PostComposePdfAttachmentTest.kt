package id.homebase.core.feed

import id.homebase.api.file.JvmFileOperationsProvider
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.chat.services.builder.MessageAttachmentBuilder
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.ui.screens.feed.toPendingMedia
import id.homebase.core.ui.screens.moments.toAttachmentInput
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PostComposePdfAttachmentTest {
    private val blankPage = """
        %PDF-1.4
        1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj
        2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj
        3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >> endobj
        trailer << /Root 1 0 R /Size 4 >>
        %%EOF
    """.trimIndent()

    @Test
    fun aPickedPdfBecomesAFileAttachment() {
        assertIs<AttachmentPendingFile.File>(PlatformFile(File("report.pdf")).toPendingMedia())
    }

    @Test
    fun aPdfPickedIntoTheComposerBuildsAPdfPayloadWithAFirstPageThumbnail() = runTest {
        val pdf = File.createTempFile("quarterly", ".pdf").apply { writeText(blankPage) }
        try {
            val fileOps = JvmFileOperationsProvider()
            val pending = PlatformFile(pdf).toPendingMedia()
            val bundle = MessageAttachmentBuilder.build(
                attachments = listOf(pending.toAttachmentInput(fileOps)),
                fileOperationsProvider = fileOps,
            ) { index, _ -> FeedProtocol.mediaPayloadKey(index) }

            val payload = bundle.payloads.single()
            assertEquals("application/pdf", payload.contentType)
            assertEquals("pst_mdi_00", payload.key)
            assertEquals(pdf.name, payload.descriptorContent)
            assertTrue(bundle.thumbnails.isNotEmpty(), "the first page becomes a thumbnail")
            assertNotNull(payload.previewThumbnail, "the first page becomes the tiny preview")
        } finally {
            pdf.delete()
        }
    }
}
