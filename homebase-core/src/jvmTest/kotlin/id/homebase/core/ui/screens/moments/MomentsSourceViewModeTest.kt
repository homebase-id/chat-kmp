package id.homebase.core.ui.screens.moments

import id.homebase.api.sync.database.DatabaseManager
import id.homebase.core.feed.newInMemoryJdbcDriver
import id.homebase.core.moments.MomentsPreferences
import id.homebase.core.moments.MomentsViewMode
import id.homebase.core.moments.services.MomentsSourceOffers
import id.homebase.core.moments.services.viewMode
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class MomentsSourceViewModeTest {
    private suspend fun TestScope.albumPreferred(): MomentsPreferences {
        val driver = newInMemoryJdbcDriver()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return MomentsPreferences(DatabaseManager({ driver }, dispatcher = dispatcher, readDispatcher = dispatcher))
            .also { it.setViewMode(MomentsViewMode.Album) }
    }

    @Test
    fun aSourceWithViewModesFollowsTheUsersChoice() = runTest {
        assertEquals(MomentsViewMode.Album, FakeMomentsSource().viewMode(albumPreferred()).value)
    }

    @Test
    fun aChatsMomentsStayInTheTimeline() = runTest {
        val chat = FakeMomentsSource(offers = MomentsSourceOffers(viewModes = false))
        assertEquals(MomentsViewMode.Timeline, chat.viewMode(albumPreferred()).value)
    }
}
