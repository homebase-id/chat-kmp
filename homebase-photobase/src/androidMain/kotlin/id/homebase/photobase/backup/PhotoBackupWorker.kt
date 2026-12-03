package id.homebase.photobase.backup

import android.app.ActivityManager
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
        if (userRequested && mayStartForegroundService()) setForeground(getForegroundInfo())
        val request = BackupRunRequest(
            trigger = trigger,
            budget = BackupBudget(if (userRequested) null else PhotoBackupRun.WORKER_BUDGET),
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

    // Expedited work can start later from the background, where Android 12+ refuses a foreground service, and
    // WorkManager has already marked the work foreground by the time it throws.
    private fun mayStartForegroundService(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val process = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }
        return process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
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
