package id.homebase.feed.share

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import id.homebase.core.share.ShareDestination
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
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

    @Test
    fun `a mixed share offers the Moments row, which sends it to the picker unless it is all images and videos`() {
        ShareAliasSync(context).apply(setOf(ShareDestination.Moments))
        assertTrue(ShareEntry.Moments in targetsFor(Intent.ACTION_SEND_MULTIPLE, "*/*"))

        fun share(vararg mimeTypes: String) = SharedContent(files = mimeTypes.map { SharedFile("/tmp/f", it, "f") })
        assertNull(ShareEntry.Moments.destinationFor(share("image/jpeg", "application/pdf")))
        assertNull(ShareEntry.Moments.destinationFor(share("*/*")))
        assertEquals(ShareDestination.Moments, ShareEntry.Moments.destinationFor(share("image/jpeg", "video/mp4")))
        assertEquals(ShareDestination.Vault, ShareEntry.Vault.destinationFor(share("image/jpeg", "application/pdf")))
    }
}
