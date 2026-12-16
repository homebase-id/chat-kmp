package id.homebase.chat.widget

import coil3.ImageLoader
import coil3.PlatformContext
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.client.eventbus.EventBus
import id.homebase.chat.image.PlatformFileFetcher
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.settings.UserPreferences
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.io.File

internal fun attachmentEditorKoin() = koinApplication {
    modules(module {
        single { AvatarResolver(MutableStateFlow(emptyList())) }
        single { UserPreferences(InMemorySettings()) }
        single { ImageLoader.Builder(PlatformContext.INSTANCE).components { add(PlatformFileFetcher.Factory()) }.build() }
        single { LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob())) }
    })
}

internal fun testPhoto() =
    PlatformFile(File("../homebase-api/src/jvmTest/resources/test_images/red-leaf.jpg").absolutePath)
