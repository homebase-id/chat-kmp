package id.homebase.photobase.backup

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Context
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Duration.Companion.minutes

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidBackupTriggersTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = BackupSettings(enabled = true)
    private val triggers = AndroidBackupTriggers(context)
    private val jobs get() = context.getSystemService(JobScheduler::class.java)
    private val watch get() = jobs.getPendingJob(AndroidBackupTriggers.LIBRARY_WATCH_JOB_ID)
    private val userJob get() = jobs.getPendingJob(AndroidBackupTriggers.USER_INITIATED_JOB_ID)
    private val JobInfo.runId get() = extras.getString(AndroidBackupTriggers.RUN_ID_KEY)
    private val JobInfo.wifiOnly get() = requiredNetwork!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)

    private fun backUpNow(settings: BackupSettings) = triggers.startUserRequestedRun(settings, emptyFlow()) {}

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
    }

    @After
    fun tearDown() {
        userJob?.let { UserJobRuns.stopped(it.runId) }
    }

    @Test
    fun aWaitingBackUpNowFollowsANewWifiOnly() {
        backUpNow(settings.copy(wifiOnly = true))

        triggers.rearm(settings.copy(wifiOnly = false))
        assertFalse(userJob!!.wifiOnly)

        triggers.rearm(settings.copy(wifiOnly = true))
        assertTrue(userJob!!.wifiOnly)
    }

    @Test
    fun aRunningBackUpNowIsLeftAlone() {
        backUpNow(settings.copy(wifiOnly = true))
        val running = userJob!!
        UserJobRuns.start(running.runId)

        triggers.rearm(settings.copy(wifiOnly = false))

        assertSame(running, userJob)
    }

    @Test
    fun aSecondBackUpNowWhileOneRunsMakesItRunAgain() {
        backUpNow(settings)
        val running = userJob!!
        val start = UserJobRuns.start(running.runId)

        assertTrue(backUpNow(settings))

        assertSame(running, userJob)
        assertTrue(UserJobRuns.another(running.runId, start))
        assertFalse(UserJobRuns.another(running.runId, start))
    }

    @Test
    fun aStoppedJobsLateEndLeavesItsRestartRunning() {
        backUpNow(settings.copy(wifiOnly = true))
        val running = userJob!!
        val first = UserJobRuns.start(running.runId)
        UserJobRuns.stopped(running.runId)
        UserJobRuns.start(running.runId)
        UserJobRuns.end(running.runId, first)

        triggers.rearm(settings.copy(wifiOnly = false))

        assertSame(running, userJob)
    }

    @Test
    fun aBackUpNowAfterTheLastPassSchedulesANewJob() {
        backUpNow(settings)
        val finished = userJob!!
        UserJobRuns.another(finished.runId, UserJobRuns.start(finished.runId))

        assertTrue(backUpNow(settings))

        assertNotEquals(finished.runId, userJob!!.runId)
    }

    @Test
    fun rearmingWatchesTheWholeLibraryFromItsOwnJob() {
        triggers.rearm(settings)

        val job = watch!!
        assertEquals(4, job.triggerContentUris!!.size)
        assertEquals(PhotoLibraryWatchJobService::class.java.name, job.service.className)
    }

    @Test
    fun rearmingLeavesAPendingWatchAlone() {
        triggers.rearm(settings)
        val first = watch

        triggers.rearm(settings)

        assertSame(first, watch)
    }

    @Test
    fun aFiredWatchArmsItselfAgain() {
        triggers.rearm(settings)
        jobs.cancel(AndroidBackupTriggers.LIBRARY_WATCH_JOB_ID)

        triggers.onLibraryChanged(settings)

        assertNotNull(watch)
    }

    @Test
    fun aLibraryChangeStartsARunUnderTheUsersConstraints() {
        triggers.onLibraryChanged(settings.copy(wifiOnly = true, chargingOnly = true))

        val run = WorkManager.getInstance(context).getWorkInfosForUniqueWork("photobase-media-changed").get().single()
        assertEquals(NetworkType.UNMETERED, run.constraints.requiredNetworkType)
        assertTrue(run.constraints.requiresCharging())
    }

    @Test
    fun aContinuationWaitsUnderTheUsersConstraintsAndIsNeverQueuedTwice() {
        triggers.continueSoon(settings.copy(wifiOnly = true))
        triggers.continueSoon(settings.copy(wifiOnly = true))

        val waiting = WorkManager.getInstance(context).getWorkInfosForUniqueWork(AndroidBackupTriggers.CONTINUATION_WORK).get()
        assertEquals(1, waiting.size)
        assertEquals(NetworkType.UNMETERED, waiting.single().constraints.requiredNetworkType)
    }

    @Test
    fun aContinuationForAHoldWaitsUntilTheHoldEnds() {
        triggers.continueSoon(settings, after = 1.minutes)

        val waiting = WorkManager.getInstance(context).getWorkInfosForUniqueWork(AndroidBackupTriggers.CONTINUATION_WORK).get().single()
        assertEquals(60_000L, waiting.initialDelayMillis)
    }

    @Test
    fun rearmingWithTheSameSettingsLeavesThePeriodicWorkAloneAndANewSettingUpdatesIt() {
        fun periodic() = WorkManager.getInstance(context).getWorkInfosForUniqueWork("photobase-periodic").get().single()
        triggers.rearm(settings)
        triggers.rearm(settings)
        assertEquals(0, periodic().generation)

        triggers.rearm(settings.copy(wifiOnly = false))

        assertEquals(1, periodic().generation)
        assertEquals(NetworkType.CONNECTED, periodic().constraints.requiredNetworkType)
    }

    @Test
    fun periodicWorkCancelledBehindItsBackIsEnqueuedAgain() {
        triggers.rearm(settings)
        WorkManager.getInstance(context).cancelUniqueWork("photobase-periodic").result.get()

        triggers.rearm(settings)

        val periodic = WorkManager.getInstance(context).getWorkInfosForUniqueWork("photobase-periodic").get()
        assertTrue(periodic.any { !it.state.isFinished })
    }

    @Test
    fun turningBackupOffStopsTheWatch() {
        triggers.rearm(settings)

        triggers.rearm(settings.copy(enabled = false))

        assertNull(watch)
    }
}
