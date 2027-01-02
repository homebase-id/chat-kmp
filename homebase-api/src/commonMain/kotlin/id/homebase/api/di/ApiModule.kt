package id.homebase.api.di

import org.koin.core.qualifier.named
import id.homebase.api.youauth.AppClients
import id.homebase.api.youauth.AppDrives
import id.homebase.api.youauth.DriveKeys
import id.homebase.api.youauth.ZkKeyStore
import co.touchlab.kermit.Logger
import id.homebase.api.client.HttpClientProvider
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.diagnostics.ServerIpCapture
import id.homebase.api.client.diagnostics.ServerIpStore
import id.homebase.api.client.connections.ConnectionIntroductionProvider
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.connections.ConnectionRequestProvider
import id.homebase.api.client.connections.IntroductionSender
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.client.contacts.ContactHeaderReader
import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.client.contacts.ContactKeys
import id.homebase.api.client.contacts.ContactPayloadReader
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.api.client.contacts.ContactsProvider
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.client.security.SecurityProvider
import id.homebase.api.client.storage.StorageQuota
import id.homebase.api.client.storage.StorageUsageProvider
import id.homebase.api.client.liverelay.LiveRelayProvider
import id.homebase.api.client.calling.IceServersProvider
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileHttpProvider
import id.homebase.api.client.drives.files.DriveFileOperationsProvider
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.PayloadDownloadService
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.files.RecipientSeals
import id.homebase.api.client.notifications.ScheduledPushOutboxUploader
import id.homebase.api.sync.database.CompositeOutboxUploader
import id.homebase.api.client.drives.files.reactions.DriveFileGroupReactionProvider
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.PublicDriveReader
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.websockets.StunUrlStore
import id.homebase.api.client.identity.PublicIdentityRepository
import id.homebase.api.client.identity.PublicWebsiteReader
import id.homebase.api.client.link.LinkPreviewProvider
import id.homebase.api.client.location.LocationPreviewProvider
import id.homebase.api.client.notifications.PushNotificationApi
import id.homebase.api.client.notifications.ScheduledPushNotificationProvider
import id.homebase.api.client.peer.PeerDriveQueryProvider
import id.homebase.api.client.peer.PeerDriveUploadProvider
import id.homebase.api.client.peer.PeerFileByGlobalTransitProvider
import id.homebase.api.client.peer.PeerNotificationProvider
import id.homebase.api.client.peer.PeerWebSocketManager
import id.homebase.api.client.profile.OwnProfileReader
import id.homebase.api.client.profile.ProfileProvider
import id.homebase.api.client.profile.ProfileRepository
import id.homebase.api.client.profile.PublicProfileProviderCached
import id.homebase.api.client.upgrade.IdentityUpgradeProvider
import id.homebase.api.file.StartupCacheSweep
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.KeyHeaderTransformQueue
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.OutboxUploader
import id.homebase.api.video.VideoPayloadProcessor
import id.homebase.api.video.VideoPreloadService
import id.homebase.api.video.VideoPreloader
import id.homebase.api.video.videoAccess
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.api.youauth.UsernameStorage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import io.ktor.client.HttpClient
import org.koin.core.module.dsl.factoryOf
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.module

/** The contact, profile and connection calls' sign-in: Contacts' own, never this app's. */
val ContactsCredentials = named("contactsCredentials")

