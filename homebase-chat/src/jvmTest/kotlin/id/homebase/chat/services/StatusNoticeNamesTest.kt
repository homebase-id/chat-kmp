package id.homebase.chat.services

import id.homebase.api.common.OdinId
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

class StatusNoticeNamesTest {
    private val sam = OdinId("sam.test")
    private val merry = OdinId("merry.test")
    private val names = mapOf(sam to "Sam Gamgee", merry to "Merry Brandybuck")

    @Test
    fun noNoticeShowsTheIdentityOfSomeoneWithAName() = runTest {
        for (kind in StatusMessage.entries) for (me in listOf(null, sam, merry)) {
            val text = renderStatusMessage(sam, StatusMessageData(kind, subject = merry), currentUser = me) { names.getValue(it) }
            assertFalse(sam.domainName in text || merry.domainName in text, "$kind for $me: $text")
        }
    }

    @Test
    fun someoneWithoutANameReadsAsTheirIdentity() = runTest {
        val text = renderStatusMessage(sam, StatusMessageData(StatusMessage.ConversationMemberAdded, subject = merry)) {
            if (it == sam) "Sam Gamgee" else it.domainName
        }
        assertContains(text, "Sam Gamgee")
        assertContains(text, "merry.test")
    }
}
