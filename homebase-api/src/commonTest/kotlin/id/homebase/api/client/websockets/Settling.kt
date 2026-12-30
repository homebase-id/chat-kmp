package id.homebase.api.client.websockets

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext

// advanceUntilIdle leaves backgroundScope's work, where the connections live, alone.
internal fun TestScope.settle() {
    advanceTimeBy(60_000)
    runCurrent()
}

// On wasm AES runs in WebCrypto, which completes in real time, not on the test's clock.
internal suspend fun TestScope.settleUntil(done: () -> Boolean) {
    repeat(500) {
        settle()
        if (done()) return
        withContext(Dispatchers.Default) { delay(10) }
    }
}
