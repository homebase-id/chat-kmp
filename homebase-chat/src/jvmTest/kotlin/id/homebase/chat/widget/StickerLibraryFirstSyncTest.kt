package id.homebase.chat.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.FailureKind
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.FirstSync
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OdinDatabase
import id.homebase.chat.conversationlist.ConversationListUiAction
import id.homebase.chat.conversationlist.MessageListUiState
import id.homebase.chat.conversationlist.StickerHandler
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.sticker.StickerService
import id.homebase.chat.services.sticker.StickerStream
import id.homebase.core.config.stickerLabeledDrive
import id.homebase.core.sync.OptionalDriveActivation
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.koin.compose.KoinApplication
import org.koin.dsl.koinConfiguration
import org.koin.dsl.module
import sun.misc.Unsafe
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class StickerLibraryFirstSyncTest {
    private inline fun <reified T : Any> unwired(): T =
        (Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe).allocateInstance(T::class.java) as T

    @Test
    fun anEmptyTrayLoadsFailsOrIsEmptyAsTheFirstSyncSays() = runComposeUiTest {
        var loaded by mutableStateOf(false)
        var failure by mutableStateOf<String?>(null)
        var retries = 0
        setContent { MaterialTheme { StickerTray(emptyList(), loaded, {}, {}, {}, failure = failure, onRetry = { retries++ }) } }
        val empty = "No saved stickers yet"
        onAllNodesWithText(empty).assertCountEquals(0)

        loaded = true
        failure = "no luck"
        onNodeWithText("no luck").assertExists()
        onNodeWithText("Try again").performClick()
        runOnIdle { assertEquals(1, retries) }
        onAllNodesWithText(empty).assertCountEquals(0)

        failure = null
        onNodeWithText(empty).assertExists()
    }

    @Test
    fun theStickerTabOpensTheStickersDrive() = runComposeUiTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val db = DatabaseManager({ JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OdinDatabase.Schema.create(it) } })
        val credentials = CredentialsManager()
        val drives = DriveSyncManager(
            DriveQueryProvider(HttpClient(MockEngine { respondOk() }), credentials), credentials, EventBus(), scope, db,
            mandatoryDrives = emptyMap(), syncedOnceOpened = setOf(stickerLabeledDrive.drive.alias),
        )
        val activation = OptionalDriveActivation(drives, unwired(), unwired())
        val stream = StickerStream(db, credentials, EventBus(), scope, activation.firstSync(stickerLabeledDrive))
        val files = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(FileOperationsProvider::class.java)) { _, _, _ -> error("no files here") }
        val service = StickerService(unwired(), unwired(), files as FileOperationsProvider, unwired(), activation, stream)
        runBlocking {
            credentials.setActiveCredentials(ApiCredentials.create(OdinId("test.homebase.id"), "token", SecureByteArray(ByteArray(16))))
            drives.mountDrive(stickerLabeledDrive.drive.alias, "Stickers")
        }
        fun waiting() = drives.driveStatuses.value.getValue(stickerLabeledDrive.drive.alias).waiting
        var shown by mutableStateOf(false)
        setContent {
            KoinApplication(koinConfiguration { modules(module { single { stream }; single { service } }) }) {
                MaterialTheme { if (shown) MyStickerTray({}, {}, {}) }
            }
        }
        waitForIdle()
        assertEquals(true, waiting())

        shown = true
        waitForIdle()
        assertEquals(false, waiting())
        scope.cancel()
    }

    @Test
    fun aTappedStickersSheetOpensTheStickersDrive() {
        var opens = 0
        val uiState = MutableStateFlow(MessageListUiState())
        val handler = StickerHandler(
            CoroutineScope(SupervisorJob()), uiState, {}, { _, _, _ -> }, { null }, { _, _, _ -> null }, { false }, { _, _, _ -> null }, { emptyList() }, {},
            openStickers = { opens++ },
        )
        val message = MessageUiModel(
            id = Uuid.random(), globalTransitId = null, fileId = Uuid.random(), conversationId = Uuid.NIL, content = "", userDate = Instant.fromEpochMilliseconds(0),
            modified = null, created = Instant.fromEpochMilliseconds(0), originalAuthor = null, sender = null, displayName = "", localReadTimestamp = null,
            isDeleted = false, isPendingSend = false, versionTag = Uuid.NIL, messageAppData = MessageAppData(), reactionPreview = null, previewThumbnail = null,
            payloads = null, keyHeader = KeyHeader.empty(), hasMore = false, isStatusMessage = false, messageContent = null, dataType = 0,
        )

        handler.handleShowStickerOptions(ConversationListUiAction.ShowStickerOptions(message, "stk"))

        assertEquals(1, opens)
        assertEquals(message.fileId, uiState.value.stickerOptionsSheet?.sourceFileId)
    }

    @Test
    fun theSheetSaysASavedStickerIsSavedAndNothingElseBeforeItKnows() = runComposeUiTest {
        var saved by mutableStateOf(false)
        var sync by mutableStateOf<FirstSync>(FirstSync.Running)
        var retries = 0
        setContent { MaterialTheme { StickerLibraryRow(saved, sync, onAddToLibrary = {}, onRemoveFromLibrary = {}, onRetryLibrary = { retries++ }) } }
        val add = "Add to my stickers"
        onNodeWithText("Loading...").assertExists()
        onAllNodesWithText(add).assertCountEquals(0)

        sync = FirstSync.Failed(FailureKind.Other)
        onNodeWithText("Couldn't load Stickers.").assertExists()
        onNodeWithText("Try again").performClick()
        runOnIdle { assertEquals(1, retries) }
        onAllNodesWithText(add).assertCountEquals(0)

        saved = true
        onNodeWithText("Remove from my stickers").assertExists()

        saved = false
        sync = FirstSync.Ended
        onNodeWithText(add).assertExists()
    }
}
