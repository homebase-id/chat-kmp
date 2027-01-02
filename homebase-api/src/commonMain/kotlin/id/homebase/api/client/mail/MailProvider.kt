package id.homebase.api.client.mail

import co.touchlab.kermit.Logger
import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.UnauthorizedException
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.serialization.OdinSystemSerializer
import io.ktor.client.HttpClient

/**
 * The Email setup app's server surface, /api/v2/mail.
 *
 * Reachable on a plain app token: the server authorizes these calls by the app's Read+Write
 * access to the email drive rather than by a permission key, so nothing here needs the owner
 * console. Bodies ride the usual shared-secret envelope.
 */
class MailProvider(
    httpClient: HttpClient,
    credentialsManager: CredentialsManager,
    statusCredentials: CredentialsManager = credentialsManager,
    private val onRefused: suspend () -> Unit = {},
) : OdinApiProviderBase(httpClient, credentialsManager) {

    private val status = MailStatusReader(httpClient, statusCredentials)

    companion object {
        internal const val TAG = "MailProvider"
        internal const val BASE = "/mail"
    }

    /**
     * Everything the app's entry flow branches on. Never gated: it answers before the email drive
     * exists, which is what lets the app tell "this server has no email" apart from "you have not
     * set it up yet". Asked on [statusCredentials], as Email's own sign-in may not be there yet.
     */
    suspend fun getStatus(): MailAppStatus = status.get()

    /**
     * Creates the mailbox: DKIM keys, DNS records, the account. Idempotent, so a client that was
     * killed mid-setup calls it again instead of tracking where it got to.
     */
    suspend fun ensureMailbox(primaryEmailAddress: String, mode: MailboxMode): MailboxSetupResult = ownToken {
        val creds = requireCreds()
        val response = encryptedPostJson(
            url = apiUrl(creds.domain, "$BASE/setup/mailbox"),
            token = creds.accessToken,
            jsonBody = OdinSystemSerializer.serialize(
                EnsureMailboxRequest(primaryEmailAddress = primaryEmailAddress, mode = mode)
            ),
            secret = creds.secret,
        )
        throwForFailure(response)
        deserialize<MailboxSetupResult>(response.body)
    }

    /**
     * Generates the identity's keyring — the LAST setup step. The server writes it to the email
     * drive before publishing its certificate, so nothing is lost if this app dies right after.
     *
     * [clientEntropyBase64] is optional additional entropy (the shake screen); the server mixes it
     * into its own generator rather than substituting it, and generation is never blocked on it.
     *
     * Generating the OpenPGP key pair here on the client instead would be a little more secure: the
     * private key would never reach the server, which only needs the public certificate for Stalwart.
     */
    suspend fun generateKey(
        primaryEmailAddress: String,
        clientEntropyBase64: String = "",
    ): EmailKeyGenerationResult = ownToken {
        val creds = requireCreds()
        val response = encryptedPostJson(
            url = apiUrl(creds.domain, "$BASE/setup/keys"),
            token = creds.accessToken,
            jsonBody = OdinSystemSerializer.serialize(
                GenerateEmailKeyRequest(
                    primaryEmailAddress = primaryEmailAddress,
                    clientEntropyBase64 = clientEntropyBase64,
                )
            ),
            secret = creds.secret,
        )
        throwForFailure(response)
        deserialize<EmailKeyGenerationResult>(response.body)
    }

    /** Mail already stored is not converted. Switching to encrypted generates a new key. */
    suspend fun setMode(mode: MailboxMode) = ownToken {
        val creds = requireCreds()
        val response = encryptedPostJson(
            url = apiUrl(creds.domain, "$BASE/mode"),
            token = creds.accessToken,
            jsonBody = OdinSystemSerializer.serialize(SetMailboxModeRequest(mode = mode)),
            secret = creds.secret,
        )
        throwForFailure(response)
    }

    /**
     * Issues a mail-client credential. An encrypted mailbox needs its key published first, so this
     * comes AFTER key generation there.
     * The secret is returned once — persist it before showing it.
     */
    suspend fun issueAppPassword(primaryEmailAddress: String, label: String): AppPasswordIssueResult = ownToken {
        val creds = requireCreds()
        val response = encryptedPostJson(
            url = apiUrl(creds.domain, "$BASE/app-passwords"),
            token = creds.accessToken,
            jsonBody = OdinSystemSerializer.serialize(
                IssueAppPasswordRequest(primaryEmailAddress = primaryEmailAddress, label = label)
            ),
            secret = creds.secret,
        )
        throwForFailure(response)
        deserialize<AppPasswordIssueResult>(response.body)
    }

    /**
     * Revokes a credential on the mail server. Deleting our own drive record of it revokes
     * nothing. Idempotent, so reconciling against an id the server no longer knows is fine.
     */
    suspend fun revokeAppPassword(id: String) = ownToken {
        val creds = requireCreds()
        val response = encryptedDelete(
            url = apiUrl(creds.domain, "$BASE/app-passwords/$id"),
            token = creds.accessToken,
            secret = creds.secret,
        )
        throwForFailure(response)
    }

    /** Mailbox state, or available = false when the mail server does not report it. */
    /**
     * Whether email actually works for this identity, as opposed to how far setup got.
     *
     * Runs the same DNS-record and key checks the owner console's Email tab runs — server-side,
     * from the same services — so the two surfaces cannot disagree and nothing is duplicated
     * here. It does DNS lookups plus outbound HTTPS, which is why it is not part of [getStatus]
     * (every login and identity switch); the email home asks it on entry, throttled there.
     */
    suspend fun getHealth(): MailAppHealth = ownToken {
        val creds = requireCreds()
        val response = encryptedGet(
            url = apiUrl(creds.domain, "$BASE/health"),
            token = creds.accessToken,
            secret = creds.secret,
        )
        throwForFailure(response)
        val health = deserialize<MailAppHealth>(response.body)
        Logger.d(tag = TAG) {
            "health: enabled=${health.tenantMailEnabled} activated=${health.activated} " +
                "broken=${health.brokenRecords.size}/${health.records.size} " +
                "errors=${health.errors.size} severity=${health.severity}"
        }
        health
    }

    /** Writes the email DNS records again and sets up outbound sending. Safe to run more than once. */
    suspend fun publishDnsRecords(): MailDnsPublishResult = ownToken {
        val creds = requireCreds()
        val response = encryptedPostJson(
            url = apiUrl(creds.domain, "$BASE/owner/publish-dns-records"),
            token = creds.accessToken,
            jsonBody = "{}",
            secret = creds.secret,
        )
        throwForFailure(response)
        deserialize<MailDnsPublishResult>(response.body)
    }

    suspend fun getMailboxStatus(): MailboxStatusResult = ownToken {
        val creds = requireCreds()
        val response = encryptedGet(
            url = apiUrl(creds.domain, "$BASE/mailbox"),
            token = creds.accessToken,
            secret = creds.secret,
        )
        throwForFailure(response)
        deserialize<MailboxStatusResult>(response.body)
    }

    /**
     * Asks for a message encrypted to the published key, to prove this device's keyring can still
     * read incoming mail. Requires Read+Write on the email drive (403 otherwise) and a published
     * key (400 otherwise).
     */
    suspend fun createRoundTripChallenge(): MailRoundTripChallenge = ownToken {
        val creds = requireCreds()
        val response = encryptedPostJson(
            url = apiUrl(creds.domain, "$BASE/challenge"),
            token = creds.accessToken,
            jsonBody = "{}",
            secret = creds.secret,
        )
        throwForFailure(response)
        deserialize<MailRoundTripChallenge>(response.body)
    }

    // A refusal of the token these go out on ends that sign-in, which asks for its Set up again.
    private suspend inline fun <T> ownToken(block: () -> T): T = try {
        block()
    } catch (e: UnauthorizedException) {
        onRefused()
        throw e
    }
}

