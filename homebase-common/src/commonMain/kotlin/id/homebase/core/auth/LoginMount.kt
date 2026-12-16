package id.homebase.core.auth

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

enum class LoginMount { Idle, Mounting, Mounted, Failed }

/** Returns once this session's pre-mount has run or failed; throws when no one is signed in. */
suspend fun StateFlow<LoginMount>.awaitMounted() {
    check(first { it != LoginMount.Mounting } != LoginMount.Idle) { "No one is signed in" }
}
