package id.homebase.photobase.social

import id.homebase.api.HomebaseProtocol
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.photobase.gallery.galleryTestFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class PhotoCommentTest {
    private val photoId = Uuid.random()
    private val commentId = Uuid.random()

    private fun comment(content: String? = OdinSystemSerializer.serialize(PhotoCommentContent(1, "Nice light")), groupId: Uuid? = photoId) =
        galleryTestFile(5).let { file ->
            file.copy(
                fileMetadata = file.fileMetadata.copy(
                    appData = file.fileMetadata.appData.copy(
                        fileType = PhotobaseProtocol.CommentFileType,
                        uniqueId = commentId,
                        groupId = groupId,
                        content = content,
                    ),
                ),
            )
        }

    @Test
    fun aCommentIsReadAsOnItsPhoto() {
        val read = comment().toPhotoComment(photoId)!!
        assertEquals(commentId, read.id)
        assertEquals(photoId, read.photoId)
        assertEquals("Nice light", read.body)
        assertTrue(comment().isCommentOn(photoId))
        assertFalse(comment().isCommentOn(Uuid.random()))
    }

    @Test
    fun aPhotoIsNoComment() {
        assertNull(galleryTestFile(5).toPhotoComment(photoId))
        assertFalse(galleryTestFile(5).isCommentOn(photoId))
    }

    @Test
    fun onlyTheServersCopyCarriesTheFileIdItsReactionsAreOn() {
        assertNull(comment().toPhotoComment(photoId)!!.fileId)
        val server = comment(groupId = Uuid.random())
        val read = server.toPhotoComment(photoId, onServer = true)!!
        assertEquals(server.fileId, read.fileId)
        assertEquals(photoId, read.photoId)
    }

    @Test
    fun ourOwnCommentShowsAsOursAndAnotherNamesItsAuthor() {
        val self = OdinId("frodo.example.com")
        val ours = comment().let { it.copy(fileMetadata = it.fileMetadata.copy(originalAuthor = self)) }
        assertNull(ours.toPhotoComment(photoId, self)!!.senderOdinId)
        val sam = OdinId("sam.example.com")
        val theirs = comment().let { it.copy(fileMetadata = it.fileMetadata.copy(originalAuthor = sam)) }
        assertEquals(sam, theirs.toPhotoComment(photoId, self)!!.senderOdinId)
    }

    @Test
    fun unreadableContentStillShowsTheComment() {
        assertEquals("", comment(content = "not json").toPhotoComment(photoId)!!.body)
    }

    @Test
    fun theLongestCommentFitsTheHeaderAndALongerOneIsCut() {
        val longest = "😀".repeat(MAX_COMMENT_CODE_POINTS)
        assertTrue(HomebaseProtocol.fitsHeaderContent(commentContent(longest)))
        assertEquals(longest, OdinSystemSerializer.deserialize<PhotoCommentContent>(commentContent(longest + "😀")).body)
    }
}
