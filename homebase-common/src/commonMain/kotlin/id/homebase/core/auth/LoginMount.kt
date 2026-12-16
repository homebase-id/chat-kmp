package id.homebase.core.auth

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

enum class LoginMount { Idle, Mounting, Mounted, Failed }

/** Returns once this session's pre-mount has run; throws when it failed or no one is signed in. */
suspend fun StateFlow<LoginMount>.awaitMounted() {
    val phase = first { it != LoginMount.Mounting }
    check(phase == LoginMount.Mounted) { "The login mount is $phase" }
}
