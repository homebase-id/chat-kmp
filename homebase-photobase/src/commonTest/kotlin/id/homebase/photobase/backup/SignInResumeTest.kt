package id.homebase.photobase.backup

import id.homebase.photobase.backup.BackupPauseReason.NeedsSignIn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SignInResumeTest {
    @Test
    fun aSignInLandingOnARunPausedForItResumesItOnce() {
        val resume = SignInResume(null)
        assertFalse(resume.resumes(null, NeedsSignIn))

        assertTrue(resume.resumes("token", NeedsSignIn))
        assertFalse(resume.resumes("token", NeedsSignIn), "the same sign-in resumes once")
    }

    @Test
    fun aPauseWrittenAfterTheSignInLandedStillResumes() {
        val resume = SignInResume(null)
        // The run read "no sign-in", the sign-in lands, and only then is the pause written.
        assertFalse(resume.resumes("token", null))

        assertTrue(resume.resumes("token", NeedsSignIn))
    }

    @Test
    fun aSignInAgainSwappingOneTokenForAnotherResumes() {
        val resume = SignInResume("old")
        assertFalse(resume.resumes("old", NeedsSignIn), "the key missing under the old token isn't a new sign-in")

        assertTrue(resume.resumes("new", NeedsSignIn))
    }

    @Test
    fun aStartWhoseOwnRunReadTheSignInGetsNoExtraRun() {
        val resume = SignInResume(null)

        val runs = listOf(resume.resumes("token", null), resume.resumes("token", BackupPauseReason.WaitingForWifi))

        assertEquals(listOf(false, false), runs)
    }

    @Test
    fun aSignOutBeforeThePauseDropsTheSignInThatLanded() {
        val resume = SignInResume(null)
        resume.resumes("token", null)

        assertFalse(resume.resumes(null, NeedsSignIn))
    }
}
