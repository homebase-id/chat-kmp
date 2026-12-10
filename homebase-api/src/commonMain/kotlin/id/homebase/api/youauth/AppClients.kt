package id.homebase.api.youauth

import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.peer.temporal.TemporalDriveReadProvider
import id.homebase.api.file.FileOperationsProvider
import io.ktor.client.HttpClient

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
}

/** The clients of every app the sign-in names besides this one. */
class AppClients(apps: Map<String, AppClient> = emptyMap()) {
    constructor(flow: YouAuthFlowManager, httpClient: HttpClient, fileOperations: FileOperationsProvider, driveCache: DriveFileProviderCached) :
        this(flow.alsoApps.associate { it.clientId to AppClient(it, httpClient, fileOperations, driveCache) })

    private val apps = apps.mapKeys { it.key.lowercase() }

    fun of(clientId: String): AppClient = apps[clientId.lowercase()] ?: throw UnknownApp(clientId)
}

/** Work for an app this version's sign-in doesn't name: no sign-in here can ever send it. */
class UnknownApp(clientId: String) : IllegalStateException("$clientId isn't one of the apps this sign-in names")
