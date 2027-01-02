package id.homebase.core.ui.screens.email

import androidx.lifecycle.viewModelScope
import id.homebase.api.youauth.AppSession
import id.homebase.core.config.MINI_APPS
import id.homebase.core.feed.FeedTestEnv
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Email's view model of a signed-in owner, whose server is [http]. The test sets Main itself. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun emailViewModelTest(
    http: HttpClient,
    signIn: suspend (List<AppSession>) -> Unit = {},
    test: suspend (EmailViewModel) -> Unit,
) = runTest {
    val env = FeedTestEnv(this)
    env.login()
    val sessions = MINI_APPS.map { AppSession(it.app) }.also { signIn(it) }
    env.withApp(chatHttp = http, appHttp = http, signedIn = sessions) { koin ->
        val viewModel = koin.get<EmailViewModel>()
        try {
            test(viewModel)
        } finally {
            viewModel.viewModelScope.cancel()
            // The app's own work on Main, which would otherwise end on the next test's.
            backgroundScope.coroutineContext.job.children.toList().forEach { it.cancelAndJoin() }
        }
    }
}

internal suspend fun EmailViewModel.await(what: (EmailUiState) -> Boolean) =
    withContext(Dispatchers.Default) { withTimeout(10_000) { uiState.first(what) } }
