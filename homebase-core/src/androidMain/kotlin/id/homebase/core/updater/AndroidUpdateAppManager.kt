package id.homebase.core.updater

import android.content.Context
import co.touchlab.kermit.Logger
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.gms.tasks.Task
import com.google.android.play.core.install.model.ActivityResult
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import com.google.android.play.core.ktx.requestAppUpdateInfo
import id.homebase.api.ActivityProvider
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

class AndroidUpdateAppManager(
    private val context: Context
): UpdateAppManager {
    override val minimumBuildPlatform = "android".takeIf { context.packageName == "id.homebase.feed" }
    override val downloadPageUrl = "https://play.google.com/store/apps/details?id=${context.packageName}"

    private val appUpdateManager by lazy {
        AppUpdateManagerFactory.create(context)
    }

    override suspend fun checkForUpdate(): UpdateAppModel {
        return try {
            val appUpdateInfo = appUpdateManager.requestAppUpdateInfo()

            val updateAvailable = appUpdateInfo.isUnderWay || appUpdateInfo.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE && (
                    appUpdateInfo.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) ||
                            appUpdateInfo.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)
                    )

            Logger.i { "Update check: available=$updateAvailable, availableVersionCode=${appUpdateInfo.availableVersionCode()}" }

            UpdateAppModel(
                updateAvailable = updateAvailable,
                canUpdate = true,
                versionName = appUpdateInfo.availableVersionCode().toString(),
                error = null
            )
        } catch (e: Exception) {
            Logger.e(e) { "Error checking for updates: ${e.message}" }
            UpdateAppModel(
                updateAvailable = false,
                canUpdate = false,
                error = UpdateAppError.UNKNOWN_ERROR,
            )
        }
    }

    override suspend fun downloadUpdate(): UpdateResult {
        return try {
            val activity = ActivityProvider.getActivity()
            if (activity == null) {
                Logger.w { "Activity not available for update" }
                return UpdateResult.Error(UpdateAppError.UNKNOWN_ERROR)
            }

            val appUpdateInfo = appUpdateManager.requestAppUpdateInfo()

            if (!appUpdateInfo.isUnderWay && appUpdateInfo.updateAvailability() != UpdateAvailability.UPDATE_AVAILABLE) {
                Logger.i { "No update available" }
                return UpdateResult.NoUpdateAvailable
            }

            if (appUpdateInfo.installStatus() == InstallStatus.DOWNLOADED) {
                withTimeoutOrNull(REFUSED_WITHIN) { appUpdateManager.completeUpdate().result() }
                return UpdateResult.Started
            }

            // Prefer immediate update for critical updates, fall back to flexible
            val updateType = when {
                appUpdateInfo.isUnderWay || appUpdateInfo.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) -> AppUpdateType.IMMEDIATE
                appUpdateInfo.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) -> AppUpdateType.FLEXIBLE
                else -> {
                    Logger.w { "No allowed update type" }
                    return UpdateResult.NoUpdateAvailable
                }
            }

            val flow = appUpdateManager.startUpdateFlow(
                appUpdateInfo,
                activity,
                AppUpdateOptions.defaultOptions(updateType)
            )

            // A refusal comes at once. Play's screen can stay open for long, and its answer can get lost with the activity.
            val result = withTimeoutOrNull(REFUSED_WITHIN) { flow.result() }
            if (result == ActivityResult.RESULT_IN_APP_UPDATE_FAILED) {
                Logger.w { "Play couldn't start the update" }
                return UpdateResult.Error(UpdateAppError.UNKNOWN_ERROR)
            }

            Logger.d { "Update flow started with type=$updateType" }
            UpdateResult.Started
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(e) { "Error starting update: ${e.message}" }
            UpdateResult.Error(UpdateAppError.UNKNOWN_ERROR)
        }
    }
}

private val REFUSED_WITHIN = 5.seconds

private suspend fun <T> Task<T>.result(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { continuation.resume(it) }
    addOnFailureListener { continuation.resumeWithException(it) }
    addOnCanceledListener { continuation.cancel() }
}

// Started but left before it finished: Play asks the app to start it again.
private val AppUpdateInfo.isUnderWay: Boolean
    get() = updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS
