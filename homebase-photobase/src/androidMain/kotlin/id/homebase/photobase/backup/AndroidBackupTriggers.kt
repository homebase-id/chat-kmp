package id.homebase.photobase.backup

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.MediaStore
import android.provider.Settings
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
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
import kotlin.uuid.Uuid

class AndroidBackupTriggers(
    private val context: Context,
    private val executing: (jobId: Int) -> Boolean = { jobId ->
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            context.getSystemService(JobScheduler::class.java).getPendingJobReason(jobId) == JobScheduler.PENDING_JOB_REASON_EXECUTING
    },
) : BackupTriggers {
    private val workManager get() = WorkManager.getInstance(context)
    private val jobScheduler get() = context.getSystemService(JobScheduler::class.java)
    private val prefs get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun rearm(settings: BackupSettings) {
        if (!settings.enabled) {
            ALL_WORK.forEach(workManager::cancelUniqueWork)
            prefs.edit().remove(ARMED_KEY).apply()
            jobScheduler.cancel(USER_INITIATED_JOB_ID)
            stopKeepingAppRunning()
            jobScheduler.cancel(LIBRARY_WATCH_JOB_ID)
            cancelBackupStuckNotification(context)
            return
        }
        // Not persistable, so every run and process start re-arms it. Replacing a pending one would forget what it has seen.
        if (jobScheduler.getPendingJob(LIBRARY_WATCH_JOB_ID) == null) watchLibrary()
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
        followSettingsIfWaiting(settings)
    }

    private fun triggerData(trigger: BackupTrigger) = workDataOf(PhotoBackupWorker.KEY_TRIGGER to trigger.name)

    override fun onBackupRan(workLeft: Boolean) = cancelBackupStuckNotification(context)

    override suspend fun alertBackupStuck() = postBackupStuckNotification(context)

    // Appended, so a worker continuing itself queues behind its own run; KEEP would see it running and drop this.
    override fun continueSoon(settings: BackupSettings, after: Duration) {
        val waiting = workManager.getWorkInfosForUniqueWork(CONTINUATION_WORK).get().any { it.state == WorkInfo.State.ENQUEUED }
        if (waiting) return
        val request = OneTimeWorkRequestBuilder<PhotoBackupWorker>()
            .setInitialDelay(after.toJavaDuration())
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

    // Below Android 14 it stays in the app: queued work could start later in the background, refused a foreground service.
    override fun startUserRequestedRun(settings: BackupSettings, progress: Flow<Float>, runInApp: suspend () -> Unit): Boolean =
        scheduleUserInitiated(USER_INITIATED_JOB_ID, wifiOnly = settings.wifiOnly)

    // Its own id, so it can't replace a "Back up now" waiting for its network. Any network: it only keeps the process alive.
    override fun keepAppRunningForVideo(settings: BackupSettings, video: Uuid): Boolean =
        scheduleUserInitiated(VIDEO_JOB_ID, wifiOnly = false).also { if (it) rememberHold(video) }

    // On disk before returning: the process this keeps can be killed at any moment after.
    private fun rememberHold(video: Uuid) {
        prefs.edit()
            .putString(HELD_VIDEO_KEY, video.toString())
            .putInt(HELD_PID_KEY, Process.myPid())
            .putLong(HELD_SINCE_KEY, System.currentTimeMillis())
            .commit()
    }

    override fun stopKeepingAppRunning() {
        jobScheduler.cancel(VIDEO_JOB_ID)
        forgetHold()
    }

    override fun takeVideoHeldWhenKilled(): Uuid? {
        val video = prefs.getString(HELD_VIDEO_KEY, null)?.let(Uuid::parseOrNull) ?: return null
        val pid = prefs.getInt(HELD_PID_KEY, 0)
        val since = prefs.getLong(HELD_SINCE_KEY, 0)
        forgetHold()
        // No exit reasons below Android 11: a kill isn't counted, nor is a crash.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return video
        val exit = context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, pid, 1)
            .firstOrNull { it.timestamp >= since }
        Logger.i(tag = TAG) { "the process held for video $video ended: reason=${exit?.reason}" }
        return video.takeUnless { exit?.reason in CRASH_REASONS }
    }

    private fun forgetHold() = prefs.edit().remove(HELD_VIDEO_KEY).remove(HELD_PID_KEY).remove(HELD_SINCE_KEY).apply()


    // Rescheduling a running job would stop it mid-upload; one the system starts between the check and the schedule
    // still restarts, as JobScheduler has no replace-if-waiting. Refused from the background, the waiting job stays.
    private fun followSettingsIfWaiting(settings: BackupSettings) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val waiting = jobScheduler.getPendingJob(USER_INITIATED_JOB_ID) ?: return
        if (executing(USER_INITIATED_JOB_ID)) return
        // Not NetworkRequest equality: the system adds the app's uid to the copy it keeps.
        if (waiting.requiredNetwork?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == settings.wifiOnly) return
        scheduleUserInitiated(USER_INITIATED_JOB_ID, wifiOnly = settings.wifiOnly)
    }

    private fun scheduleUserInitiated(id: Int, wifiOnly: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val network = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .apply { if (wifiOnly) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
            .build()
        val job = JobInfo.Builder(id, ComponentName(context, PhotoBackupJobService::class.java))
            .setUserInitiated(true)
            .setRequiredNetwork(network)
            .build()
        val scheduled = jobScheduler.schedule(job)
        if (scheduled != JobScheduler.RESULT_SUCCESS) Logger.w(tag = TAG) { "user-initiated job $id refused: $scheduled" }
        return scheduled == JobScheduler.RESULT_SUCCESS
    }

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
        const val CONTINUATION_WORK = "photobase-continuation"
        val ALL_WORK = listOf(MEDIA_CHANGED_WORK, PERIODIC_WORK, OVERNIGHT_WORK, PUSH_WORK, CONTINUATION_WORK)
        const val USER_INITIATED_JOB_ID = 72011
        const val VIDEO_JOB_ID = 72013
        private const val HELD_VIDEO_KEY = "held-video"
        private const val HELD_PID_KEY = "held-video-pid"
        private const val HELD_SINCE_KEY = "held-video-since"
        // Everything else (low memory, the freezer's or LMK's signal, the user, excess CPU, ...) is the system ending it.
        val CRASH_REASONS = setOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR)
        val SAFETY_NET_PERIOD = 1.hours
        val OVERNIGHT_PERIOD = 8.hours
        val FIRST_RETRY = 1.minutes
        val MEDIA_UPDATE_DELAY = 30.seconds
        val MEDIA_MAX_DELAY = 5.minutes
    }
}
