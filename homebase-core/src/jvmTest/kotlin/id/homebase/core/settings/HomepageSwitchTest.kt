package id.homebase.core.settings

import id.homebase.api.sync.database.DatabaseManager
import id.homebase.core.config.HOMEPAGE_APP
import id.homebase.core.config.MINI_APPS
import id.homebase.core.feed.newInMemoryJdbcDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomepageSwitchTest {
    private val driver = newInMemoryJdbcDriver()
    private val db = DatabaseManager({ driver }, dispatcher = Dispatchers.Unconfined, readDispatcher = Dispatchers.Unconfined)
    private val apps = MINI_APPS.map { it.app }

    @Test
    fun offLeavesOnlyHomepageOutOfTheSignIn() {
        assertEquals(apps - HOMEPAGE_APP, apps.filter(DeveloperPreferences(db)::offers))
    }

    @Test
    fun aSignOutThatWipedItLeavesHomepageOutOfTheNextSignIn() = runBlocking {
        val preferences = DeveloperPreferences(db)
        preferences.setHomepageEnabled(true)
        db.keyValue.deleteByKey(DeveloperPreferences.HOMEPAGE_KEY)
        preferences.reload()
        assertEquals(apps - HOMEPAGE_APP, apps.filter(preferences::offers))
    }

    @Test
    fun onIsKeptAndSignsHomepageInToo() = runBlocking {
        DeveloperPreferences(db).setHomepageEnabled(true)
        val nextStart = DeveloperPreferences(db)
        assertTrue(nextStart.homepageEnabled.value)
        assertEquals(apps, apps.filter(nextStart::offers))
    }
}
