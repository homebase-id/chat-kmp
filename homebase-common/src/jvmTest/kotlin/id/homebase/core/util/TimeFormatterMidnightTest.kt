package id.homebase.core.util

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@OptIn(ExperimentalTestApi::class)
class TimeFormatterMidnightTest {

    private class FakeClock(var instant: Instant) : Clock {
        override fun now() = instant
    }

    @Test
    fun labelsMoveToYesterdayWhenTheDayChanges() = runComposeUiTest {
        val zone = TimeZone.currentSystemDefault()
        val day = LocalDate(2026, 12, 24)
        val sent = LocalDateTime(day.year, day.month, day.day, 1, 35).toInstant(zone)
        val clock = FakeClock(LocalDateTime(day.year, day.month, day.day, 23, 59, 30).toInstant(zone))

        setContent {
            CompositionLocalProvider(LocalClock provides clock) {
                Text(formatTimestamp(sent))
            }
        }
        onNodeWithText(formatTime(sent)).assertExists()

        clock.instant += 1.minutes
        mainClock.advanceTimeBy(61.seconds.inWholeMilliseconds)

        onNodeWithText("Yesterday").assertExists()
    }

    @Test
    fun aTickThatLeavesTheLabelAloneDoesNotRecomposeTheCaller() = runComposeUiTest {
        val zone = TimeZone.currentSystemDefault()
        val sent = LocalDateTime(2026, 12, 21, 9, 0).toInstant(zone)
        val clock = FakeClock(LocalDateTime(2026, 12, 24, 12, 0, 30).toInstant(zone))
        var compositions = 0

        @Composable
        fun Row() {
            SideEffect { compositions++ }
            Text(formatTimestamp(sent))
        }
        setContent { CompositionLocalProvider(LocalClock provides clock) { Row() } }
        waitForIdle()
        val before = compositions

        clock.instant += 1.minutes
        mainClock.advanceTimeBy(61.seconds.inWholeMilliseconds)
        waitForIdle()

        assertEquals(before, compositions)
    }
}
