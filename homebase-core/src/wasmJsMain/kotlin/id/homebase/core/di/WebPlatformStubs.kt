package id.homebase.core.di

import id.homebase.chat.dice.ShakeDetector
import id.homebase.chat.dice.ShakeEvent
import id.homebase.core.gallery.GalleryImage
import id.homebase.core.gallery.PlatformGalleryManager
import id.homebase.core.updater.UpdateAppManager
import id.homebase.core.updater.UpdateAppModel
import id.homebase.core.updater.UpdateResult
import id.homebase.core.util.PlatformInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Web stubs for platform capabilities that don't have a browser implementation yet (gallery
 * access, native updates, shake detection, on-disk DB size). They exist so the Koin graph the
 * view models depend on resolves on wasmJs; the features are simply inert on web.
 */

internal class WebUpdateAppManager : UpdateAppManager {
    override val minimumBuildPlatform: String? = null
    override val downloadPageUrl: String? = null
    override suspend fun checkForUpdate(): UpdateAppModel = UpdateAppModel(updateAvailable = false)
    override suspend fun downloadUpdate(): UpdateResult = UpdateResult.Unsupported
}

internal class WebGalleryManager : PlatformGalleryManager {
    // The browser has no system photo gallery to enumerate; attachments come via file pickers.
    override suspend fun fetchGalleryImages(limit: Int): List<GalleryImage> = emptyList()
}

/** The Koin property webApp's start sets to its build's version. */
const val WEB_VERSION_PROPERTY = "webVersionName"

internal class WebPlatformInfo(override val versionName: String) : PlatformInfo {
    override val versionCode: Int = 1

    // The browser tab has no OS background-wake — it only runs while open.
    override val supportsBackgroundWake: Boolean = false
}

internal class WebShakeDetector : ShakeDetector {
    override val isAvailable: Boolean = false
    override fun events(): Flow<ShakeEvent> = emptyFlow()
}
