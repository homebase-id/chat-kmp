package id.homebase.feed.calls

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
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel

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
        // Back during a ring would hide the ring screen while the phone keeps ringing.
        val keepRing = onBackPressedDispatcher.addCallback(this) {}
        lifecycleScope.launch { callViewModel.uiState.collect { keepRing.isEnabled = it.phase == CallPhase.Incoming } }
        callHooks.restoreState(savedInstanceState)
        callHooks.onIntent(intent)
        ActivityProvider.initialize(this)
        AppStartup.promoteToForeground()
        setContent { CallOnlyApp() }
        lifecycleScope.launch {
            // A cold process may still be waiting for the ring's push.
            val shown = withTimeoutOrNull(RING_WAIT_MS) { callViewModel.uiState.first { it.visible } }
            val left = shown?.let { callViewModel.uiState.first { !it.visible || it.minimized } }
            if (left?.minimized == true) {
                startActivity(Intent(this@CallActivity, MainActivity::class.java).putExtra(EXTRA_MINIMIZED_CALL, true))
            }
            leave()
        }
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
        const val EXTRA_MINIMIZED_CALL = "id.homebase.feed.MINIMIZED_CALL"
        val showing = MutableStateFlow(0)
    }
}
