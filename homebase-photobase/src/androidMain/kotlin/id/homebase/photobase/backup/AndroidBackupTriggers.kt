package id.homebase.photobase.backup

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import co.touchlab.kermit.Logger
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

class AndroidBackupTriggers(private val context: Context) : BackupTriggers {
    private val workManager get() = WorkManager.getInstance(context)
    private val jobScheduler get() = context.getSystemService(JobScheduler::class.java)
    private val prefs get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun rearm(settings: BackupSettings) {
        if (!settings.enabled) {
            ALL_WORK.forEach(workManager::cancelUniqueWork)
            prefs.edit().remove(ARMED_KEY).apply()
            jobScheduler.cancel(USER_INITIATED_JOB_ID)
            jobScheduler.cancel(LIBRARY_WATCH_JOB_ID)
            cancelBackupStuckNotification(context)
            return
        }
        // Not persistable, so every run and process start re-arms it. Replacing a pending one would forget what it has seen.
        if (jobScheduler.getPendingJob(LIBRARY_WATCH_JOB_ID) == null) watchLibrary()
        followNewRulesWhileWaiting(settings)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            Logger.i(tag = TAG) { "library watch pending reasons=${jobScheduler.getPendingJobReasons(LIBRARY_WATCH_JOB_ID).toList()}" }
        }
        val periodic = PeriodicWorkRequestBuilder<PhotoBackupWorker>(SAFETY_NET_PERIOD.toJavaDuration())
            .setConstraints(constraints(settings))
            .setInputData(triggerData(BackupTrigger.Periodic))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, FIRST_RETRY.inWholeMinutes, TimeUnit.MINUTES)
            .build()
        // UPDATE reschedules both jobs, and rearm runs at every process start: only a change of settings pays for it.
        // KEEP still enqueues the work if it is missing.
        val armed = "$ARMED_SHAPE|${settings.wifiOnly}|${settings.chargingOnly}"
        val policy = if (prefs.getString(ARMED_KEY, null) == armed) ExistingPeriodicWorkPolicy.KEEP else ExistingPeriodicWorkPolicy.UPDATE
        workManager.enqueueUniquePeriodicWork(PERIODIC_WORK, policy, periodic)
        val overnight = PeriodicWorkRequestBuilder<PhotoBackupWorker>(OVERNIGHT_PERIOD.toJavaDuration())
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.UNMETERED)
                    .setRequiresCharging(true)
                    .setRequiresDeviceIdle(true)
                    .build(),
            )
            .setInputData(triggerData(BackupTrigger.Overnight))
            .build()
        workManager.enqueueUniquePeriodicWork(OVERNIGHT_WORK, policy, overnight)
        if (policy == ExistingPeriodicWorkPolicy.UPDATE) prefs.edit().putString(ARMED_KEY, armed).apply()
    }

    private fun triggerData(trigger: BackupTrigger) = workDataOf(PhotoBackupWorker.KEY_TRIGGER to trigger.name)

    override fun onBackupRan(workLeft: Boolean) = cancelBackupStuckNotification(context)

    override suspend fun alertBackupStuck() = postBackupStuckNotification(context)

    // Appended, so a worker continuing itself queues behind its own run; KEEP would see it running and drop this.
    override fun continueSoon(settings: BackupSettings) {
        val waiting = workManager.getWorkInfosForUniqueWork(CONTINUATION_WORK).get().any { it.state == WorkInfo.State.ENQUEUED }
        if (waiting) return
        val request = OneTimeWorkRequestBuilder<PhotoBackupWorker>()
            .setConstraints(constraints(settings))
            .setInputData(triggerData(BackupTrigger.Continuation))
            .build()
        workManager.enqueueUniqueWork(CONTINUATION_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** The watch fires once, so it's armed again first. Appended: a run already going has scanned past this photo. */
    fun onLibraryChanged(settings: BackupSettings) {
        watchLibrary()
        val request = OneTimeWorkRequestBuilder<PhotoBackupWorker>()
            .setConstraints(constraints(settings))
            .setInputData(triggerData(BackupTrigger.MediaChanged))
            .build()
        workManager.enqueueUniqueWork(MEDIA_CHANGED_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    override suspend fun onWake(remaining: Duration, run: suspend (BackupRunRequest) -> Unit) {
        val request = OneTimeWorkRequestBuilder<PhotoBackupWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(triggerData(BackupTrigger.Push))
            .build()
        workManager.enqueueUniqueWork(PUSH_WORK, ExistingWorkPolicy.KEEP, request)
    }

    override fun startUserRequestedRun(settings: BackupSettings, progress: Flow<Float>, runInApp: suspend () -> Unit): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Scheduling again would stop the one running and start it over.
            return PhotoBackupJobService.isRunning || scheduleUserInitiatedJob(settings)
        }
        val request = OneTimeWorkRequestBuilder<PhotoBackupWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setConstraints(constraints(settings))
            .setInputData(triggerData(BackupTrigger.UserRequested))
            .build()
        workManager.enqueueUniqueWork(USER_REQUESTED_WORK, ExistingWorkPolicy.KEEP, request)
        return true
    }

    /**
     * A "Back up now" job still waiting for its network follows a changed Wi-Fi only. One already running is left
     * alone: rescheduling would stop it, and its own run follows the new rule.
     */
    private fun followNewRulesWhileWaiting(settings: BackupSettings) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || PhotoBackupJobService.isRunning) return
        val waiting = jobScheduler.getPendingJob(USER_INITIATED_JOB_ID) ?: return
        val waitsForWifi = waiting.requiredNetwork?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        if (waitsForWifi != settings.wifiOnly) scheduleUserInitiatedJob(settings)
    }

    // From the background the system refuses a user-initiated job, so the result is checked on every path.
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun scheduleUserInitiatedJob(settings: BackupSettings): Boolean {
        val scheduled = jobScheduler.schedule(userInitiatedJob(settings))
        if (scheduled != JobScheduler.RESULT_SUCCESS) Logger.w(tag = TAG) { "user-initiated job refused: $scheduled" }
        return scheduled == JobScheduler.RESULT_SUCCESS
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun userInitiatedJob(settings: BackupSettings): JobInfo =
        JobInfo.Builder(USER_INITIATED_JOB_ID, ComponentName(context, PhotoBackupJobService::class.java))
            .setUserInitiated(true)
            .setRequiredNetwork(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .apply { if (settings.wifiOnly) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
                    .build(),
            )
            .build()

    override fun batteryGuidance(): BatteryGuidance? {
        val power = context.getSystemService(PowerManager::class.java)
        if (power.isIgnoringBatteryOptimizations(context.packageName)) return null
        return BatteryGuidance {
            context.startActivity(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    // Its own job, apart from the run: WorkManager's KEEP treats a running trigger as already armed, so it could never re-arm itself.
    private fun watchLibrary() {
        val job = JobInfo.Builder(LIBRARY_WATCH_JOB_ID, ComponentName(context, PhotoLibraryWatchJobService::class.java))
            .setTriggerContentUpdateDelay(MEDIA_UPDATE_DELAY.inWholeMilliseconds)
            .setTriggerContentMaxDelay(MEDIA_MAX_DELAY.inWholeMilliseconds)
        for (uri in listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Images.Media.INTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.INTERNAL_CONTENT_URI,
        )) {
            job.addTriggerContentUri(JobInfo.TriggerContentUri(uri, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS))
        }
        val scheduled = jobScheduler.schedule(job.build())
        if (scheduled != JobScheduler.RESULT_SUCCESS) Logger.w(tag = TAG) { "library watch refused: $scheduled" }
    }

    private fun constraints(settings: BackupSettings) = Constraints.Builder()
        .setRequiredNetworkType(networkType(settings))
        .setRequiresCharging(settings.chargingOnly)
        .setRequiresBatteryNotLow(true)
        .build()

    // Declining from app code would wake the phone just to say no.
    private fun networkType(settings: BackupSettings) = if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED

    internal companion object {
        const val TAG = "AndroidBackupTriggers"
        const val LIBRARY_WATCH_JOB_ID = 72012
        const val MEDIA_CHANGED_WORK = "photobase-media-changed"
        const val PERIODIC_WORK = "photobase-periodic"
        private const val PREFS = "photobase-triggers"
        private const val ARMED_KEY = "periodic-armed"
        // Bump when either periodic request changes beyond these settings, or KEEP holds on to the old one.
        private const val ARMED_SHAPE = 1
        const val OVERNIGHT_WORK = "photobase-overnight"
        const val PUSH_WORK = "photobase-push"
        const val USER_REQUESTED_WORK = "photobase-user-requested"
        const val CONTINUATION_WORK = "photobase-continuation"
        val ALL_WORK = listOf(MEDIA_CHANGED_WORK, PERIODIC_WORK, OVERNIGHT_WORK, PUSH_WORK, USER_REQUESTED_WORK, CONTINUATION_WORK)
        const val USER_INITIATED_JOB_ID = 72011
        val SAFETY_NET_PERIOD = 1.hours
        val OVERNIGHT_PERIOD = 8.hours
        val FIRST_RETRY = 1.minutes
        val MEDIA_UPDATE_DELAY = 30.seconds
        val MEDIA_MAX_DELAY = 5.minutes
    }
}
