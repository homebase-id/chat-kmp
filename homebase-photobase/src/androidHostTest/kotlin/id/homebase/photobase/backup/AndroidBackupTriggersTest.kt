package id.homebase.photobase.backup

import android.app.ActivityManager
import android.app.ApplicationExitInfo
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowActivityManager
import org.robolectric.shadows.ShadowProcess
import org.robolectric.annotation.Config
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidBackupTriggersTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = BackupSettings(enabled = true)
    private var userJobExecuting = false
    private val triggers = AndroidBackupTriggers(context) { jobId -> jobId == AndroidBackupTriggers.USER_INITIATED_JOB_ID && userJobExecuting }
    private val jobs get() = context.getSystemService(JobScheduler::class.java)
    private val watch get() = jobs.getPendingJob(AndroidBackupTriggers.LIBRARY_WATCH_JOB_ID)
    private val video = Uuid.random()
    private val userJob get() = jobs.getPendingJob(AndroidBackupTriggers.USER_INITIATED_JOB_ID)
    private val android.app.job.JobInfo.wifiOnly get() = requiredNetwork!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)

    private fun backUpNow(settings: BackupSettings) = triggers.startUserRequestedRun(settings, emptyFlow()) {}

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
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
        userJobExecuting = true

        triggers.rearm(settings.copy(wifiOnly = false))

        assertSame(running, userJob)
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

    @Test
    fun leavingMidTranscodeKeepsTheAppRunningWithItsOwnUserInitiatedJob() {
        triggers.startUserRequestedRun(settings, emptyFlow()) {}

        assertTrue(triggers.keepAppRunningForVideo(settings, video))

        val job = jobs.getPendingJob(AndroidBackupTriggers.VIDEO_JOB_ID)!!
        assertTrue(job.isUserInitiated)
        assertEquals(PhotoBackupJobService::class.java.name, job.service.className)
        assertNotNull("a Back up now waiting stays", jobs.getPendingJob(AndroidBackupTriggers.USER_INITIATED_JOB_ID))
    }

    @Test
    fun theVideoJobTakesAnyNetworkThoughBackUpNowWaitsForWifi() {
        val wifiOnly = settings.copy(wifiOnly = true)
        triggers.startUserRequestedRun(wifiOnly, emptyFlow()) {}
        triggers.keepAppRunningForVideo(wifiOnly, video)

        fun network(id: Int) = jobs.getPendingJob(id)!!.requiredNetwork!!
        assertTrue(network(AndroidBackupTriggers.USER_INITIATED_JOB_ID).hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertFalse(network(AndroidBackupTriggers.VIDEO_JOB_ID).hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertTrue(network(AndroidBackupTriggers.VIDEO_JOB_ID).hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
    }

    @Test
    fun turningBackupOffCancelsTheVideoJob() {
        triggers.keepAppRunningForVideo(settings, video)

        triggers.rearm(settings.copy(enabled = false))

        assertNull(jobs.getPendingJob(AndroidBackupTriggers.VIDEO_JOB_ID))
    }

    @Test
    fun lettingTheAppGoWithdrawsAVideoJobStillWaitingAndNothingElse() {
        triggers.startUserRequestedRun(settings, emptyFlow()) {}
        triggers.keepAppRunningForVideo(settings, video)

        triggers.stopKeepingAppRunning()

        assertNull(jobs.getPendingJob(AndroidBackupTriggers.VIDEO_JOB_ID))
        assertNotNull(jobs.getPendingJob(AndroidBackupTriggers.USER_INITIATED_JOB_ID))
    }

    private fun processEnded(reason: Int, pid: Int = HELD_PID) {
        shadowOf(context.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(context.packageName)
                .setPid(pid)
                .setReason(reason)
                .setTimestamp(System.currentTimeMillis() + 1)
                .build(),
        )
    }

    private fun heldThenEnded(reason: Int): Uuid? {
        ShadowProcess.setPid(HELD_PID)
        triggers.keepAppRunningForVideo(settings, video)
        processEnded(reason)
        ShadowProcess.setPid(HELD_PID + 1)
        return AndroidBackupTriggers(context).takeVideoHeldWhenKilled()
    }

    @Test
    fun aHeldVideoWhoseProcessTheSystemEndedIsTakenOnceAtTheNextStart() {
        assertEquals(video, heldThenEnded(ApplicationExitInfo.REASON_LOW_MEMORY))
        assertNull(AndroidBackupTriggers(context).takeVideoHeldWhenKilled())
    }

    @Test
    fun aHeldVideoWhoseProcessWasSignalledIsTaken() {
        assertEquals(video, heldThenEnded(ApplicationExitInfo.REASON_SIGNALED))
    }

    @Test
    fun aHeldVideoWhoseProcessCrashedIsNot() {
        assertNull(heldThenEnded(ApplicationExitInfo.REASON_CRASH_NATIVE))
        assertNull("and it's forgotten", AndroidBackupTriggers(context).takeVideoHeldWhenKilled())
    }

    @Test
    fun anotherProcessCrashingDoesntCountForTheHeldOne() {
        ShadowProcess.setPid(HELD_PID)
        triggers.keepAppRunningForVideo(settings, video)
        processEnded(ApplicationExitInfo.REASON_LOW_MEMORY)
        processEnded(ApplicationExitInfo.REASON_CRASH, pid = HELD_PID + 7)

        assertEquals(video, AndroidBackupTriggers(context).takeVideoHeldWhenKilled())
    }

    @Test
    fun nothingIsTakenWithoutAHoldOrOnceTheHoldEnded() {
        processEnded(ApplicationExitInfo.REASON_LOW_MEMORY)
        assertNull(AndroidBackupTriggers(context).takeVideoHeldWhenKilled())

        ShadowProcess.setPid(HELD_PID)
        triggers.keepAppRunningForVideo(settings, video)
        triggers.stopKeepingAppRunning()
        assertNull(AndroidBackupTriggers(context).takeVideoHeldWhenKilled())
    }

    private companion object {
        const val HELD_PID = 4242
    }
}
