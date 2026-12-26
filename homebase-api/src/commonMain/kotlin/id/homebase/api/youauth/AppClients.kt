package id.homebase.api.youauth

import id.homebase.api.client.UnauthorizedException
import id.homebase.api.client.connections.CircleShareKeyProvider
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.follow.FollowProvider
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileHttpProvider
import id.homebase.api.client.drives.files.DriveFileOperationsProvider
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.reactions.DriveFileGroupReactionProvider
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.shares.DriveShareProvider
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.peer.PeerDriveQueryProvider
import id.homebase.api.client.peer.PeerDriveUploadProvider
import id.homebase.api.client.peer.PeerFileByGlobalTransitProvider
import id.homebase.api.client.peer.temporal.TemporalDriveReadProvider
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.common.OdinId
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlin.uuid.Uuid

/** A mini-app's own clients: what it sends and reads goes with its own token and its own drive keys. */
class AppClient(
    val session: AppSession,
    httpClient: HttpClient,
    fileOperations: FileOperationsProvider,
    driveCache: DriveFileProviderCached,
) {
    val grant = SecurityContextProvider(httpClient, session.credentials)
    val follows = FollowProvider(httpClient, session.credentials, loadSignIn = { session.ready() })
    val driveKeys = AppDriveKeys(session, grant::readSecurityContext)
    val uploads = DriveUploadProvider(httpClient, session.credentials, fileOperations, driveKeys)
    val files = DriveFileProvider(httpClient, session.credentials, driveCache, driveKeys)
    val query = DriveQueryProvider(httpClient, session.credentials, driveKeys)
    val temporal = TemporalDriveReadProvider(httpClient, session.credentials, query, files)
    val reactions = DriveFileGroupReactionProvider(httpClient, session.credentials)
    val fileHttp = DriveFileHttpProvider(httpClient, session.credentials)
    val peerFiles = PeerFileByGlobalTransitProvider(httpClient, session.credentials, fileHttp, driveCache)
    val operations = DriveFileOperationsProvider(httpClient, session.credentials)
    val peerUploads = PeerDriveUploadProvider(httpClient, session.credentials, fileOperations)
    val connections = ConnectionNetworkProvider(httpClient, session.credentials)
    val shareKeys = CircleShareKeyProvider(httpClient, session.credentials)
    val driveShares = DriveShareProvider(httpClient, session.credentials)
    val peerQuery = PeerDriveQueryProvider(httpClient, session.credentials)

    suspend fun signOutIfRefused(): Boolean = session.signOutIfRefused { grant.readSecurityContext() }

    /**
     * A change to one of this app's circles. Giving access needs this app's own sign-in; taking it away falls back to
     * [chat] while this app isn't signed in here, so someone can always be removed. A refused token signs it out.
     */
    suspend fun <T> changeCircle(chat: ConnectionNetworkProvider, takesAway: Boolean, change: suspend ConnectionNetworkProvider.() -> T): T {
        if (!session.ready()) return if (takesAway) chat.change() else throw AppNotSignedIn(session.app.slug)
        return try {
            connections.change()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (e is UnauthorizedException) {
                try {
                    signOutIfRefused()
                } catch (c: CancellationException) {
                    throw c
                } catch (probe: Exception) {
                    e.addSuppressed(probe)
                }
            }
            // Signed out by this refusal or by any other path meanwhile.
            if (takesAway && !session.signedIn) chat.change() else throw e
        }
    }

    /** What [config] asks that this app's own registration lacks, read on its own token. */
    suspend fun missingPermissions(identity: OdinId, config: PermissionExtensionConfig): PermissionCheckResult =
        grant.missingPermissions(identity, config)
}

/** With [isRecentFine] an answer from seconds ago will do when nothing is missing in it. */
suspend fun SecurityContextProvider.missingPermissions(
    identity: OdinId,
    config: PermissionExtensionConfig,
    isRecentFine: Boolean = false,
): PermissionCheckResult {
    val manager = PermissionExtensionManager(this, identity.domainName)
    if (isRecentFine) {
        val recent = recentSecurityContext()?.let { manager.getMissingPermissions(config, it) }
        if (recent == PermissionCheckResult.AllGranted) return recent
    }
    return manager.getMissingPermissions(config)
}

/** As [missingPermissions], with a failed read thrown as it is: a lost connection isn't the server's answer. */
suspend fun SecurityContextProvider.readMissingPermissions(identity: OdinId, config: PermissionExtensionConfig): PermissionCheckResult =
    PermissionExtensionManager(this, identity.domainName).getMissingPermissions(config, readSecurityContext())

/** The clients of every app the sign-in names besides this one. */
class AppClients(apps: Map<String, AppClient> = emptyMap()) {
    constructor(
        flow: YouAuthFlowManager,
        httpClient: HttpClient,
        fileOperations: FileOperationsProvider,
        driveCache: DriveFileProviderCached,
    ) : this(flow.alsoApps.associate { it.app.slug to AppClient(it, httpClient, fileOperations, driveCache) })

    private val apps = apps.mapKeys { it.key.lowercase() }

    val drives = AppDrives(this.apps.values.flatMap { client -> client.session.app.drives.map { it to client } })

    fun of(clientId: String): AppClient = find(clientId) ?: throw UnknownApp(clientId)

    fun find(clientId: String): AppClient? = apps[clientId.lowercase()]

    fun find(appId: Uuid): AppClient? = apps.values.firstOrNull { it.session.app.id == appId }
}

/** Work for an app this version's sign-in doesn't name: no sign-in here can ever send it. */
class UnknownApp(clientId: String) : IllegalStateException("$clientId isn't one of the apps this sign-in names")

/** The drives each app owns, synced, uploaded to and heard on that app's sign-in only. */
class AppDrives(owners: List<Pair<TargetDrive, AppClient>> = emptyList()) {
    init {
        require(owners.map { it.first.alias }.toSet().size == owners.size) { "a drive has one owning app" }
    }

    private val byAlias = owners.associate { (drive, app) -> drive.alias to app }

    fun appOf(drive: Uuid): AppClient? = byAlias[drive]

    val apps: Map<AppClient, List<TargetDrive>> = owners.groupBy({ it.second }, { it.first })

    /** Loads each app's sign-in, as a start whose keychain was locked couldn't yet. */
    suspend fun load() = apps.keys.forEach { it.session.ready() }
}
