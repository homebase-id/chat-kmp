package id.homebase.core.feed

import id.homebase.core.TestTempDirs
import id.homebase.core.testPayloadReader
import id.homebase.upload.ContentHashes
import app.cash.sqldelight.db.SqlDriver
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.SecureByteArray as Sba
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.OutboxUploader
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.AppClients
import id.homebase.api.youauth.AppSession
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.chat.services.outbox.OptimisticWriterPort
import id.homebase.core.di.allModules
import id.homebase.core.feed.services.PeerCommentsDiskCache
import id.homebase.core.settings.UserPreferences
import id.homebase.upload.EMPTY_BUNDLE
import id.homebase.upload.PayloadBundle
import id.homebase.upload.PayloadBundleEncryptor
import id.homebase.upload.PayloadCacheSeeder
import id.homebase.upload.UploadService
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.forms.InputProvider
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import org.koin.core.Koin
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/** A client whose every request fails, kept in [into] as its path and its sign-in. */
internal fun recording(into: MutableList<Pair<String, String?>>, onRequest: () -> Unit = {}) = HttpClient(MockEngine { request ->
    synchronized(into) { into += request.url.encodedPath to request.headers[HttpHeaders.Authorization] }
    onRequest()
    respondError(HttpStatusCode.InternalServerError)
})

// A real in-memory OdinDatabase, so a real OutboxSync persists durable rows we can read back.
class FeedTestEnv(
    testScope: TestScope,
    val fileOps: FileOperationsProvider = InMemoryFileOps(),
    val payloadBundleEncryptor: PayloadBundleEncryptor = PassthroughEncryptor(),
    // Lets a test wrap the driver to inject a failure, e.g. a refused `INSERT INTO Outbox`.
    wrapDriver: (SqlDriver) -> SqlDriver = { it },
) {
    val driver: SqlDriver = wrapDriver(newInMemoryJdbcDriver())

    // Bound to the test scheduler so advanceUntilIdle drains all DB work before assertions.
    private val dbDispatcher = StandardTestDispatcher(testScope.testScheduler)
    val databaseManager = DatabaseManager(
        { driver },
        dispatcher = dbDispatcher,
        readDispatcher = dbDispatcher,
    )

    val eventBus = EventBus()
    val credentialsManager = CredentialsManager()
    val peerCommentsDisk = PeerCommentsDiskCache("/comments".toPath(), FakeFileSystem())
    val scope: CoroutineScope = testScope.backgroundScope

    // homebase-common's InMemorySettings is internal to that module, so tests here carry their own.
    val userPreferences = UserPreferences(MapBackedSettings())

    private val noopUploader = object : OutboxUploader {
        override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
                // Never invoked: the outbox is left offline so rows persist for inspection.
        }
    }

    val outboxSync = OutboxSync(
        databaseManager = databaseManager,
        uploader = noopUploader,
        eventBus = eventBus,
        scope = testScope.backgroundScope,
    )

    val optimisticWriter = OptimisticWriter(
        credentialsManager = credentialsManager,
        dbm = databaseManager,
        eventBus = eventBus,
        outboxSync = outboxSync,
    )

    // Over a MockEngine that 500s — only reached by a payload-bearing send's cache seed.
    private val http = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) })
    private val driveCache = DriveFileProviderCached(http, credentialsManager, fileOps)
    val driveFileProvider: DriveFileProvider = DriveFileProvider(http, credentialsManager, driveCache)
    val payloadReader = testPayloadReader(http, credentialsManager, driveCache, fileOps, own = driveFileProvider)

    val payloadCacheSeeder = PayloadCacheSeeder(driveFileProvider, fileOps)

    val uploadService: UploadService =
        UploadService(
            encryptor = payloadBundleEncryptor,
            outboxSync = outboxSync,
            optimisticWriter = OptimisticWriterPort(optimisticWriter),
            payloadCacheSeeder = payloadCacheSeeder,
        )

    // A MockEngine that 500s: the comment tests only cold-load own posts, so the over-peer query
    // is never reached.
    val driveQueryProvider: DriveQueryProvider = DriveQueryProvider(
        httpClient = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) }),
        credentialsManager = credentialsManager,
    )

    /** The app's real object graph on this env's pieces: what Chat's sign-in sends goes to [chatHttp], [signedIn]'s to [appHttp]. */
    suspend fun withApp(chatHttp: HttpClient, appHttp: HttpClient, signedIn: List<AppSession>, body: suspend (Koin) -> Unit) {
        val apps = AppClients(signedIn.associate { it.app.slug to AppClient(it, appHttp, fileOps, DriveFileProviderCached(appHttp, credentialsManager, fileOps)) })
        val app = koinApplication(createEagerInstances = false) {
            modules(
                allModules + module {
                    single { chatHttp }
                    single { databaseManager }
                    single { credentialsManager }
                    single { eventBus }
                    single { outboxSync }
                    single { uploadService }
                    single { optimisticWriter }
                    single<FileOperationsProvider> { fileOps }
                    single<CoroutineScope> { scope }
                    single { userPreferences }
                    single { peerCommentsDisk }
                    single { apps }
                },
            )
        }
        try {
            body(app.koin)
        } finally {
            app.close()
            close()
        }
    }

    suspend fun login(domain: String = "test.example.com") {
        credentialsManager.setActiveCredentials(
            ApiCredentials.create(
                domain = OdinId(domain),
                clientAccessToken = "test-token",
                sharedSecret = SecureByteArray(ByteArray(16) { 1 }),
            )
        )
    }

    fun close() {
        databaseManager.close()
    }

    suspend fun outboxRow(driveId: kotlin.uuid.Uuid, uniqueId: kotlin.uuid.Uuid): Outbox? =
        databaseManager.outbox.selectByDriveAndUnique(driveId, uniqueId)

    suspend fun outboxCount(): Long = databaseManager.outbox.count()
}

