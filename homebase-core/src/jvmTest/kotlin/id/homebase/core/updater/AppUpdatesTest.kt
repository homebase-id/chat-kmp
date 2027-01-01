package id.homebase.core.updater

import id.homebase.api.storage.SharedPreferences
import id.homebase.core.util.PlatformInfo
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import java.io.File
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class AppUpdatesTest {
    private var now = Instant.fromEpochMilliseconds(1_800_000_000_000)
    private val clock = object : Clock {
        override fun now() = now
    }
    private var installed = "1.4.100"
    private var store = UpdateAppModel(updateAvailable = true, canUpdate = true, versionName = "1.4.200")
    private var platform: String? = "desktop"
    private var file: () -> String = { """{"android":0,"ios":0,"desktop":0}""" }
        set(value) {
            field = value
            updates = appUpdates()
        }
    private var status = HttpStatusCode.OK
    private val asked = mutableListOf<String>()
    private var answers = CompletableDeferred(Unit)
    private var storeAnswers = CompletableDeferred(Unit)

    private val manager = object : UpdateAppManager {
        override val minimumBuildPlatform get() = platform
        override val downloadPageUrl = "https://example.com"
        override suspend fun checkForUpdate(): UpdateAppModel {
            val answer = store
            return try {
                storeAnswers.await()
                answer
            } catch (e: CancellationException) {
                UpdateAppModel(updateAvailable = false, error = UpdateAppError.UNKNOWN_ERROR)
            }
        }
        override suspend fun downloadUpdate() = UpdateResult.Started
    }
    private val platformInfo = object : PlatformInfo {
        override val versionName get() = installed
        override val versionCode = 1
        override val supportsBackgroundWake = false
    }
    private val http = HttpClient(MockEngine { request ->
        asked += request.url.toString()
        answers.await()
        respond(file(), status)
    })

    private var updates = appUpdates()

    private fun appUpdates() = AppUpdates(manager, MinimumBuilds(http, clock), platformInfo, clock)

    @BeforeTest
    @AfterTest
    fun clear() {
        for (key in listOf(AppUpdates.KEY_BEHIND_VERSION, AppUpdates.KEY_BEHIND_SINCE_MS, AppUpdates.KEY_PAUSED_UNTIL_MS)) SharedPreferences.remove(key)
    }

    private suspend fun promptAfter(wait: Duration = Duration.ZERO): UpdatePrompt {
        now += wait
        updates.check()
        return updates.prompt.value
    }

    @Test
    fun thePromptGrowsTheLongerTheInstallIsBehind() = runBlocking<Unit> {
        assertEquals(UpdatePrompt.Strip, promptAfter())
        assertEquals(UpdatePrompt.Strip, promptAfter(2.days - 1.minutes))
        assertEquals(UpdatePrompt.Card, promptAfter(1.minutes))
        assertEquals(UpdatePrompt.Card, promptAfter(5.days - 1.minutes))
        assertEquals(UpdatePrompt.Dialog, promptAfter(1.minutes))
        assertEquals(UpdatePrompt.Dialog, promptAfter(300.days))
    }

    @Test
    fun laterOnTheCardGivesTheStripForTwoDays() = runBlocking<Unit> {
        promptAfter()
        assertEquals(UpdatePrompt.Card, promptAfter(2.days))
        updates.later()
        assertEquals(UpdatePrompt.Strip, updates.prompt.value)
        assertEquals(UpdatePrompt.Strip, promptAfter(47.hours))
        assertEquals(UpdatePrompt.Card, promptAfter(1.hours))
    }

    @Test
    fun laterOnTheDialogGivesTheStripForADay() = runBlocking<Unit> {
        promptAfter()
        assertEquals(UpdatePrompt.Dialog, promptAfter(7.days))
        updates.later()
        assertEquals(UpdatePrompt.Strip, promptAfter(23.hours))
        assertEquals(UpdatePrompt.Dialog, promptAfter(1.hours))
    }

    @Test
    fun theClockAndLaterSurviveARestart() = runBlocking<Unit> {
        promptAfter()
        updates = appUpdates()
        assertEquals(UpdatePrompt.Dialog, promptAfter(7.days))
        updates.later()
        updates = appUpdates()
        assertEquals(UpdatePrompt.Strip, promptAfter(23.hours))
    }

    @Test
    fun aNewerReleaseDoesNotRestartTheClockButUpdatingDoes() = runBlocking<Unit> {
        promptAfter()
        store = store.copy(versionName = "1.4.300")
        assertEquals(UpdatePrompt.Card, promptAfter(3.days))
        installed = "1.4.250"
        assertEquals(UpdatePrompt.Strip, promptAfter())
        assertEquals(UpdatePrompt.Card, promptAfter(2.days))
    }

    @Test
    fun aStoreThatBrieflyOffersNothingDoesNotRestartTheClock() = runBlocking<Unit> {
        promptAfter()
        val offer = store
        store = UpdateAppModel(updateAvailable = false, canUpdate = true, versionName = "1.4.100")
        assertEquals(UpdatePrompt.None, promptAfter(1.days))
        store = offer
        assertEquals(UpdatePrompt.Card, promptAfter(1.days))
    }

    @Test
    fun aBuildBelowTheMinimumIsRequiredAtOnceAndLaterDoesNothing() = runBlocking<Unit> {
        file = { """{"desktop":150}""" }
        assertEquals(UpdatePrompt.Required, promptAfter())
        updates.later()
        assertEquals(UpdatePrompt.Required, updates.prompt.value)
        assertEquals(listOf(MinimumBuilds.URL), asked)
        installed = "1.4.150"
        assertEquals(UpdatePrompt.Strip, promptAfter())
    }

    @Test
    fun androidsBareVersionCodeCountsAsTheOfferedBuild() = runBlocking<Unit> {
        platform = "android"
        store = store.copy(versionName = "200")
        file = { """{"android":200}""" }
        assertEquals(UpdatePrompt.Required, promptAfter())
    }

    @Test
    fun anInstallThatCannotUpdateItselfIsStillRequired() = runBlocking<Unit> {
        store = store.copy(canUpdate = false)
        assertEquals(UpdatePrompt.None, promptAfter())
        file = { """{"desktop":150}""" }
        assertEquals(UpdatePrompt.Required, promptAfter())
    }

    @Test
    fun nothingIsRequiredThatTheStoreDoesNotOffer() = runBlocking<Unit> {
        file = { """{"desktop":201}""" }
        assertEquals(UpdatePrompt.Strip, promptAfter())
        store = UpdateAppModel(updateAvailable = false, error = UpdateAppError.UNKNOWN_ERROR)
        assertEquals(UpdatePrompt.None, promptAfter())
    }

    @Test
    fun aFileThatCannotBeReadRequiresNothing() = runBlocking<Unit> {
        file = { throw IOException("offline") }
        assertEquals(UpdatePrompt.Strip, promptAfter())
        file = { "<html>" }
        assertEquals(UpdatePrompt.Strip, promptAfter())
        file = { """{"ios":150}""" }
        assertEquals(UpdatePrompt.Strip, promptAfter())
        file = { """{"desktop":150}""" }
        status = HttpStatusCode.NotFound
        assertEquals(UpdatePrompt.Strip, promptAfter())
    }

    @Test
    fun thePromptDoesNotWaitForTheFileAndARequiredOneStaysUpWhileItIsAsked() = runBlocking<Unit> {
        file = { """{"desktop":150}""" }
        answers = CompletableDeferred()
        val first = launch { updates.check() }
        updates.latest.filterNotNull().first()
        assertEquals(UpdatePrompt.Strip, updates.prompt.value)
        answers.complete(Unit)
        first.join()
        assertEquals(UpdatePrompt.Required, updates.prompt.value)

        now += 6.minutes
        answers = CompletableDeferred()
        val second = launch { updates.check() }
        while (asked.size < 2) kotlinx.coroutines.yield()
        assertEquals(UpdatePrompt.Required, updates.prompt.value)
        answers.complete(Unit)
        second.join()
        assertEquals(UpdatePrompt.Required, updates.prompt.value)
    }

    @Test
    fun laterTappedWhileTheFileIsAskedForIsKept() = runBlocking<Unit> {
        promptAfter()
        now += 7.days
        answers = CompletableDeferred()
        val check = launch { updates.check() }
        while (asked.size < 2) kotlinx.coroutines.yield()
        assertEquals(UpdatePrompt.Dialog, updates.prompt.value)
        updates.later()
        answers.complete(Unit)
        check.join()
        assertEquals(UpdatePrompt.Strip, updates.prompt.value)
    }

    @Test
    fun aCancelledCheckLeavesThePromptAlone() = runBlocking<Unit> {
        promptAfter()
        assertEquals(UpdatePrompt.Dialog, promptAfter(7.days))
        storeAnswers = CompletableDeferred()
        launch(start = CoroutineStart.UNDISPATCHED) { updates.check() }.cancelAndJoin()
        assertEquals(UpdatePrompt.Dialog, updates.prompt.value)
        assertEquals(true, updates.latest.value?.updateAvailable)
    }

    @Test
    fun anOlderCheckThatEndsLastDoesNotReplaceANewerAnswer() = runBlocking<Unit> {
        file = { """{"desktop":150}""" }
        val slow = CompletableDeferred<Unit>()
        storeAnswers = slow
        val offer = store
        store = UpdateAppModel(updateAvailable = false, error = UpdateAppError.UNKNOWN_ERROR)
        val older = launch(start = CoroutineStart.UNDISPATCHED) { updates.check() }
        store = offer
        storeAnswers = CompletableDeferred(Unit)
        assertEquals(UpdatePrompt.Required, promptAfter())
        slow.complete(Unit)
        older.join()
        assertEquals(UpdatePrompt.Required, updates.prompt.value)
    }

    @Test
    fun theFileIsAskedForAgainOnceItIsFiveMinutesOld() = runBlocking<Unit> {
        promptAfter()
        promptAfter(5.minutes)
        assertEquals(1, asked.size)
        promptAfter(1.minutes)
        assertEquals(2, asked.size)
    }

    @Test
    fun aBuildTheFileDoesNotCoverNeverAsks() = runBlocking<Unit> {
        platform = null
        file = { """{"desktop":150}""" }
        assertEquals(UpdatePrompt.Strip, promptAfter())
        assertEquals(emptyList(), asked)
    }

    @Test
    fun theFileInTheRepoNamesEveryPlatform() {
        val root = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").exists() }
        val path = MinimumBuilds.URL.substringAfter("/main/")
        assertEquals(setOf("android", "ios", "desktop"), parseMinimumBuilds(File(root, path).readText()).keys)
    }
}
