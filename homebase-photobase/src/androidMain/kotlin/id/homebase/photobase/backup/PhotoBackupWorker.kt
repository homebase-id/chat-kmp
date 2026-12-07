package id.homebase.photobase.backup

import android.os.Build
import android.content.Context
import androidx.work.CoroutineWorker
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
        val request = BackupRunRequest(trigger = trigger, budget = BackupBudget(PhotoBackupRun.WORKER_BUDGET))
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

    companion object {
        const val KEY_TRIGGER = "trigger"
        private const val TAG = "PhotoBackupWorker"
    }
}
