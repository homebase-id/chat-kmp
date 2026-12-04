package id.homebase.photobase.backup

import android.app.ActivityManager
import android.app.ForegroundServiceStartNotAllowedException
import android.os.Build
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

/**
 * Its own unique work, away from DriveSyncWorker: a backup inside that worker would hold its KEEP
 * slot, and pushes arriving meanwhile would lose their payloads.
 */
class PhotoBackupWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params), KoinComponent {

    override suspend fun doWork(): Result {
        val trigger = BackupTrigger.valueOf(inputData.getString(KEY_TRIGGER) ?: BackupTrigger.Periodic.name)
        val userRequested = trigger == BackupTrigger.UserRequested
        val inForeground = userRequested && mayStartForegroundService()
        if (inForeground) {
            try {
                setForeground(getForegroundInfo())
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || e !is ForegroundServiceStartNotAllowedException) throw e
                // The app left between the check and the call. Returning clears WorkManager's foreground state;
                // the retry starts from the background and runs without the notification.
                Logger.w(tag = TAG, throwable = e) { "$trigger refused the foreground; retrying without it" }
                return Result.retry()
            }
        }
        // Without a foreground service the OS stops the work at its own limit; a budget ends the run first.
        val request = BackupRunRequest(
            trigger = trigger,
            budget = BackupBudget(if (inForeground) null else PhotoBackupRun.WORKER_BUDGET),
        )
        return try {
            get<PhotoBackupController>().runFromBackground(request)
            Result.success()
        } catch (e: CancellationException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Logger.i(tag = TAG) { "$trigger stopped by the OS: reason=$stopReason" }
            throw e
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "backup run failed; $trigger will retry" }
            Result.retry()
        }
    }

    // Expedited work can start later from the background, where Android 12+ refuses a foreground service.
    private fun mayStartForegroundService(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val process = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }
        return process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = backupNotification(applicationContext)
        // Untyped, so no dataSync declaration on Play: only scheduled below API 34, which allows it.
        return ForegroundInfo(BACKUP_NOTIFICATION_ID, notification)
    }

    companion object {
        const val KEY_TRIGGER = "trigger"
        private const val TAG = "PhotoBackupWorker"
    }
}
