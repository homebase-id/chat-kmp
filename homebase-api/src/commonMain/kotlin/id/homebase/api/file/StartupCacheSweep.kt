package id.homebase.api.file

import co.touchlab.kermit.Logger

/**
 * Once per process, after the app comes to the foreground: the share and view-once temps, then the untracked cache
 * entries. Only what earlier processes left: this one may still be using what it wrote.
 */
class StartupCacheSweep(private val fileOperationsProvider: FileOperationsProvider) {
    fun sweep(processStartEpochMs: Long) {
        val cacheDir = fileOperationsProvider.getCacheDirectory()
        runCatching {
            sweepShareOutbound(cacheDir, olderThanEpochMs = processStartEpochMs)
            sweepViewOnceTemps(cacheDir, olderThanEpochMs = processStartEpochMs)
            // Deciding by name needs one listing, while sizing walks every cached file. Storage settings measures.
            CacheSweeper.sweepUntracked(CacheAudit.audit(cacheDir, measureSizes = false), olderThanEpochMs = processStartEpochMs)
        }.onFailure {
            Logger.w(tag = "CacheAudit", throwable = it) { "startup cache sweep failed" }
        }
    }
}