@kotlinx.serialization.Serializable
private data class EnsureMailboxRequest(val primaryEmailAddress: String, val mode: MailboxMode)

@kotlinx.serialization.Serializable
private data class SetMailboxModeRequest(val mode: MailboxMode)

@kotlinx.serialization.Serializable
private data class GenerateEmailKeyRequest(
    val primaryEmailAddress: String,
    val clientEntropyBase64: String,
)

@kotlinx.serialization.Serializable
private data class IssueAppPasswordRequest(val primaryEmailAddress: String, val label: String)

private class MailStatusReader(httpClient: HttpClient, credentials: CredentialsManager) : OdinApiProviderBase(httpClient, credentials) {
    suspend fun get(): MailAppStatus {
        val creds = requireCreds()
        val response = encryptedGet(
            url = apiUrl(creds.domain, "${MailProvider.BASE}/status"),
            token = creds.accessToken,
            secret = creds.secret,
        )
        throwForFailure(response)
        val status = deserialize<MailAppStatus>(response.body)
        Logger.d(tag = MailProvider.TAG) {
            "status: enabled=${status.tenantMailEnabled} drive=${status.driveProvisioned} " +
                "mailbox=${status.mailboxProvisioned} activated=${status.activated} mode=${status.mode}"
        }
        return status
    }
}
