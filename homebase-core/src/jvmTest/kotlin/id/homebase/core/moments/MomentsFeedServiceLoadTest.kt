package id.homebase.core.moments

import id.homebase.core.feed.FeedTestEnv
import id.homebase.core.moments.services.MomentsFeedService
import id.homebase.core.moments.services.MomentsLoad
import id.homebase.core.moments.services.MomentsUserStateStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals

class MomentsFeedServiceLoadTest {

    @Test
    fun `an empty feed reads as loaded only after the cold load`() = runTest {
        val env = FeedTestEnv(this)
        try {
            env.login()
            val service = MomentsFeedService(
                databaseManager = env.databaseManager,
                credentialsManager = env.credentialsManager,
                eventBus = env.eventBus,
                userStateStore = MomentsUserStateStore(
                    credentialsManager = env.credentialsManager,
                    databaseManager = env.databaseManager,
                    getFileHeaderByUid = { _, _ -> null },
                    uploadFile = {},
                    updateFileByUniqueId = {},
                    stampLocalAppData = { _, _ -> null },
                    enqueueOutbox = { false },
                    eventBus = env.eventBus,
                    scope = env.scope,
                ),
                scope = env.scope,
            )

            assertEquals(MomentsLoad.State.Loading, service.load.value.state)

            service.start()
            advanceUntilIdle()
            // The cold load's DB read finishes off the test clock.
            withContext(Dispatchers.Default) { withTimeout(10_000) { service.load.first { it.state != MomentsLoad.State.Loading } } }

            assertEquals(MomentsLoad(emptyList(), MomentsLoad.State.Loaded), service.load.value)
        } finally {
            env.close()
        }
    }
}
