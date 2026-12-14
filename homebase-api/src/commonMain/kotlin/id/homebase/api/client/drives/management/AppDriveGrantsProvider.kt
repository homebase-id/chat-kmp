package id.homebase.api.client.drives.management

import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.serialization.OdinSystemSerializer
import io.ktor.client.HttpClient
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/** This app's own drive grants, on its own token. */
class AppDriveGrantsProvider(
    httpClient: HttpClient,
    credentialsManager: CredentialsManager,
) : OdinApiProviderBase(httpClient, credentialsManager) {

    /** Gives up this app's grants on [driveIds]; never adds, and the server skips any it must keep. */
    suspend fun dropGrants(driveIds: List<Uuid>) {
        val creds = requireCreds()
        val response = encryptedPostJson(
            url = apiUrl(creds.domain, "/app-drive-management/drop-grants"),
            token = creds.accessToken,
            jsonBody = OdinSystemSerializer.serialize(DropGrantsRequest(driveIds)),
            secret = creds.secret,
        )
        throwForFailure(response)
    }
}

@Serializable
internal data class DropGrantsRequest(val driveIds: List<Uuid>)
