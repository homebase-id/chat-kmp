package id.homebase.core

import co.touchlab.kermit.Logger
import id.homebase.api.coroutines.supervisedScope
import id.homebase.api.file.StartupCacheSweep
import id.homebase.api.sync.database.DatabaseDriverFactory
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.youauth.ChatGrantTrim
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.core.auth.AuthConnectionCoordinator
import id.homebase.core.crash.CrashReporting
import id.homebase.core.location.tracking.LocationTrackingCoordinator
import id.homebase.core.logging.StartupLogger
import id.homebase.core.notifications.NotificationService
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.startup.ForegroundSession
import id.homebase.core.util.PlatformInfo
import chat_kmp.homebase_common.BuildConfig
import id.homebase.core.di.allModules
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.dsl.KoinAppDeclaration
import org.koin.mp.KoinPlatformTools
import kotlin.time.TimeSource
import org.koin.core.context.startKoin as koinStart

// Koin before the database on every platform: iOS can launch before the first unlock, so nothing built at Koin start
// may touch it (AppStartupKoinTest). Main thread only.
object AppStartup {
    private var koinStarted = false
    private val database = DatabaseStartGate()
    private var started = false
    private val afterStart = mutableListOf<() -> Unit>()
    private val processStartEpochMs = Clock.System.now().toEpochMilliseconds()

    val isDatabaseOpen: Boolean get() = database.isOpen

    fun startKoin(platform: KoinAppDeclaration = {}) {
        if (koinStarted) return
        koinStarted = true
        koinStart {
            platform()
            modules(allModules)
        }
        val koin = KoinPlatformTools.defaultContext().get()
        // Every process, background wakes included; resolved per call, so Koin start builds nothing.
        ZkKeyStore.useServer(
            fetchGrant = { isRecentFine ->
                val server = koin.get<SecurityContextProvider>()
                val recent = if (isRecentFine) server.recentSecurityContext() else null
                (recent ?: server.readSecurityContext()).also(koin.get<ChatGrantTrim>()::trim)
            },
            resync = { koin.get<DriveSyncManager>().resyncDriveLater(it) },
        )
        val info = koin.get<PlatformInfo>()
        StartupLogger.logAppStartupInfo(info.versionName, info.versionCode, BuildConfig.APP_BUILD_TIME)
        val sweep = koin.get<StartupCacheSweep>()
        CoroutineScope(Dispatchers.Default).launch {
            sweep.sweepPlaintextTemps(processStartEpochMs)
            koin.get<ShareContentProcessor>().sweepUnreferencedShares(processStartEpochMs)
        }
        // After the startup header: it may log the post-mortem of the process before.
        koin.get<ForegroundSession>().apply {
            oncePerProcess("cache sweep") { sweep.sweepUntracked(processStartEpochMs) }
            start()
        }
    }

    /** False while the database can't be read yet: the platform tries again when that may have changed. */
    suspend fun openDatabase(factory: DatabaseDriverFactory): Boolean = database.tryOpen(opener(factory))

    /** For a platform whose database is readable from the start: if it isn't, the cause is thrown as it is. */
    suspend fun openDatabaseNow(factory: DatabaseDriverFactory) = database.open(opener(factory))

    fun whenDatabaseOpen(block: () -> Unit) = database.whenOpen(block)

    /** Every process start, background wakes included, runs this once the database is open; [platform] adds its own. */
    fun afterDatabase(platform: () -> Unit = {}) = whenDatabaseOpen {
        val koin = KoinPlatformTools.defaultContext().get()
        // First and synchronous: an iOS location relaunch needs its CLLocationManager back before the run loop drains.
        // Only where the OS wakes the app for location; elsewhere it would build the location graph for nothing.
        if (koin.get<PlatformInfo>().supportsBackgroundWake) koin.get<LocationTrackingCoordinator>().onProcessStart()
        // On a start that opens the database, pushes and tokens find a listener before any UI.
        koin.get<NotificationService>().startListening()
        // Rows a version before the outbox kept loops out left waiting for each other; can go once those installs have updated.
        supervisedScope("outbox-loops").launch {
            val freed = koin.get<DatabaseManager>().outbox.openLoops()
            if (freed > 0) {
                Logger.i(tag = "AppStartup") { "freed $freed outbox row(s) that waited for each other" }
                koin.get<OutboxSync>().send()
            }
        }
        platform()
        CrashReporting.markStartupComplete()
        started = true
        afterStart.toList().also { afterStart.clear() }.forEach { it() }
    }

    /** Runs [block] once [afterDatabase] has run (at once if it has): a deferred user action shouldn't beat startup. */
    fun whenStarted(block: () -> Unit) {
        if (started) block() else afterStart += block
    }

    // Ends headless mode where the OS starts processes without UI (Android, iOS); elsewhere it only builds AuthCC.
    fun promoteToForeground() = whenDatabaseOpen {
        val koin = KoinPlatformTools.defaultContext().get()
        koin.get<ForegroundSession>().onFirstScreen()
        koin.get<AuthConnectionCoordinator>().promoteToForeground()
    }

    private fun opener(factory: DatabaseDriverFactory): suspend () -> Unit {
        check(koinStarted) { "AppStartup.startKoin first" }
        return {
            val mark = TimeSource.Monotonic.markNow()
            DatabaseManager.initializeWithRecovery(factory)
            Logger.i(tag = "AppStartup") { "database open: ${mark.elapsedNow().inWholeMilliseconds}ms" }
        }
    }
}
