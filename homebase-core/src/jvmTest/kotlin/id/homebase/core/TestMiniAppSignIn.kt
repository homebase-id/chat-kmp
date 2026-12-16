package id.homebase.core

import id.homebase.chat.miniapp.MiniAppSignIn
import kotlinx.coroutines.flow.MutableStateFlow

/** An app's sign-in a test sets by hand: none, until it sets a token. */
class TestMiniAppSignIn : MiniAppSignIn {
    override val needsSetUp = MutableStateFlow(true)
    override val token = MutableStateFlow<String?>(null)
    override val failed = MutableStateFlow(false)
    override val onPage = MutableStateFlow(false)

    override fun press(action: suspend () -> Unit) = Unit
    override fun withdraw() = Unit
    override fun signInAgain() = Unit

    fun signedIn(token: String) {
        this.token.value = token
        needsSetUp.value = false
        onPage.value = false
    }
}
