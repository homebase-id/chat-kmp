package id.homebase.core.ui.screens.location.history

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.client.location.LocationPreviewProvider
import id.homebase.api.sync.database.BufferedLocationPoint
import id.homebase.core.util.formatTime
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class DayPlaybackMapDayStepTest {

    @BeforeTest
    fun startDi() {
        startKoin {
            modules(module { single { LocationPreviewProvider(HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) })) } })
        }
    }

    @AfterTest
    fun stopDi() = stopKoin()

    private val hour = 60 * 60_000L
    private val dayA = 1_700_000_000_000L
    private val dayB = dayA + 24 * hour

    private fun day(startMs: Long, fromHour: Int) = listOf(
        DeviceTrace(
            deviceId = Uuid.parse("00000000-0000-0000-0000-000000000001"),
            segments = listOf(
                (0..4).map { i ->
                    BufferedLocationPoint(
                        t = startMs + fromHour * hour + i * 60_000L,
                        lat = 52.0 + 0.001 * i,
                        lon = 13.0,
                        acc = 10.0,
                        src = "gps",
                        fg = true,
                    )
                },
            ),
        ),
    )

    private fun time(ms: Long) = formatTime(Instant.fromEpochMilliseconds(ms))

    // The view model moves to the new day before its traces load, so for a moment the old day's traces sit
    // under the new dayStartMs.
    @Test
    fun steppingFromADayWithDataToAnotherPlaysTheNewDay() = runComposeUiTest {
        val tracesA = day(dayA, fromHour = 9)
        val tracesB = day(dayB, fromHour = 15)
        var dayStartMs by mutableStateOf(dayA)
        var traces by mutableStateOf(tracesA)
        var isLoading by mutableStateOf(false)
        setContent {
            DayPlaybackMap(traces = traces, dayStartMs = dayStartMs, showMapTiles = false, isLoading = isLoading)
        }
        waitForIdle()
        onNodeWithText(time(tracesA.single().segments.single().last().t)).assertExists()

        dayStartMs = dayB
        isLoading = true
        waitForIdle()
        traces = tracesB
        isLoading = false
        waitForIdle()

        onNodeWithText(time(tracesB.single().segments.single().last().t)).assertExists()
    }

    // Stepping back before the other day loads: the reloaded traces equal the ones already shown.
    @Test
    fun steppingAwayAndBackBeforeTheOtherDayLoadsPlaysTheDay() = runComposeUiTest {
        val tracesA = day(dayA, fromHour = 9)
        var dayStartMs by mutableStateOf(dayA)
        var traces by mutableStateOf(tracesA)
        var isLoading by mutableStateOf(false)
        setContent {
            DayPlaybackMap(traces = traces, dayStartMs = dayStartMs, showMapTiles = false, isLoading = isLoading)
        }
        waitForIdle()

        dayStartMs = dayB
        isLoading = true
        waitForIdle()
        dayStartMs = dayA
        waitForIdle()
        traces = day(dayA, fromHour = 9)
        isLoading = false
        waitForIdle()

        onNodeWithText(time(tracesA.single().segments.single().last().t)).assertExists()
    }

    // A drag held through the load: the auto-play must not take the clock from under the finger.
    @Test
    fun scrubbingWhileTheDayReloadsKeepsTheScrubbedTime() = runComposeUiTest {
        val tracesA = day(dayA, fromHour = 9)
        var dayStartMs by mutableStateOf(dayA)
        var traces by mutableStateOf(tracesA)
        var isLoading by mutableStateOf(false)
        setContent {
            DayPlaybackMap(traces = traces, dayStartMs = dayStartMs, showMapTiles = false, isLoading = isLoading)
        }
        waitForIdle()

        dayStartMs = dayB
        isLoading = true
        waitForIdle()
        dayStartMs = dayA
        waitForIdle()
        val slider = onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        slider.performTouchInput {
            down(center)
            moveTo(center + Offset(100f, 0f))
        }
        waitForIdle()
        fun sliderValue() = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        val scrubbed = sliderValue()
        assertTrue(scrubbed > 0f)
        traces = day(dayA, fromHour = 9)
        isLoading = false
        waitForIdle()

        assertEquals(scrubbed, sliderValue())
    }
}
