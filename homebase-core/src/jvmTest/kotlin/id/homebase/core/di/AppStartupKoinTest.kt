package id.homebase.core.di

import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.StartupCacheSweep
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.core.startup.ForegroundSession
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test

// Its ceiling: work an eager definition launches in a coroutine can still reach the database after this has passed.
@OptIn(DelicateCoilApi::class)
class AppStartupKoinTest {
    @AfterTest
    fun cleanUp() {
        // The eager image loader installs itself as Coil's singleton; later tests must not get this one.
        SingletonImageLoader.reset()
    }

    @Test
    fun nothingBuiltAtKoinStartReachesTheDatabase() {
        val headless = module {
            single<DatabaseManager> { error("built at Koin start, before the database opens") }
        }
        koinApplication { modules(allModules + headless) }.apply {
            // AppStartup.startKoin resolves these on every start, background wakes included.
            koin.get<StartupCacheSweep>()
            koin.get<ForegroundSession>()
        }.close()
    }
}
