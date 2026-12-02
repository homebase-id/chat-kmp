package id.homebase.feed.share

import android.app.Application
import android.content.Intent
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ForwardShareToReceiverTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `a SEND delivered to MainActivity is forwarded to ShareReceiverActivity`() {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "x")

        val forwarded = forwardShareToReceiver(send, context)

        assertEquals(ShareReceiverActivity::class.java.name, forwarded?.component?.className)
        assertEquals("x", forwarded?.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun `other intents are not forwarded`() {
        assertNull(forwardShareToReceiver(Intent(Intent.ACTION_VIEW), context))
    }
}