// Returns the bundle verbatim so payload keys survive into the upload request unchanged.
private class PassthroughEncryptor : PayloadBundleEncryptor {
    override suspend fun stageBundle(uniqueId: kotlin.uuid.Uuid, bundle: PayloadBundle?, scope: CoroutineScope) = bundle ?: EMPTY_BUNDLE
    override suspend fun discard(bundle: PayloadBundle) = Unit

    override suspend fun encryptBundle(
        uniqueId: kotlin.uuid.Uuid,
        bundle: PayloadBundle?,
        aesKey: Sba,
        scope: CoroutineScope,
        hashes: ContentHashes?,
    ): PayloadBundle = bundle ?: PayloadBundle(
        payloads = emptyList(),
        thumbnails = emptyList(),
        previewThumbs = emptyList(),
    )
}

// JdbcSqliteDriver is on the jvmTest *runtime* classpath but not the compile classpath, so it can't be named
// directly without a build-file edit.
internal fun newInMemoryJdbcDriver(): SqlDriver {
    val cls = Class.forName("app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver")
    val ctor = cls.getConstructor(String::class.java, java.util.Properties::class.java)
    return ctor.newInstance("jdbc:sqlite:", java.util.Properties()) as SqlDriver
}

private class InMemoryFileOps : FileOperationsProvider {
    private var counter = 0
    private val dir = TestTempDirs.create("feed-test")
    override fun getCacheDirectory(): String = dir
    override fun openFileInput(path: String): InputProvider = throw UnsupportedOperationException()
    override suspend fun readFileBytes(path: String): ByteArray = ByteArray(0)
    override fun deleteTempFile(path: String): Boolean = true
    override fun getFileSize(path: String): Long = 0L
    override suspend fun writeBytesToTempFile(bytes: ByteArray, prefix: String, suffix: String): String =
        "$dir/$prefix${counter++}$suffix"
    override suspend fun writeBytesToShareOutboundFile(bytes: ByteArray, suffix: String): String =
        "$dir/share${counter++}$suffix"
    override suspend fun writeStream(path: String, data: Flow<ByteArray>) {}
}

internal class MapBackedSettings : com.russhwolf.settings.Settings {
    private val backing = mutableMapOf<String, Any>()
    override val keys: Set<String> get() = backing.keys.toSet()
    override val size: Int get() = backing.size
    override fun clear() = backing.clear()
    override fun remove(key: String) { backing.remove(key) }
    override fun hasKey(key: String): Boolean = backing.containsKey(key)
    override fun putInt(key: String, value: Int) { backing[key] = value }
    override fun getInt(key: String, defaultValue: Int): Int = backing[key] as? Int ?: defaultValue
    override fun getIntOrNull(key: String): Int? = backing[key] as? Int
    override fun putLong(key: String, value: Long) { backing[key] = value }
    override fun getLong(key: String, defaultValue: Long): Long = backing[key] as? Long ?: defaultValue
    override fun getLongOrNull(key: String): Long? = backing[key] as? Long
    override fun putString(key: String, value: String) { backing[key] = value }
    override fun getString(key: String, defaultValue: String): String = backing[key] as? String ?: defaultValue
    override fun getStringOrNull(key: String): String? = backing[key] as? String
    override fun putFloat(key: String, value: Float) { backing[key] = value }
    override fun getFloat(key: String, defaultValue: Float): Float = backing[key] as? Float ?: defaultValue
    override fun getFloatOrNull(key: String): Float? = backing[key] as? Float
    override fun putDouble(key: String, value: Double) { backing[key] = value }
    override fun getDouble(key: String, defaultValue: Double): Double = backing[key] as? Double ?: defaultValue
    override fun getDoubleOrNull(key: String): Double? = backing[key] as? Double
    override fun putBoolean(key: String, value: Boolean) { backing[key] = value }
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = backing[key] as? Boolean ?: defaultValue
    override fun getBooleanOrNull(key: String): Boolean? = backing[key] as? Boolean
}
