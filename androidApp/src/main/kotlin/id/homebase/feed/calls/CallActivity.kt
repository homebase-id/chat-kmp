package id.homebase.feed.calls

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import id.homebase.api.ActivityProvider
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.chat.calling.CallViewModel
import id.homebase.chat.services.calling.CallService
import id.homebase.core.CallOnlyApp
import id.homebase.core.contacts.ContactService
import id.homebase.feed.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.android.ext.android.get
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
        showing.value = true
        callHooks.restoreState(savedInstanceState)
        callHooks.onIntent(intent)
        ActivityProvider.initialize(this)
        // A push-woken process defers the post-auth bootstrap to MainActivity, so load the names the call screen shows.
        get<ContactService>().start()
        get<ContactRepository>().start()
        setContent { CallOnlyApp() }
        lifecycleScope.launch {
            // A cold process may still be waiting for the ring's push.
            val shown = withTimeoutOrNull(RING_WAIT_MS) { callViewModel.uiState.first { it.visible } }
            val left = shown?.let { callViewModel.uiState.first { !it.visible || it.minimized } }
            if (left?.minimized == true) {
                startActivity(Intent(this@CallActivity, MainActivity::class.java).putExtra(EXTRA_MINIMIZED_CALL, true))
            }
            finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        callHooks.onIntent(intent)
    }

    override fun onDestroy() {
        showing.value = false
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        ActivityProvider.initialize(this)
    }

    companion object {
        const val EXTRA_MINIMIZED_CALL = "id.homebase.feed.MINIMIZED_CALL"
        val showing = MutableStateFlow(false)
    }
}
