package id.homebase.api.file

import co.touchlab.kermit.Logger

/**
 * Deletes only what earlier processes left: this one may still be using what it wrote since [processStartEpochMs].
 */
class StartupCacheSweep(private val fileOperationsProvider: FileOperationsProvider) {
    /** Every process start, background wakes included: cleartext copies of encrypted files must not wait for an app open. */
    fun sweepPlaintextTemps(processStartEpochMs: Long) = guarded {
        val cacheDir = fileOperationsProvider.getCacheDirectory()
        sweepShareOutbound(cacheDir, olderThanEpochMs = processStartEpochMs)
        sweepViewOnceTemps(cacheDir, olderThanEpochMs = processStartEpochMs)
    }

    /** The rest of the cache, after the app comes to the foreground. Decided by name: sizing would walk every file. */
    fun sweepUntracked(processStartEpochMs: Long) = guarded {
        val cacheDir = fileOperationsProvider.getCacheDirectory()
        CacheSweeper.sweepUntracked(CacheAudit.audit(cacheDir, measureSizes = false), olderThanEpochMs = processStartEpochMs)
    }

    private inline fun guarded(sweep: () -> Unit) {
        runCatching(sweep).onFailure { Logger.w(tag = "CacheAudit", throwable = it) { "startup cache sweep failed" } }
    }
}
