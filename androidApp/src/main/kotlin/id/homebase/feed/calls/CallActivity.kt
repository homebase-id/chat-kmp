package id.homebase.feed.calls

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import id.homebase.api.ActivityProvider
import id.homebase.chat.calling.CallViewModel
import id.homebase.chat.services.calling.CallPhase
import id.homebase.chat.services.calling.CallService
import id.homebase.core.AppStartup
import id.homebase.core.CallOnlyApp
import id.homebase.feed.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import kotlin.coroutines.resume

class CallActivity : AppCompatActivity() {
    private val callHooks = AndroidCallActivityHooks(this, inject<CallService>())
    private val callViewModel: CallViewModel by viewModel()

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        callHooks.saveState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Finishing would leave a ringing or dialling call with no screen; in a call, CallOverlay's Back minimizes first.
        val keepCall = onBackPressedDispatcher.addCallback(this) {
            if (callViewModel.uiState.value.phase is CallPhase.Ended) callViewModel.close()
        }
        lifecycleScope.launch { callViewModel.uiState.collect { keepCall.isEnabled = it.visible } }
        callHooks.restoreState(savedInstanceState)
        callHooks.onIntent(intent)
        ActivityProvider.initialize(this)
        AppStartup.promoteToForeground()
        setContent { CallOnlyApp() }
        lifecycleScope.launch {
            // A cold process may still be waiting for the ring's push.
            val shown = withTimeoutOrNull(RING_WAIT_MS) { callViewModel.uiState.first { it.visible } }
            while (shown != null) {
                val left = callViewModel.uiState.first { !it.visible || it.minimized }
                if (!left.minimized) break
                // MainActivity doesn't show over the lock screen, so the call stays here until the user unlocks.
                if (unlock()) {
                    handOffMinimized()
                    break
                }
                callViewModel.restore()
            }
            leave()
        }
    }

    private suspend fun unlock(): Boolean {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) return true
        return suspendCancellableCoroutine { result ->
            keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = result.resume(true)
                override fun onDismissCancelled() = result.resume(false)
                override fun onDismissError() = result.resume(false)
            })
        }
    }

    // Brought forward, not started: starting singleTask MainActivity would close whatever is open above it.
    private fun handOffMinimized() {
        minimizedHandoff.value = true
        val mainTask = getSystemService(ActivityManager::class.java).appTasks
            .firstOrNull { it.taskInfo?.baseActivity?.className == MainActivity::class.java.name }
        if (mainTask != null) mainTask.moveToFront() else startActivity(Intent(this, MainActivity::class.java))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        callHooks.onIntent(intent)
    }

    // Counted, not a flag: a finishing instance can stop after the next one has started.
    private var started = false

    override fun onStart() {
        super.onStart()
        setStarted(true)
    }

    override fun onStop() {
        setStarted(false)
        super.onStop()
    }

    private fun setStarted(value: Boolean) {
        if (started != value) showing.update { if (value) it + 1 else it - 1 }
        started = value
    }

    // Uncounted before finish(), so MainActivity shows the call at once rather than when the system stops this one.
    private fun leave() {
        setStarted(false)
        finish()
    }

    override fun onResume() {
        super.onResume()
        ActivityProvider.initialize(this)
    }

    companion object {
        val minimizedHandoff = MutableStateFlow(false)
        val showing = MutableStateFlow(0)
    }
}
