/*
 * iOS-only — despite the platform-neutral filename.
 *
 * Lives in `homebase-core/src/nativeMain/` because iOS's app shell is Swift
 * (`iosApp/`) rather than its own Kotlin module — there's no `iosApp` Kotlin
 * counterpart to Android's `androidApp/` Gradle module, so the Kotlin entry
 * point Swift calls into has to live in this multiplatform module's iOS
 * source set. The `nativeMain` source set in this project is wired to
 * iOS targets only (per CLAUDE.md "KMP Source Set Convention").
 *
 * Swift entry: `iosApp/iosApp/ContentView.swift` ->
 * `MainViewControllerKt.MainViewController()` (the wrapper class name comes
 * from this file's name, so renaming the file requires updating Swift).
 */
package id.homebase.core

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.window.ComposeUIViewController
import chat_kmp.homebase_common.BuildConfig
import co.touchlab.kermit.Logger
import id.homebase.api.sync.database.DatabaseDriverFactory
import id.homebase.core.diagnostics.ProcessHeartbeat
import id.homebase.core.diagnostics.installGpuTextDiagnostics
import id.homebase.core.diagnostics.installIosMemoryDiagnostics
import id.homebase.core.crash.CrashMetadata
import id.homebase.core.crash.CrashReporting
import id.homebase.core.logging.LoggerConfig
import id.homebase.core.logging.setErrorCollectionEnabled
import id.homebase.core.logging.setupIOSCrashHandler
import id.homebase.core.location.tracking.observeAppForeground
import id.homebase.core.notifications.NotificationEntry
import id.homebase.core.notifications.NotificationService
import id.homebase.core.settings.UserPreferencesHelper
import id.homebase.core.share.IncomingLinks
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import kotlinx.cinterop.ExperimentalForeignApi
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.runBlocking
import kotlinx.io.files.Path
import platform.Foundation.NSBundle
import platform.UIKit.UIDevice
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.darwin.NSObjectProtocol
import platform.Foundation.NSUserDomainMask
import platform.UIKit.UIViewController

private var appInitialized = false
private var crashHandlingInstalled = false

@OptIn(ExperimentalForeignApi::class)
private fun buildIosCrashMetadata(): CrashMetadata {
    val info = NSBundle.mainBundle.infoDictionary
    val version = info?.get("CFBundleShortVersionString") as? String ?: "?"
    val build = info?.get("CFBundleVersion") as? String ?: "?"
    val device = UIDevice.currentDevice
    return CrashMetadata(
        appVersion = "$version ($build)",
        buildType = "ios",
        platform = "${device.systemName} ${device.systemVersion}",
        device = device.model,
        buildTime = BuildConfig.APP_BUILD_TIME,
    )
}

/** Idempotent: installs CrashReporting + the iOS crash hooks. No Koin/DB. */
@OptIn(ExperimentalForeignApi::class)
private fun installCrashReportingAndHandlers() {
    if (crashHandlingInstalled) return
    crashHandlingInstalled = true
    CrashReporting.install(buildIosCrashMetadata(), getLogDirectory())
    setupIOSCrashHandler()
}

/**
 * Swift calls this FIRST in didFinishLaunching (before initializeApp): arms crash
 * handling (no Koin/DB) and returns the path of a pending crash report from the
 * previous run, or null.
 */
@OptIn(ExperimentalForeignApi::class)
fun armCrashHandlingAndCheckPending(): String? {
    installCrashReportingAndHandlers()
    return CrashReporting.beginLaunchCheckRecovery()?.toString()
}

/** Swift calls this when the user taps Continue on the recovery screen. */
fun clearPendingCrash() {
    CrashReporting.clearPending()
}

/**
 * Run all heavy initialization (Koin, logging, crash reporting, database) outside
 * [MainViewController] so the main-thread run-loop is free to process CoreText / Metal
 * callbacks before the first Compose frame is rendered.
 *
 * Call from `AppDelegate.didFinishLaunchingWithOptions` — idempotent. Before the first unlock the
 * database can't be opened, so the work that needs it waits for protected data instead of crashing.
 */
@OptIn(ExperimentalForeignApi::class)
fun initializeApp() {
    if (!appInitialized) {
        appInitialized = true
        initializeBeforeDatabase()
    }
    if (!runBlocking { AppStartup.openDatabase(DatabaseDriverFactory()) }) retryWhenProtectedDataAvailable()
}

/** Swift skips background work that needs the database while this is false. */
fun isDatabaseOpen(): Boolean = AppStartup.isDatabaseOpen

/** For Swift: runs [block] once startup's after-database work is done (at once if it is). Main thread. */
fun whenStarted(block: () -> Unit) = AppStartup.whenStarted(block)

/** For Swift: a push that arrived while the database was shut is shown and synced once startup has run. Main thread. */
fun onPushArrivedBeforeDatabase(title: String?, body: String?, data: Map<String, String>) =
    AppStartup.whenStarted { NotificationEntry.fromKoin().onPushArrivedAsync(title, body, data) {} }

