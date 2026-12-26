package id.homebase.api.youauth

import co.touchlab.kermit.Logger
import id.homebase.api.client.ApiResponse
import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import io.ktor.client.HttpClient
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlin.coroutines.cancellation.CancellationException
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Provider for fetching security context from the API. */
class SecurityContextProvider(
    httpClient: HttpClient,
    credentialsManager: CredentialsManager,
    // Not a TimeSource: on phones that stands still while they sleep.
    private val clock: Clock = Clock.System,
) : OdinApiProviderBase(httpClient, credentialsManager) {

    companion object {
        private const val TAG = "SecurityContextProvider"
        private const val OWN_CONTEXT = "/auth/context"
        private val RECENT = 10.seconds
    }

    //TODO: Move to OdinSystemSerializer
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Fetch the security context for the current session.
     *
     * For owner API type, returns a minimal context with owner security level. For app API type,
     * fetches from /security/context and parses drive permissions.
     */
    suspend fun getSecurityContext(): SecurityContext? = fetchContext(OWN_CONTEXT)

    /**
     * As [getSecurityContext], with the failure thrown as it is: a server answer isn't a network failure.
     * With [isRecentFine] the [recentSecurityContext] will do.
     */
    suspend fun readSecurityContext(isRecentFine: Boolean = false): SecurityContext =
        (if (isRecentFine) recentSecurityContext() else null) ?: readContext(OWN_CONTEXT)

    private class Answer(val token: String, val context: SecurityContext, val at: Instant)

    @Volatile private var latest: Answer? = null

    /** The last answer, when it's this sign-in's and seconds old: at a start several parts ask at about the same time. */
    suspend fun recentSecurityContext(): SecurityContext? {
        val token = requireCreds().accessToken
        return latest?.takeIf { it.token == token && clock.now() - it.at in Duration.ZERO..RECENT }?.context
    }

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
        latest = null
    }

    /**
     * What [odinId] grants the signed-in identity. Null on any failure, including a 404 from a server
     * that predates the route.
     */
    suspend fun getPeerSecurityContext(odinId: OdinId): SecurityContext? =
        fetchContext("/peer/$odinId/auth/context")

    private suspend fun readContext(path: String): SecurityContext {
        val credentials = requireCreds()
        val response: ApiResponse = encryptedGet(
            url = apiUrl(credentials.domain, path),
            token = credentials.accessToken,
            secret = credentials.secret
        )
        throwForFailure(response)
        return parseSecurityContext(response.body).also {
            if (path == OWN_CONTEXT) latest = Answer(credentials.accessToken, it, clock.now())
        }
    }

    private suspend fun fetchContext(path: String): SecurityContext? {
        return try {
            readContext(path)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Error fetching security context ($path): ${e.message}" }
            null
        }
    }

    /** Parse the JSON response into SecurityContext, converting string permissions to enums. */
    private fun parseSecurityContext(jsonString: String): SecurityContext {
        val root = json.parseToJsonElement(jsonString).jsonObject

        val callerJson = root["caller"]?.jsonObject
        val caller =
            CallerContext(
                odinId = callerJson?.get("odinId")?.jsonPrimitive?.contentOrNull,
                securityLevel =
                    callerJson?.get("securityLevel")?.jsonPrimitive?.contentOrNull
                        ?: "anonymous",
            )

        val permissionContextJson = root["permissionContext"]?.jsonObject
        val permissionGroupsJson =
            permissionContextJson?.get("permissionGroups")?.jsonArray ?: JsonArray(emptyList())

        val permissionGroups =
            permissionGroupsJson.map { groupElement ->
                parsePermissionGroup(groupElement.jsonObject)
            }

        return SecurityContext(
            caller = caller,
            permissionContext = PermissionContext(permissionGroups = permissionGroups)
        )
    }

    private fun parsePermissionGroup(groupJson: JsonObject): PermissionGroup {
        val driveGrantsJson = groupJson["driveGrants"]?.jsonArray
        val driveGrants =
            driveGrantsJson?.map { grantElement -> parseDriveGrant(grantElement.jsonObject) }

        val permissionSetJson = groupJson["permissionSet"]?.jsonObject
        val permissionSet =
            if (permissionSetJson != null) {
                val keys =
                    permissionSetJson["keys"]?.jsonArray?.map { it.jsonPrimitive.int }
                        ?: emptyList()
                PermissionSet(keys = keys)
            } else null

        return PermissionGroup(driveGrants = driveGrants, permissionSet = permissionSet)
    }

    private fun parseDriveGrant(grantJson: JsonObject): DriveGrant {
        val permissionedDriveJson =
            grantJson["permissionedDrive"]?.jsonObject
                ?: throw IllegalArgumentException("Missing permissionedDrive")

        val driveJson =
            permissionedDriveJson["drive"]?.jsonObject
                ?: throw IllegalArgumentException("Missing drive")

        val drive =
            DriveReference(
                alias = driveJson["alias"]?.jsonPrimitive?.contentOrNull ?: "",
                type = driveJson["type"]?.jsonPrimitive?.contentOrNull ?: ""
            )

        // Parse permission - can be string or array
        val permissionElement = permissionedDriveJson["permission"]
        val permissions = parsePermission(permissionElement)

        return DriveGrant(
            permissionedDrive = PermissionedDrive(drive = drive, permission = permissions),
            hasStorageKey = grantJson["hasStorageKey"]?.jsonPrimitive?.booleanOrNull ?: false,
            zkAppKeyEncryptedStorageKey = grantJson["zkAppKeyEncryptedStorageKey"]?.jsonPrimitive?.contentOrNull,
            zkStorageKeyEncryptedWriteOnlyPrivateKey = grantJson["zkStorageKeyEncryptedWriteOnlyPrivateKey"]?.jsonPrimitive?.contentOrNull,
            isZeroKnowledge = grantJson["isZeroKnowledge"]?.jsonPrimitive?.booleanOrNull ?: false,
        )
    }

    /**
     * Convert permission from API format to DrivePermissionType list. Handles both string format
     * ("ReadWrite") and array format.
     */
    private fun parsePermission(element: JsonElement?): List<DrivePermission> {
        if (element == null) return emptyList()

        return when (element) {
            is JsonPrimitive -> {
                // String permission like "ReadWrite", "All", etc.
                DrivePermission.fromNames(element.contentOrNull ?: "")
            }

            is JsonArray -> {
                // Array of permission values
                element.mapNotNull {
                    val value = it.jsonPrimitive.int
                    DrivePermission.entries.find { type -> type.value == value }
                }
            }

            else -> emptyList()
        }
    }
}

/** Get unique drives with highest permission by merging permissions for same alias/type. */
fun getUniqueDrivesWithHighestPermission(grants: List<DriveGrant>): List<DriveGrant> {
    return grants.fold(mutableListOf()) { result, grantedDrive ->
        val existingIndex =
            result.indexOfFirst { driveGrant ->
                driveGrant.permissionedDrive.drive.alias ==
                        grantedDrive.permissionedDrive.drive.alias &&
                        driveGrant.permissionedDrive.drive.type ==
                        grantedDrive.permissionedDrive.drive.type
            }

        if (existingIndex != -1) {
            // Merge permissions
            val existing = result[existingIndex]
            val mergedPermissions =
                (existing.permissionedDrive.permission +
                        grantedDrive.permissionedDrive.permission)
                    .distinct()
            result[existingIndex] =
                DriveGrant(
                    permissionedDrive =
                        PermissionedDrive(
                            drive = existing.permissionedDrive.drive,
                            permission = mergedPermissions
                        ),
                    hasStorageKey = existing.hasStorageKey || grantedDrive.hasStorageKey
                )
        } else {
            result.add(grantedDrive)
        }
        result
    }
}

@Serializable
internal data class DropGrantsRequest(val driveIds: List<Uuid>)
