package id.homebase.core.ui.screens.feed

import id.homebase.api.client.FailureKind
import id.homebase.api.sync.FirstSync
import kotlin.test.Test
import kotlin.test.assertEquals

class FeedBodyTest {
    private fun body(firstSync: FirstSync) = feedBody(FeedTimelineUiState(isLoading = false), firstSync)

    @Test
    fun withNoPostsItLoadsFailsOrIsEmptyAsTheFirstSyncSays() {
        assertEquals(FeedBody.Loading, body(FirstSync.Running))
        assertEquals(FeedBody.Error, body(FirstSync.Failed(FailureKind.Network)))
        assertEquals(FeedBody.Empty, body(FirstSync.Ended))
        assertEquals(FeedBody.Error, feedBody(FeedTimelineUiState(errorMessage = "x"), FirstSync.Ended))
        assertEquals(FeedBody.Loading, feedBody(FeedTimelineUiState(isLoading = true), FirstSync.Ended))
    }

    @Test
    fun aPostNotHereYetIsLoadingUntilTheFirstSyncHasEndedHoweverLongTheLookUpTook() {
        val failed = FirstSync.Failed(FailureKind.Network)
        assertEquals(FirstSync.Running, missingPost(lookedUp = true, fromAuthor = false, FirstSync.Running))
        assertEquals(FirstSync.Running, missingPost(lookedUp = false, fromAuthor = false, FirstSync.Ended))
        assertEquals(failed, missingPost(lookedUp = false, fromAuthor = false, failed))
        assertEquals(FirstSync.Ended, missingPost(lookedUp = true, fromAuthor = false, FirstSync.Ended))
        assertEquals(FirstSync.Ended, missingPost(lookedUp = true, fromAuthor = false, FirstSync.NotMounted), "Feed isn't on: found or not, as before")
        assertEquals(FirstSync.Running, missingPost(lookedUp = false, fromAuthor = true, failed), "its author may still have it")
        assertEquals(FirstSync.Ended, missingPost(lookedUp = true, fromAuthor = true, failed), "the author's failure shows")
    }
}