// Koin is resolved inside the block: with a crash report pending, Swift defers initializeApp.
fun handleIncomingLink(url: String) = AppStartup.whenStarted {
    KoinPlatformTools.defaultContext().get().get<IncomingLinks>().handle(url)
}

private var protectedDataObserver: NSObjectProtocol? = null

/** Before the first unlock the database can't be read: open it once protected data is available. */
private fun retryWhenProtectedDataAvailable() {
    if (protectedDataObserver != null) return
    protectedDataObserver = NSNotificationCenter.defaultCenter.addObserverForName(
        name = UIApplicationProtectedDataDidBecomeAvailable,
        `object` = null,
        queue = NSOperationQueue.mainQueue,
    ) { _ -> initializeApp() }
    // It may have become available between the failed open and registering.
    if (UIApplication.sharedApplication.isProtectedDataAvailable()) initializeApp()
}

@OptIn(ExperimentalForeignApi::class)
private fun initializeBeforeDatabase() {
    // Arm crash handling as the VERY FIRST step — even before Koin/DB — so
    // an init-time crash gets a written report even if Swift didn't arm first.
    installCrashReportingAndHandlers()

    val startMark = kotlin.time.TimeSource.Monotonic.markNow()

    try {
        LoggerConfig.initialize(logDirectory = getLogDirectory())
    } catch (e: Exception) {
        Logger.e(throwable = e, tag = "MainViewController") { "Failed to initialize file logging" }
    }
    Logger.i(tag = "TextRendering") { "initializeApp() started" }

    val koinMark = kotlin.time.TimeSource.Monotonic.markNow()
    // The heartbeat is the cross-process half of the watchdog (VisibleWatchdog): a freeze the user force-quits out of
    // can only be reported by the NEXT launch, and the foreground flag keeps a routine OS suspension from looking like
    // one (#1491).
    val heartbeat = ProcessHeartbeat(Path(getLogDirectory(), "heartbeat"))
    AppStartup.startKoin { modules(module { single { heartbeat } }) }
    Logger.i(tag = "TextRendering") { "Koin init: ${koinMark.elapsedNow().inWholeMilliseconds}ms" }

    // Configure Crashlytics based on user preference
    // Note: Koin must be initialized before accessing UserPreferences
    setErrorCollectionEnabled(UserPreferencesHelper.errorCollectionEnabled)

    observeAppForeground { heartbeat.setForeground(it) }

    // Memory context attached to a MainThreadWatchdog stall breadcrumb (see MemoryDiagnostics).
    installIosMemoryDiagnostics()

    // Field instrumentation for the intermittent iOS blank-text bug (stale GPU glyph atlas). Logs a
    // ColdStart snapshot now and observes foreground-after-idle + memory warnings — the moments it
    // strikes — so a user-reported recurrence can be diagnosed from homebase.log. See
    // GpuTextDiagnostics / BLANK_TEXT_INVESTIGATION.md.
    installGpuTextDiagnostics()

    AppStartup.afterDatabase { initializeAfterDatabase(startMark) }
}

private fun initializeAfterDatabase(startMark: kotlin.time.TimeSource.Monotonic.ValueTimeMark) {
    protectedDataObserver?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
    protectedDataObserver = null

    id.homebase.core.calling.startAppleCallCoordinator()
    // iOS still registers on background launches too; moving it to the foreground only is listed for later.
    KoinPlatformTools.defaultContext().get().get<NotificationService>().registerCurrentToken()

    Logger.i(tag = "TextRendering") { "initializeApp() total: ${startMark.elapsedNow().inWholeMilliseconds}ms" }
}

@OptIn(ExperimentalForeignApi::class, ExperimentalFoundationApi::class)
fun MainViewController(): UIViewController {
    initializeApp()
    // Off by default on iOS; the old menu renders only built-in actions and drops custom items.
    ComposeFoundationFlags.isNewContextMenuEnabled = true
    // Promote AuthCC out of headless mode — this is the iOS analogue of
    // Android's MainActivity.onCreate: it fires only when SwiftUI actually
    // presents the UI (ContentView.body builds ComposeView, which calls
    // makeUIViewController). FCM background-fetch wake-ups don't reach
    // here, so headless work stays headless. Idempotent. See
    // AuthConnectionCoordinator.promoteToForeground.
    val databaseOpen = mutableStateOf(false)
    AppStartup.promoteToForeground()
    AppStartup.whenDatabaseOpen { databaseOpen.value = true }
    val controller = ComposeUIViewController { if (databaseOpen.value) App() }
    MainViewControllerRef.instance = controller
    return controller
}

@OptIn(ExperimentalForeignApi::class)
private fun getLogDirectory(): Path {
    val documentDirectory = NSFileManager.defaultManager.URLForDirectory(
        directory = NSDocumentDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = true,
        error = null
    )?.path ?: ""

    val logsPath = "$documentDirectory/logs"
    val fileManager = NSFileManager.defaultManager
    if (!fileManager.fileExistsAtPath(logsPath)) {
        fileManager.createDirectoryAtPath(
            path = logsPath,
            withIntermediateDirectories = true,
            attributes = null,
            error = null
        )
    }
    return Path(logsPath)
}