val apiModule = module {
    single { DatabaseManager.appDb }

    single<CoroutineScope> {
        val handler = CoroutineExceptionHandler { _, e ->
            Logger.e(throwable = e, tag = "AppScope") { "Unhandled coroutine exception" }
        }
        CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
    }

    // this creates the HttpClient
    single { HttpClientProvider.create(get()) }

    // Constructed via the lambda DSL (not singleOf) so Kotlin's default values for
    // the compressor/probe params are honored — Koin's constructor DSL would instead
    // try to resolve VideoCompressor/VideoProber from the graph (they aren't bound)
    // and fail at first video send.
    single { VideoPayloadProcessor(get()) }
    single {
        val reader = get<PayloadReader>()
        VideoPreloader({ reader.videoAccess(it.location) }, get())
    }
    singleOf(::VideoPreloadService)
    singleOf(::CredentialsManager)
    // This app's own zero-knowledge keys; a mini-app's providers are built with its own (AppClients).
    single<DriveKeys> { ZkKeyStore }
    singleOf(::OwnProfileReader)
    singleOf(::OwnerSessionRepository)
    // Last-known-good owner-server IP: the store + the production-capture bridge (its init arms
    // the global registry the Android and desktop OkHttp EventListener forwards to).
    singleOf(::ServerIpStore)
    single { ServerIpCapture(get(), get(), get()) }
    singleOf(::PublicIdentityRepository)
    factoryOf(::PublicWebsiteReader)
    singleOf(::DriveFileHttpProvider)
    single { DriveFileProviderCached(get(), get(), get(), getOrNull()) }
    // Composite outbox uploader: drive transit + the scheduled-push shim (offline-durable
    // schedule/cancel of reminder pushes, reconciled against the server via tagId; see
    // ScheduledPushOutboxUploader).
    single { DriveOutboxUploader(get(), get(), get(), get(), get(), get(), get(), get(), get(), get()) }
    single { ScheduledPushOutboxUploader(get()) }
    single<OutboxUploader> { CompositeOutboxUploader(get(), get()) }
    // Explicit `single` (not `singleOf`) because the ctor's background-assertion factory is
    // an intentional Kotlin default the container can't resolve reflectively.
    factoryOf(::StorageUsageProvider)
    factoryOf(::SecurityProvider)
    singleOf(::StorageQuota)
    single {
        OutboxSync(
            databaseManager = get(),
            uploader = get(),
            eventBus = get(),
            scope = get<CoroutineScope>(),
            storageQuota = get(),
        )
    }
    single { KeyHeaderTransformQueue(get(), get(), get(), get<CoroutineScope>()) }

    // YouAuthFlowManager is bound in homebase-core's AppModule where the platform
    // singletons (ImageLoader, FileOperationsProvider) needed by its
    // clearPlatformCaches hook are available. See homebase-core/.../AppModule.kt.

    single { UsernameStorage() }

    factoryOf(::DriveQueryProvider)
    factoryOf(::PublicDriveReader)
    factoryOf(::DriveUploadProvider)

    factoryOf(::DriveFileProvider)
    factoryOf(::PayloadDownloadService)
    factory {
        val koin = getKoin()
        // Resolved on first read: the app clients are built after the reader's first users.
        val appDrives by lazy { koin.getOrNull<AppDrives>() }
        // An app with no sign-in here reads nothing until it's set up.
        PayloadReader(
            get(), get(), get(),
            appFiles = { drive -> appDrives?.appOf(drive)?.also { it.session.ready() }?.files },
            appPeerFiles = { app -> koin.get<AppClients>().of(app).also { it.session.ready() }.peerFiles },
        )
    }
    factoryOf(::DriveFileOperationsProvider)
    factoryOf(::DriveFileGroupReactionProvider)

    factoryOf(::ConnectionNetworkProvider)
    factoryOf(::PeerDriveQueryProvider)
    factoryOf(::PeerFileByGlobalTransitProvider)
    factoryOf(::PeerDriveUploadProvider)
    factoryOf(::PeerNotificationProvider)
    factoryOf(::LiveRelayProvider)
    factoryOf(::IceServersProvider)
    // Single: one set of peer (owner-hosted) websocket connections per app session; reset on logout
    // via AuthConnectionCoordinator.disconnect(). Uses its own internal scope (default ctor arg).
    single {
        PeerWebSocketManager(
            credentialsManager = get(),
            peerNotificationProvider = get(),
            eventBus = get(),
            databaseManager = get(),
        )
    }
    factory { ConnectionRequestProvider(get(), get(ContactsCredentials)) }
    factory(ContactsCredentials) { ConnectionNetworkProvider(get(), get(ContactsCredentials)) }
    factory { ConnectionIntroductionProvider(get(), get(ContactsCredentials)) } bind IntroductionSender::class
    // Single so the per-contact AES-key cache used by setContactImage survives across calls.
    // ContactHeaderReader adapts DriveFileProvider's header-by-uid read so ContactsProvider stays
    // off the heavier drive-file/caching graph.
    single<ContactHeaderReader> {
        val koin = getKoin()
        val appDrives by lazy { koin.getOrNull<AppDrives>() }
        val driveFileProvider = get<DriveFileProvider>()
        ContactHeaderReader { driveId, uniqueId ->
            (appDrives?.appOf(driveId)?.files ?: driveFileProvider).getFileHeaderByUid(driveId, uniqueId)
        }
    }
    // A contact's on-demand payloads (ext_data bios, appextdata): the list header omits per-payload IVs, so the
    // server supplies the key. The seam keeps ContactRepository fakeable in tests.
    single<ContactPayloadReader> {
        val reader = get<PayloadReader>()
        ContactPayloadReader { driveId, fileId, payloadKey ->
            reader.bytesWithServerKey(PayloadLocation.Own(driveId, fileId), payloadKey)
        }
    }
    single { ContactsProvider(get(), get(ContactsCredentials), get()) }
    singleOf(::ContactRepository)
    single { ContactKeys(get<HttpClient>(), get(), get(), get(), get()) }
    single { RecipientSeals(get<ContactKeys>()) }
    single { AvatarResolver(get<ContactRepository>().contacts) }
    // Owner profile-attribute editor; needs ManageProfile and Read on the ProfileDrive.
    factory { ProfileProvider(get(), get(ContactsCredentials)) }
    factory { ProfileRepository(DriveQueryProvider(get(), get(ContactsCredentials), get()), get()) }
    factoryOf(::IdentityUpgradeProvider)
    singleOf(::PublicProfileProviderCached)
    // The single supported entry point for a peer's name/avatar/profile; the provider above
    // is internal to this module so nothing else can reach /pub/profile or /pub/image.
    single {
        ContactInfoGateway(
            contactRepository = { get() },
            publicProfiles = get(),
            payloadReader = get(),
            contactHeaders = get(),
            ownPhoto = { odinId -> get<OwnProfileReader>().read(odinId)?.photo },
        )
    }

    single { SecurityContextProvider(get(), get()) }
    factoryOf(::PushNotificationApi)
    factoryOf(::ScheduledPushNotificationProvider)
    singleOf(::LinkPreviewProvider)
    singleOf(::LocationPreviewProvider)

    single { EventBus() }
    single(createdAtStart = true) {
        StunUrlStore(get(), get<CredentialsManager>().credentialsFlow.map { it?.domain?.domainName }, get<CoroutineScope>())
    }

    single { StartupCacheSweep(get()) }
}
