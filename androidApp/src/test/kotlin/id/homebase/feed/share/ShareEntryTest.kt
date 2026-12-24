package id.homebase.feed.share

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import id.homebase.chat.moments.MomentShareEvent
import id.homebase.core.share.ShareDestination
import id.homebase.core.share.activatedShareDestinations
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ShareEntryTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun aliasComponent(entry: ShareEntry) = ComponentName(context, "id.homebase.feed.share.${entry.alias}")

    private fun targetsFor(action: String, mime: String): Set<ShareEntry> {
        val intent = Intent(action).setType(mime).addCategory(Intent.CATEGORY_DEFAULT).setPackage(context.packageName)
        val classes = context.packageManager.queryIntentActivities(intent, 0).map { it.activityInfo.name }
        return ShareEntry.entries.filter { e ->
            if (e == ShareEntry.Homebase) ShareReceiverActivity::class.java.name in classes
            else classes.any { it.endsWith(".${e.alias}") }
        }.toSet()
    }

    @Test
    fun `the component a share arrived through picks its entry`() {
        ShareEntry.entries.filter { it.alias != null }.forEach {
            assertEquals(it, ShareEntry.of(aliasComponent(it)))
        }
        assertEquals(ShareEntry.Homebase, ShareEntry.of(ComponentName(context, ShareReceiverActivity::class.java)))
        assertEquals(ShareEntry.Homebase, ShareEntry.of(null))
    }

    @Test
    fun `an alias is enabled only while its app takes shares and Chat always`() {
        val pm = context.packageManager
        val sync = ShareAliasSync(context)

        sync.apply(emptySet())
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, pm.getComponentEnabledSetting(aliasComponent(ShareEntry.Chat)))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getComponentEnabledSetting(aliasComponent(ShareEntry.Vault)))

        sync.apply(setOf(ShareDestination.Vault))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, pm.getComponentEnabledSetting(aliasComponent(ShareEntry.Vault)))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getComponentEnabledSetting(aliasComponent(ShareEntry.Filesync)))

        sync.apply(emptySet())
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getComponentEnabledSetting(aliasComponent(ShareEntry.Vault)))
    }

    @Test
    fun `the moment row is there from the install on`() {
        assertTrue(ShareEntry.Moment in targetsFor(Intent.ACTION_SEND, "image/jpeg"))
        assertTrue(ShareEntry.Moment in targetsFor(Intent.ACTION_SEND_MULTIPLE, "*/*"), "photos and videos together")

        ShareAliasSync(context).apply(activatedShareDestinations(vault = false, filesync = false, feed = false, webDrop = false).toSet())

        assertTrue(ShareEntry.Moment in targetsFor(Intent.ACTION_SEND, "video/mp4"))
    }

    @Test
    fun `only the moment row turns files away and says why`() {
        val tooMany = List(26) { "image/jpeg" }
        val withPdf = listOf("image/jpeg", "application/pdf")

        assertIs<MomentShareEvent.TooMany>(ShareEntry.Moment.refusal(tooMany))
        assertEquals(MomentShareEvent.NotPhotoOrVideo(1), ShareEntry.Moment.refusal(withPdf))
        assertNull(ShareEntry.Moment.refusal(listOf("image/jpeg")))
        assertNull(ShareEntry.Chat.refusal(tooMany + withPdf))
    }

    @Test
    fun `each alias takes only the mime types its app can use`() {
        ShareAliasSync(context).apply(ShareEntry.entries.mapNotNull { it.destination }.toSet())

        assertEquals(
            setOf(ShareEntry.Homebase, ShareEntry.Chat, ShareEntry.Feed),
            targetsFor(Intent.ACTION_SEND, "text/plain"),
        )
        assertEquals(
            ShareEntry.entries.toSet(),
            targetsFor(Intent.ACTION_SEND, "image/jpeg"),
        )
        assertEquals(
            setOf(ShareEntry.Homebase, ShareEntry.Chat, ShareEntry.Filesync, ShareEntry.Vault, ShareEntry.WebDrop),
            targetsFor(Intent.ACTION_SEND, "application/pdf"),
        )
        assertEquals(
            setOf(ShareEntry.Homebase, ShareEntry.Chat, ShareEntry.Filesync, ShareEntry.Vault, ShareEntry.WebDrop),
            targetsFor(Intent.ACTION_SEND_MULTIPLE, "application/pdf"),
        )
        assertEquals(
            ShareEntry.entries.toSet(),
            targetsFor(Intent.ACTION_SEND_MULTIPLE, "image/png"),
        )
    }
}
