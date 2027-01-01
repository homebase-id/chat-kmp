package id.homebase.core.ui.screens.security

import coil3.ImageLoader
import coil3.PlatformContext
import id.homebase.api.client.contacts.AvatarResolver
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/** What an avatar needs to show, with no picture of anyone. */
internal fun avatarKoin() = koinApplication {
    modules(module {
        single { AvatarResolver(MutableStateFlow(emptyList())) }
        single<ImageLoader> { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
    })
}
