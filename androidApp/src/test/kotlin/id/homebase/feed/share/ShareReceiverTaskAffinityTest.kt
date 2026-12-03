package id.homebase.feed.share

import android.app.Application
import android.content.ComponentName
import id.homebase.feed.MainActivity
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertNotEquals

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ShareReceiverTaskAffinityTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun affinityOf(cls: Class<*>): String? =
        context.packageManager.getActivityInfo(ComponentName(context, cls), 0).taskAffinity

    @Test
    fun `the share receiver never roots the app task`() {
        assertNotEquals(affinityOf(MainActivity::class.java), affinityOf(ShareReceiverActivity::class.java))
    }
}
