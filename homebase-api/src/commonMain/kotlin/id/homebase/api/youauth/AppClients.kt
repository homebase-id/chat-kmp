package id.homebase.api.youauth

import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.peer.temporal.TemporalDriveReadProvider
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.common.OdinId
import io.ktor.client.HttpClient
import kotlin.uuid.Uuid

/** A mini-app's own clients: what it sends and reads goes with its own token and its own drive keys. */
class AppClient(
    val session: AppSession,
    httpClient: HttpClient,
    fileOperations: FileOperationsProvider,
    driveCache: DriveFileProviderCached,
) {
    private val grant = SecurityContextProvider(httpClient, session.credentials)
    val driveKeys = AppDriveKeys(session, grant::readSecurityContext)
    val uploads = DriveUploadProvider(httpClient, session.credentials, fileOperations, driveKeys)
    val files = DriveFileProvider(httpClient, session.credentials, driveCache, driveKeys)
    val query = DriveQueryProvider(httpClient, session.credentials, driveKeys)
    val temporal = TemporalDriveReadProvider(httpClient, session.credentials, query, files)

    suspend fun signOutIfRefused(): Boolean = session.signOutIfRefused { grant.readSecurityContext() }

    /** What [config] asks that this app's own registration lacks, read on its own token. */
    suspend fun missingPermissions(identity: OdinId, config: PermissionExtensionConfig): PermissionCheckResult =
        PermissionExtensionManager(grant, identity.domainName).getMissingPermissions(config)
}

/** The clients of every app the sign-in names besides this one. */
class AppClients(apps: Map<String, AppClient> = emptyMap()) {
    constructor(flow: YouAuthFlowManager, httpClient: HttpClient, fileOperations: FileOperationsProvider, driveCache: DriveFileProviderCached) :
        this(flow.alsoApps.associate { it.app.slug to AppClient(it, httpClient, fileOperations, driveCache) })

    private val apps = apps.mapKeys { it.key.lowercase() }

    val drives = AppDrives(this.apps.values.flatMap { client -> client.session.app.drives.map { it to client } }.toMap())

    fun of(clientId: String): AppClient = find(clientId) ?: throw UnknownApp(clientId)

    fun find(clientId: String): AppClient? = apps[clientId.lowercase()]
}

/** Work for an app this version's sign-in doesn't name: no sign-in here can ever send it. */
class UnknownApp(clientId: String) : IllegalStateException("$clientId isn't one of the apps this sign-in names")

/**
 * The drives each app owns. While an app is signed in, its drives sync, are read and are heard on its own sign-in; while
 * it isn't (an identity whose owner console hasn't registered the app yet), they stay on Chat's grant.
 */
class AppDrives(owners: Map<TargetDrive, AppClient> = emptyMap()) {
    private val byAlias = owners.mapKeys { it.key.alias }

    fun ownerOf(drive: Uuid): AppClient? = byAlias[drive]?.takeIf { it.session.signedIn }

    val apps: Map<AppClient, List<TargetDrive>> = owners.entries.groupBy({ it.value }, { it.key })
}
