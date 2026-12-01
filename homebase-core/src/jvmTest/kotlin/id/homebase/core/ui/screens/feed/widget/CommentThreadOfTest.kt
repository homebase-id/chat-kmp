package id.homebase.core.ui.screens.feed.widget

import id.homebase.api.client.KeyHeader
import id.homebase.core.feed.services.PostCommentItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class CommentThreadOfTest {
    private val postId = Uuid.random()

    private fun comment(replyTo: Uuid? = null) = PostCommentItem(
        id = Uuid.random(),
        postId = postId,
        senderOdinId = null,
        originalAuthor = null,
        body = "",
        mediaPayloadKey = null,
        replyToId = replyTo,
        userDateMs = 0,
        createdMs = 0,
        fileId = Uuid.random(),
        driveId = Uuid.random(),
        globalTransitId = null,
        keyHeader = KeyHeader.empty(),
        isEncrypted = false,
        payloads = emptyList(),
        previewThumbnail = null,
        versionTag = null,
        reactionPreview = null,
        ownReactions = emptyList(),
    )

    @Test
    fun repliesGroupUnderTheirParentInListOrder() {
        val a = comment()
        val b = comment()
        val replyB = comment(replyTo = b.id)
        val replyA = comment(replyTo = a.id)

        val thread = threadOf(listOf(a, replyB, b, replyA))

        assertEquals(listOf(a to listOf(replyA), b to listOf(replyB)), thread)
    }

    @Test
    fun aReplyWhoseParentIsNotLoadedIsTopLevel() {
        val a = comment()
        val orphan = comment(replyTo = Uuid.random())

        val thread = threadOf(listOf(a, orphan))

        assertEquals(listOf(a to emptyList(), orphan to emptyList()), thread)
    }
}
