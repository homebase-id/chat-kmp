package id.homebase.feed.share

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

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
    fun `an alias is enabled only while its app is activated and Chat always`() {
        val pm = context.packageManager
        val sync = ShareAliasSync(context)

        sync.apply(emptySet())
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, pm.getComponentEnabledSetting(aliasComponent(ShareEntry.Chat)))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getComponentEnabledSetting(aliasComponent(ShareEntry.Vault)))

        sync.apply(setOf(ShareEntry.Vault))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, pm.getComponentEnabledSetting(aliasComponent(ShareEntry.Vault)))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getComponentEnabledSetting(aliasComponent(ShareEntry.Filesync)))

        sync.apply(emptySet())
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, pm.getComponentEnabledSetting(aliasComponent(ShareEntry.Vault)))
    }

    @Test
    fun `each alias takes only the mime types its app can use`() {
        ShareAliasSync(context).apply(setOf(ShareEntry.Filesync, ShareEntry.Vault, ShareEntry.Moments, ShareEntry.Feed))

        assertEquals(
            setOf(ShareEntry.Homebase, ShareEntry.Chat, ShareEntry.Feed),
            targetsFor(Intent.ACTION_SEND, "text/plain"),
        )
        assertEquals(
            setOf(ShareEntry.Homebase, ShareEntry.Chat, ShareEntry.Filesync, ShareEntry.Vault, ShareEntry.Moments, ShareEntry.Feed),
            targetsFor(Intent.ACTION_SEND, "image/jpeg"),
        )
        assertEquals(
            setOf(ShareEntry.Homebase, ShareEntry.Chat, ShareEntry.Filesync, ShareEntry.Vault),
            targetsFor(Intent.ACTION_SEND, "application/pdf"),
        )
        assertEquals(
            setOf(ShareEntry.Homebase, ShareEntry.Chat, ShareEntry.Filesync, ShareEntry.Vault),
            targetsFor(Intent.ACTION_SEND_MULTIPLE, "application/pdf"),
        )
        assertEquals(
            setOf(ShareEntry.Homebase, ShareEntry.Chat, ShareEntry.Filesync, ShareEntry.Vault, ShareEntry.Moments, ShareEntry.Feed),
            targetsFor(Intent.ACTION_SEND_MULTIPLE, "image/png"),
        )
    }
}
