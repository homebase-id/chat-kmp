package id.homebase.api.youauth

import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.upload.DriveUploadProvider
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
}

/** The clients of every app the sign-in names besides this one. */
class AppClients(private val apps: Map<String, AppClient> = emptyMap()) {
    constructor(flow: YouAuthFlowManager, httpClient: HttpClient, fileOperations: FileOperationsProvider, driveCache: DriveFileProviderCached) :
        this(flow.alsoApps.associate { it.clientId to AppClient(it, httpClient, fileOperations, driveCache) })

    fun of(clientId: String): AppClient = apps[clientId] ?: error("$clientId isn't one of the apps this sign-in names")
}
