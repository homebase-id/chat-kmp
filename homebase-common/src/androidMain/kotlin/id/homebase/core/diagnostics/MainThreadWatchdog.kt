package id.homebase.core.diagnostics

import android.os.Looper
import android.os.Process
import android.os.SystemClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

/**
 * Android stack capture for [MainThreadWatchdog]: snapshots the main `Looper` thread.
 *
 * The watchdog loop itself now lives in commonMain; this only provides the platform-specific
 * stack grab. Captured ~1s before the OS ANR cutoff so the frames are usable
 * (deobfuscated-on-mapping) instead of the input-dispatcher-level R8 frames the system crash dump
 * lands after the kill.
 */
actual fun captureMainThreadStackTrace(maxFrames: Int): String? {
    val stack = Looper.getMainLooper().thread.stackTrace
    return buildString {
        stack.take(maxFrames).forEach { appendLine("    at $it") }
    }
}

/** `elapsedRealtime` keeps counting through deep sleep and through an app-freezer suspension. */
internal actual fun captureProcessTimes(): ProcessTimes? = ProcessTimes(
    cpuMs = Process.getElapsedCpuTime(),
    continuousMs = SystemClock.elapsedRealtime(),
)

internal actual fun createWatchdogDispatcher(): CoroutineDispatcher =
    Executors.newSingleThreadExecutor { Thread(it, "MainThreadWatchdog").apply { isDaemon = true } }
        .asCoroutineDispatcher()

internal actual fun currentThreadName(): String = Thread.currentThread().name.ifBlank { "unnamed" }

actual val mainThreadWatchdogWorks: Boolean = true
