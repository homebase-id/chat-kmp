package id.homebase.photobase.backup

/**
 * Whether a run paused for a sign-in runs again: once a token that landed after [atStart] is the one in use while the run
 * is paused with [BackupPauseReason.NeedsSignIn], in either order, so a pause written after the token still counts.
 * A start whose own run reads the stored sign-in never pauses for it, so it gets no extra run.
 */
class SignInResume(private var before: String?) {
    private var landed: String? = null

    fun resumes(token: String?, pause: BackupPauseReason?): Boolean {
        if (token != null && token != before) landed = token
        before = token
        if (landed == null || landed != token || pause != BackupPauseReason.NeedsSignIn) return false
        landed = null
        return true
    }
}
