package id.homebase.core.ui.navigation

import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.sync.database.DatabaseManager
import kotlin.uuid.Uuid
import id.homebase.core.contactbook.ContactBookPreferences
import id.homebase.core.email.EmailPreferences
import id.homebase.core.feed.FeedPreferences
import id.homebase.core.feed.newInMemoryJdbcDriver
import id.homebase.core.filesync.FilesyncPreferences
import id.homebase.core.photobase.PhotobasePreferences
import id.homebase.core.location.LocationPreferences
import id.homebase.core.moments.MomentsPreferences
import id.homebase.core.vault.VaultPreferences
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BottomBarDefaultsTest {
    private fun TestScope.db(): DatabaseManager {
        val driver = newInMemoryJdbcDriver()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        return DatabaseManager({ driver }, dispatcher = dispatcher, readDispatcher = dispatcher)
    }

    private fun routes(db: DatabaseManager) = tabs(db).map { it.route }

    private fun tabs(db: DatabaseManager) = topLevelRoutesFor(
        momentsVisible = MomentsPreferences(db).iconVisible.value,
        vaultVisible = VaultPreferences(db).iconVisible.value,
        locationVisible = LocationPreferences(db).iconVisible.value,
        contactBookVisible = ContactBookPreferences(db).iconVisible.value,
        emailVisible = EmailPreferences(db).iconVisible.value,
        filesyncVisible = FilesyncPreferences(db).iconVisible.value,
        photobaseVisible = PhotobasePreferences(db).iconVisible.value,
        feedVisible = FeedPreferences(db).iconVisible.value,
        everyApp = false,
        emailAvailable = true,
    )

    @Test
    fun freshInstallBarIsChatPhotosFeedVaultDriveApps() = runTest {
        val db = db()
        BottomBarDefaultsMigration.run(db)
        assertEquals(
            listOf(Route.ChatList, Route.Photobase, Route.Feed, Route.Vault, Route.Filesync, Route.Home),
            routes(db),
        )
        assertEquals(TopLevelRoute.Apps, tabs(db).last())
    }

    private val cursorKey = SystemDriveConstants.chatDrive.alias
    private val cursor = "{}".encodeToByteArray()

    @Test
    fun migrationKeepsExistingBarAndNeverOverridesAnExplicitChoice() = runTest {
        val fresh = db()
        BottomBarDefaultsMigration.run(fresh)
        assertFalse(EmailPreferences(fresh).iconVisible.value)

        val existing = db()
        existing.keyValue.upsertValue(cursorKey, cursor)
        BottomBarDefaultsMigration.run(existing)
        assertTrue(EmailPreferences(existing).iconVisible.value)

        val chosen = db()
        chosen.keyValue.upsertValue(cursorKey, cursor)
        chosen.keyValue.upsertValue(EmailPreferences.ICON_VISIBLE_KEY, byteArrayOf(0))
        BottomBarDefaultsMigration.run(chosen)
        assertFalse(EmailPreferences(chosen).iconVisible.value)

        // Done is final: a later user choice survives re-runs, and a fresh install that syncs
        // chat afterwards is not reclassified as existing.
        EmailPreferences(existing).setIconVisible(false)
        BottomBarDefaultsMigration.run(existing)
        assertFalse(EmailPreferences(existing).iconVisible.value)
        fresh.keyValue.upsertValue(cursorKey, cursor)
        BottomBarDefaultsMigration.run(fresh)
        assertFalse(EmailPreferences(fresh).iconVisible.value)
    }

    @Test
    fun withoutThePostAuthHookThePrefsResolveAndPersistOnTheirFirstRead() = runTest {
        // Existing install, warm relaunch where onPostAuthenticated never runs: visible on the
        // very first read (no hidden flash), then frozen as explicit values.
        val existing = db()
        existing.keyValue.upsertValue(cursorKey, cursor)
        val email = EmailPreferences(existing, migrationScope = backgroundScope)
        assertTrue(email.iconVisible.value)
        runCurrent()
        assertTrue(BottomBarDefaultsMigration.isDone(existing.keyValue))
        assertEquals(1, existing.keyValue.selectByKey(EmailPreferences.ICON_VISIBLE_KEY)?.data_?.single()?.toInt())

        // Fresh install: hidden on first read and stays hidden once its first chat sync lands.
        val fresh = db()
        assertFalse(EmailPreferences(fresh, migrationScope = backgroundScope).iconVisible.value)
        runCurrent()
        fresh.keyValue.upsertValue(cursorKey, cursor)
        assertFalse(EmailPreferences(fresh, migrationScope = backgroundScope).iconVisible.value)

        // An explicit choice made before the update is read as-is and never rewritten.
        val chosen = db()
        chosen.keyValue.upsertValue(cursorKey, cursor)
        chosen.keyValue.upsertValue(EmailPreferences.ICON_VISIBLE_KEY, byteArrayOf(0))
        assertFalse(EmailPreferences(chosen, migrationScope = backgroundScope).iconVisible.value)
        runCurrent()
        assertFalse(EmailPreferences(chosen).iconVisible.value)
    }

    private val callsIconKey = Uuid.parse("00000000-0000-0000-0000-0000000a0c01")
    private val callsEnabledKey = Uuid.parse("00000000-0000-0000-0000-0000000a0c03")

    private suspend fun DatabaseManager.store(key: Uuid, value: Boolean) =
        keyValue.upsertValue(key, byteArrayOf(if (value) 1 else 0))

    @Test
    fun contactsComesBackWhenCallsWasVisibleAndContactsHidden() = runTest {
        val db = db()
        db.store(callsEnabledKey, true)
        db.store(ContactBookPreferences.ICON_VISIBLE_KEY, false)
        assertTrue(ContactBookPreferences(db, migrationScope = backgroundScope).iconVisible.value)
        runCurrent()
        assertEquals(1, db.keyValue.selectByKey(ContactBookPreferences.ICON_VISIBLE_KEY)?.data_?.single()?.toInt())
    }

    @Test
    fun contactsComesBackWhenCallsWasVisibleAndContactsNeverSet() = runTest {
        val db = db()
        db.store(callsEnabledKey, true)
        assertTrue(ContactBookPreferences(db, migrationScope = backgroundScope).iconVisible.value)
        runCurrent()
        assertEquals(1, db.keyValue.selectByKey(ContactBookPreferences.ICON_VISIBLE_KEY)?.data_?.single()?.toInt())
    }

    @Test
    fun contactsComesBackForCallsUsersWhoseEarlierCallsStepAlreadyRan() = runTest {
        val db = db()
        db.store(callsEnabledKey, true)
        db.store(BottomBarDefaultsMigration.CONTACTS_DONE_KEY, true)
        assertTrue(ContactBookPreferences(db, migrationScope = backgroundScope).iconVisible.value)
        runCurrent()
        assertEquals(1, db.keyValue.selectByKey(ContactBookPreferences.ICON_VISIBLE_KEY)?.data_?.single()?.toInt())

        val hiddenAfterTheEarlierStep = db()
        hiddenAfterTheEarlierStep.store(callsEnabledKey, true)
        hiddenAfterTheEarlierStep.store(BottomBarDefaultsMigration.CONTACTS_DONE_KEY, true)
        hiddenAfterTheEarlierStep.store(ContactBookPreferences.ICON_VISIBLE_KEY, false)
        assertFalse(ContactBookPreferences(hiddenAfterTheEarlierStep, migrationScope = backgroundScope).iconVisible.value)
    }

    @Test
    fun contactsStaysHiddenWhenCallsIconWasHiddenOrNeverEnabled() = runTest {
        val iconHidden = db()
        iconHidden.store(callsEnabledKey, true)
        iconHidden.store(callsIconKey, false)
        iconHidden.store(ContactBookPreferences.ICON_VISIBLE_KEY, false)
        assertFalse(ContactBookPreferences(iconHidden, migrationScope = backgroundScope).iconVisible.value)

        val neverEnabled = db()
        neverEnabled.store(ContactBookPreferences.ICON_VISIBLE_KEY, false)
        assertFalse(ContactBookPreferences(neverEnabled, migrationScope = backgroundScope).iconVisible.value)
        runCurrent()
        assertFalse(ContactBookPreferences(neverEnabled).iconVisible.value)
    }

    @Test
    fun onceDoneHidingContactsStaysHiddenEvenWithCallsEnabled() = runTest {
        val db = db()
        assertFalse(ContactBookPreferences(db, migrationScope = backgroundScope).iconVisible.value)
        runCurrent()
        ContactBookPreferences(db).setIconVisible(true)
        db.store(callsEnabledKey, true)
        ContactBookPreferences(db).setIconVisible(false)
        assertFalse(ContactBookPreferences(db, migrationScope = backgroundScope).iconVisible.value)
        runCurrent()
        assertFalse(ContactBookPreferences(db).iconVisible.value)
    }

    @Test
    fun anExplicitChoiceKeepsItsAppWhateverTheDefault() = runTest {
        val db = db()
        db.store(MomentsPreferences.ICON_VISIBLE_KEY, true)
        db.store(ContactBookPreferences.ICON_VISIBLE_KEY, true)
        db.store(PhotobasePreferences.ICON_VISIBLE_KEY, false)
        db.store(VaultPreferences.ICON_VISIBLE_KEY, false)
        db.store(FilesyncPreferences.ICON_VISIBLE_KEY, false)
        assertEquals(listOf(Route.ChatList, Route.Feed, Route.Moments, Route.ContactBook, Route.Home), routes(db))
    }
}
