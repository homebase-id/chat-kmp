package id.homebase.core.config

import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.Md5
import id.homebase.api.youauth.AppCircleDeclaration
import id.homebase.api.youauth.AppPermissionType
import id.homebase.api.youauth.AppRegistrationParams
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.DriveSharingModel
import id.homebase.api.youauth.HomebaseApp
import id.homebase.api.youauth.PermissionExtensionConfig
import id.homebase.api.youauth.TargetDriveAccessRequest
import id.homebase.core.filesync.FilesyncProtocol
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.resources.MR
import id.homebase.resources.location_label
import id.homebase.resources.email_label
import id.homebase.resources.webdrop_label
import id.homebase.resources.photobase_label
import id.homebase.resources.vault_label
import id.homebase.resources.filesync_label
import id.homebase.resources.nav_feed
import id.homebase.resources.contacts
import kotlin.time.Duration.Companion.days
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.StringResource

/**
 * A drive the app mounts for sync, paired with a human-readable label.
 *
 * @param ownerOdinId the **owning identity** when this drive is hosted on a peer (a community
 *   owner's collaborative drive); null for the logged-in user's own drives. When set, the drive is
 *   synced/queried/written over peer and gets a per-owner peer websocket instead of riding the
 *   user's own-host websocket. Nullable with a default so existing serialized registry files (which
 *   predate this field) still parse as own drives.
 */
@Serializable
data class LabeledDrive(
    val drive: TargetDrive,
    val label: String,
    val ownerOdinId: OdinId? = null,
)

/**
 * Central app configuration for authentication, permissions, and drives. Used by both
 * LoginViewModel (for initial auth) and HomeViewModel (for permission checking).
 */
object AppConfig {
    const val APP_NAME = "Homebase - Chat"

    // The slug is odin-core's built-in Chat app's (SystemAppConstants.ChatAppId), so it must stay "chat".
    val APP = HomebaseApp("chat", Uuid.parse("2d781401-3804-4b57-b4aa-d8e4e2ef39f4"))

    // The id as the registration and permission requests write it.
    val APP_ID: String = APP.id.toHexString()

    // Deep link scheme for returning from permission extension
    const val DEEP_LINK_SCHEME = "homebase-fchat"

    const val CREATE_ACCOUNT_CALLBACK_HOST = "create-account-callback"
}

/**
 * Return URL the owner console redirects the browser to once the user has finished
 * extending app permissions. Platform-specific because the mechanism differs:
 *
 * - **Mobile (Android/iOS)**: a custom URL scheme deep link
 *   (`homebase-fchat://permission-callback`) registered on the device.
 * - **Web**: `<base>permission-callback`, which index.html posts back to the opener tab.
 * - **Desktop (JVM)**: a localhost loopback URL handled by the in-process
 *   [id.homebase.api.browser.LocalCallbackServer] (the same server the OAuth login
 *   flow uses). The implementation must ensure the server is running before returning.
 *
 * Invoked at URL-build time (per extend-permissions click) via the lambda in
 * [PermissionExtensionConfig.returnUrl], not at config-build time — so a JVM
 * callback server that was stopped between checks is restarted, and the URL
 * carries a live port.
 */
expect fun returnUrl(): String

/**
 * Return URL the owner data-upgrade page redirects to once the upgrade completes:
 * deep link on mobile, localhost loopback on desktop, the app's own page on web.
 */
expect fun dataUpgradeReturnUrl(): String

/**
 * Return URL the sign-up flow sends the user back to once their new identity is set up,
 * carrying the created domain as `?domain=`. Null where nothing can catch it: the owner
 * console would redirect the browser at a scheme the OS doesn't know, so those platforms
 * ask for no return at all and the user finishes in the browser.
 *
 * Mobile only today — desktop could use [id.homebase.api.browser.LocalCallbackServer] the
 * way [returnUrl] does, once a desktop sign-up is worth the route.
 */
expect fun createAccountReturnUrl(): String?

/**
 * Well-known GUID (N-format) of the circle whose members may see this identity's location in an
 * emergency. Matching by id rather than name survives a rename; the owner-console "manage" deep link
 * uses the same id. Granting it server-side gives the member `ConditionalTemporalRead` on the
 * location drive.
 */
const val EMERGENCY_LOCATION_CIRCLE_ID = "8b5383a5927246f8a666f4f3fcb7392b"

// TypeIds
const val OWNER_FOLLOWER_TYPE_ID = "2cc468af-109b-4216-8119-542401e32f4d"
const val OWNER_CONNECTION_REQUEST_TYPE_ID = "8ee62e9e-c224-47ad-b663-21851207f768"
const val OWNER_CONNECTION_ACCEPTED_TYPE_ID = "79f0932a-056e-490b-8208-3a820ad7c321"
const val OWNER_INTRODUCTION_RECEIVED_TYPE_ID = "f100bfa0-ac4e-468a-9322-bdaf6059ec8a"
const val OWNER_INTRODUCTION_ACCEPTED_TYPE_ID = "f56ee792-56dd-45fd-8f9e-f96bb5d0e3de"
const val OWNER_SHARD_REQUESTED_TYPE_ID = "260e370d-85d5-4ed9-92ed-bb2b36b0f73c"
const val OWNER_RISK_REPORT_GENERATED_TYPE_ID = "959f197f-4f97-4ff1-b36e-eb237b79eda1"
const val FEED_NEW_CONTENT_TYPE_ID = "ad695388-c2df-47a0-ad5b-fc9f9e1fffc9"
const val FEED_NEW_REACTION_TYPE_ID = "37dae95d-e137-4bd4-b782-8512aaa2c96a"
const val FEED_NEW_COMMENT_TYPE_ID = "1e08b70a-3826-4840-8372-18410bfc02c7"

// APP IDs
const val MAIL_APP_ID = "6e8ecfff-7c15-40e4-94f4-d6e83bfb5857"
const val FEED_APP_ID = "5f887d80-0132-4294-ba40-bda79155551d"
const val OWNER_APP_ID = "ac126e09-54cb-4878-a690-856be692da16"
const val COMMUNITY_APP_ID = "77ed6136-6b33-4654-8088-3d89c91e6065"

/**
 * The contacts app, which owns the relationship circles (Friends, Family, Work, Acquaintances)
 * since odin-core #1682. Matches `SystemAppConstants.ContactsAppId`.
 */
const val CONTACTS_APP_ID = "a1a7bd26-7f52-461f-98cf-1f0ec969d97a"

// Drive slugs and drive type slugs. Every drive named in a permission request must carry both: the
// server requires them rather than deriving them. These are the names odin-core already holds for
// the built-in drives this app asks for — see `BuiltinDrives` (`DriveSlug` / `DriveTypeSlug`) in
// odin-core — so they must match exactly, and the type slug is shared by every drive of that type.
private const val CHAT_DRIVE_SLUG = "chat"
private const val CHAT_DRIVE_TYPE_SLUG = "chat"
private const val STICKER_DRIVE_SLUG = "stickers"
private const val STICKER_DRIVE_TYPE_SLUG = "sticker"
private const val CONTACT_DRIVE_SLUG = "contacts"
private const val CONTACT_DRIVE_TYPE_SLUG = "contact"
private const val PROFILE_DRIVE_SLUG = "profile"
private const val PROFILE_DRIVE_TYPE_SLUG = "profile"
private const val FEED_DRIVE_SLUG = "feed"
private const val FEED_DRIVE_TYPE_SLUG = "feed"
private const val PUBLIC_CHANNEL_DRIVE_SLUG = "posts"
private const val CHANNEL_DRIVE_TYPE_SLUG = "channel"
private const val EMAIL_DRIVE_SLUG = "email"
private const val EMAIL_DRIVE_TYPE_SLUG = "email"
const val LOCATION_DRIVE_SLUG = "location"
private const val LOCATION_DRIVE_TYPE_SLUG = "location"
private const val MOMENTS_DRIVE_SLUG = "moments"

/** Moments shares the Lists drive type, so its type slug is "list", not "moments". */
private const val LIST_DRIVE_TYPE_SLUG = "list"
private const val VAULT_DRIVE_SLUG = "vault"
private const val VAULT_DRIVE_TYPE_SLUG = "vault"
private const val WEBDROP_DRIVE_SLUG = "webdrop"
private const val WEBDROP_DRIVE_TYPE_SLUG = "webdrop"

// Labeled drives — drive definition co-located with its human-readable label
val chatLabeledDrive = LabeledDrive(drive = SystemDriveConstants.chatDrive, label = "Chat")
val contactLabeledDrive =
    LabeledDrive(drive = SystemDriveConstants.contactDrive, label = "Contacts")
val profileLabeledDrive = LabeledDrive(drive = SystemDriveConstants.profileDrive, label = "Profile")
val feedLabeledDrive = LabeledDrive(drive = SystemDriveConstants.feedDrive, label = "Feed")
val publicChannelLabeledDrive =
    LabeledDrive(drive = SystemDriveConstants.publicPostChannelDrive, label = "Public Channel")
val momentsLabeledDrive = LabeledDrive(
    drive = TargetDrive(
        alias = Uuid.parse("a85f8562-6c74-4947-896b-619812cafccc"),
        type = Uuid.parse("4338d7d2-f217-486a-8790-a4982644c15f"),
    ),
    label = "Moments",
)

// Vault drive — holds the user's personal documents. Both GUIDs match
// `WellKnownAppDrives.VaultDrive` in odin-core — change one, change both. The type is deliberately
// the Contacts drive's type, so a query by that type returns both drives; odin-core says the same.
val vaultLabeledDrive = LabeledDrive(
    drive = TargetDrive(
        alias = Uuid.parse("f47ac10b-58cc-4372-a567-0e02b2c3d479"),
//        type = Uuid.parse("00000000-0000-0000-0000-000000000001"), // Use this for Frodo or peter.parker.demo.rocks
        type = Uuid.parse("70e92f0f94d05f5c7dcd36466094f3a5"),
    ),
    label = "Vault",
)

// Email setup drive — holds the identity's OpenPGP secret keyrings, the pointer to the
// current one, and the app-password credential files. Optional drive (not in
// [mandatorySyncDrives]); requested through extend-permissions when the user sets email up.
//
// These GUIDs are NOT placeholders and must never change: the server names the same drive to
// authorize every /api/v2/mail call, and the alias IS the drive's storage id. The mirror lives
// in odin-core `src/services/Odin.Services/Drives/WellKnownAppDrives.cs` — change one, change
// both. Read+Write on this drive is what makes this app the identity's email app.
val emailLabeledDrive = LabeledDrive(
    drive = TargetDrive(
        alias = Uuid.parse("92bbcad8-3558-417b-9376-9976c086a674"),
        type = Uuid.parse("37e3480a-4cd7-4a41-a421-ed49866bf07e"),
    ),
    label = "Email",
)

// Stickers drive — modeled exactly on [vaultLabeledDrive] (alias + distinct type
// GUID). The user's saved "My Stickers" tray is one HomebaseFile per sticker on this
// dedicated, synced drive, so the library follows the user across devices via the
// existing sync engine. Like Vault/Moments this is an optional drive (not in
// [mandatorySyncDrives]); it is requested via the extend-permissions flow and mounted
// on demand the first time the user opens the sticker tray or saves a sticker.
//
// The alias is a stable random GUID; the type is the server-provisioned Stickers
// drive type GUID (matches the slot Vault uses for its drive type).
val stickerLabeledDrive = LabeledDrive(
    drive = TargetDrive(
        alias = Uuid.parse("3b9c5f2e-7a41-4d6b-9e0c-8f1a2b3c4d5e"),
        type = Uuid.parse("a8c64b10-7434-494b-8b8c-a2284bd643c8"),
    ),
    label = "Stickers",
)

// Location drive — modeled on [stickerLabeledDrive] (app-generated stable alias GUID +
// drive type GUID). Holds the user's encrypted location history: one file per device
// per UTC hour (see LocationTrackContent). Optional drive (not in [mandatorySyncDrives]);
// requested via the extend-permissions flow and mounted when the user activates the
// Location add-on.
//
// Both GUIDs match `WellKnownAppDrives.LocationDrive` in odin-core — change one, change both.
val locationLabeledDrive = LabeledDrive(
    drive = TargetDrive(
        alias = Uuid.parse("2e191a14-8640-4ebc-b0c8-aaac913f6fa8"),
        type = Uuid.parse("9dbc3bf5-ca24-4d7d-98ca-6933af0ad491"),
    ),
    label = "Location",
)

// WebDrop drive — holds anonymous, client-side-encrypted "drops" (self-destructing share
// links for non-Homebase recipients) plus their owner-encrypted receipts. The only drive
// requested with allowAnonymousRead: a drop must be fetchable by a stranger holding the
// link; confidentiality lives entirely in the AES key carried in the URL fragment.
// Contract: odin-core docs/web-drop-plan.md.
val webDropLabeledDrive = LabeledDrive(
    drive = TargetDrive(
        alias = Uuid.parse("6d1711af-8b93-43ef-b798-b84d51f25828"),
        type = Uuid.parse("edee430a-73d4-49ae-a9ae-2d3091957702"),
    ),
    label = "WebDrop",
)

val filesyncLabeledDrive = LabeledDrive(
    drive = TargetDrive(alias = FilesyncProtocol.DriveAlias, type = FilesyncProtocol.DriveType),
    label = "Filesync",
)

val photosLabeledDrive = LabeledDrive(
    drive = TargetDrive(alias = PhotobaseProtocol.DriveAlias, type = PhotobaseProtocol.DriveType),
    label = "Photos",
)

// Default vault sections — stable UUIDs so re-running onboarding is idempotent
val vaultDefaultSections = listOf(
    Uuid.parse("6da3968b-0edf-41f0-a136-0492034030e2") to "Passports",
    Uuid.parse("0179aec4-b967-4fc9-a42c-5e9e140a4d0f") to "Driving Licenses",
    Uuid.parse("625e53e1-c9b3-425a-bd82-5e9dcfc56852") to "Credit Cards",
)

// Backward-compatible aliases — all existing consumers remain unaffected
val chatTargetDrive = chatLabeledDrive.drive
val contactTargetDrive = contactLabeledDrive.drive
val feedTargetDrive = feedLabeledDrive.drive

// App permissions required (general — excludes feed-specific permissions)
val appPermissions: List<AppPermissionType> =
    listOf(
        AppPermissionType.ReadConnections,
        AppPermissionType.ReadConnectionRequests,
        AppPermissionType.ReadCircleMembers,
        AppPermissionType.SendDataToOtherIdentitiesOnMyBehalf,
        AppPermissionType.ReceiveDataFromOtherIdentitiesOnMyBehalf,
        AppPermissionType.SendPushNotifications,
        AppPermissionType.SendIntroductions,
        // Required to write the owner's standard-profile attributes (in-app profile editor);
        // without it PUT /api/v2/profile/attributes returns 403. Paired with the ProfileDrive
        // Read grant below, which lets the editor read current values to prefill the form.
        AppPermissionType.ManageProfile,
    )

// Target drive access requests (general — excludes feed drive)
val targetDriveAccessRequest: List<TargetDriveAccessRequest> =
    listOf(
        TargetDriveAccessRequest(
            alias = chatTargetDrive.alias.toString(),
            type = chatTargetDrive.type.toString(),
            name = "Chat Drive",
            description = "Drive which contains all the chat messages",
            permissions =
                listOf(
                    DrivePermission.Read,
                    DrivePermission.Write,
                    DrivePermission.React
                ),
            driveSlug = CHAT_DRIVE_SLUG,
            driveTypeSlug = CHAT_DRIVE_TYPE_SLUG,
        ),
        TargetDriveAccessRequest(
            alias = contactTargetDrive.alias.toString(),
            type = contactTargetDrive.type.toString(),
            name = " ",
            description = " ",
            permissions = listOf(DrivePermission.Read, DrivePermission.Write),
            driveSlug = CONTACT_DRIVE_SLUG,
            driveTypeSlug = CONTACT_DRIVE_TYPE_SLUG,
        ),
        // Read-only grant on the ProfileDrive so the in-app profile editor can read the owner's
        // current standard-profile attributes (id + versionTag + values) to prefill the form.
        // Writes don't need drive Write here — they go through the ManageProfile-gated
        // /api/v2/profile/attributes endpoint, not a direct drive upload.
        TargetDriveAccessRequest(
            alias = profileLabeledDrive.drive.alias.toString(),
            type = profileLabeledDrive.drive.type.toString(),
            name = "Profile Drive",
            description = "Drive which contains your profile information",
            permissions = listOf(DrivePermission.Read),
            driveSlug = PROFILE_DRIVE_SLUG,
            driveTypeSlug = PROFILE_DRIVE_TYPE_SLUG,
        ),
    )

val vaultTargetDriveAccessRequest: List<TargetDriveAccessRequest> = listOf(
    TargetDriveAccessRequest(
        alias = vaultLabeledDrive.drive.alias.toString(),
        type = vaultLabeledDrive.drive.type.toString(),
        name = vaultLabeledDrive.label,
        description = "Drive to store your personal documents",
        permissions = listOf(DrivePermission.Read, DrivePermission.Write),
        driveSlug = VAULT_DRIVE_SLUG,
        driveTypeSlug = VAULT_DRIVE_TYPE_SLUG,
    )
)

// Read AND Write: the server requires both. Every mail action writes key material to this
// drive and reads it back, so a half grant is refused (403) rather than half-working.
val emailTargetDriveAccessRequest: List<TargetDriveAccessRequest> = listOf(
    TargetDriveAccessRequest(
        alias = emailLabeledDrive.drive.alias.toString(),
        type = emailLabeledDrive.drive.type.toString(),
        name = emailLabeledDrive.label,
        description = "Drive to store your email keys and mail app passwords",
        permissions = listOf(DrivePermission.Read, DrivePermission.Write),
        driveSlug = EMAIL_DRIVE_SLUG,
        driveTypeSlug = EMAIL_DRIVE_TYPE_SLUG,
    )
)

// Mandatory drives — always mounted; required for the chat app to function.
// Chat and Contacts power messaging.
// See ADDING_ADDON_APPS.md §"Mandatory vs Optional Drives" for the full model.
//
// Profile drive is synced like Chat/Contacts so the owner's standard-profile attributes
// (fileType=77) are indexed locally and available offline (#1105). Display name / avatar
// continue to come from the public `https://{odinId}/pub/profile` endpoint
// (PublicProfileProviderCached) — that's a separate, cache-backed path.
// The feed + public-channel drives are deliberately NOT here: they are Feed's, on its own sign-in, and activate
// through OptionalDriveActivation like Moments/Vault.
val mandatorySyncDrives: List<LabeledDrive> =
    listOf(
        chatLabeledDrive,
        contactLabeledDrive,
        profileLabeledDrive,
    )

// Feed's two drives: alias, type and slugs. [feedAppRegistration] sets what it asks for on them.
private val feedTargetDriveAccessRequest: List<TargetDriveAccessRequest> = listOf(
    TargetDriveAccessRequest(
        alias = feedTargetDrive.alias.toString(),
        type = feedTargetDrive.type.toString(),
        name = "Feed Drive",
        description = " ",
        permissions = listOf(DrivePermission.Read, DrivePermission.Write),
        driveSlug = FEED_DRIVE_SLUG,
        driveTypeSlug = FEED_DRIVE_TYPE_SLUG,
    ),
    TargetDriveAccessRequest(
        type = "8f448716e34cedf9014145e043ca6612",
        alias = Md5.toGuidId("public_channel_drive").toString(),
        name = " ",
        description = " ",
        permissions = listOf(
            DrivePermission.Read,
            DrivePermission.Write,
            DrivePermission.React,
            DrivePermission.Comment
        ),
        driveSlug = PUBLIC_CHANNEL_DRIVE_SLUG,
        driveTypeSlug = CHANNEL_DRIVE_TYPE_SLUG,
    ),
)

// Moments-specific permission config — drive-only, no extra app permissions.
// React is required for the moment + comment reaction toggle endpoint
// (`/group-reactions/toggle`), which the server gates on DrivePermission.React.
val momentsTargetDriveAccessRequest: List<TargetDriveAccessRequest> = listOf(
    TargetDriveAccessRequest(
        alias = momentsLabeledDrive.drive.alias.toString(),
        type = momentsLabeledDrive.drive.type.toString(),
        name = "Moments Drive",
        description = "Drive which contains your saved moments",
        permissions = listOf(
            DrivePermission.Read,
            DrivePermission.Write,
            DrivePermission.React,
        ),
        driveSlug = MOMENTS_DRIVE_SLUG,
        driveTypeSlug = LIST_DRIVE_TYPE_SLUG,
    ),
)

fun getMomentsPermissionExtensionConfig(): PermissionExtensionConfig {
    return PermissionExtensionConfig(
        appId = AppConfig.APP_ID,
        appName = AppConfig.APP_NAME,
        drives = momentsTargetDriveAccessRequest,
        permissions = emptyList(),
        returnUrl = ::returnUrl,
        requester = "moments",
    )
}

// Circle drive requests
val circleDriveTargetRequest: List<TargetDriveAccessRequest> =
    listOf(
        TargetDriveAccessRequest(
            alias = chatTargetDrive.alias.toString(),
            type = chatTargetDrive.type.toString(),
            name = "Chat Drive",
            description = "Drive which contains all the chat messages",
            permissions = listOf(DrivePermission.Write, DrivePermission.React),
            driveSlug = CHAT_DRIVE_SLUG,
            driveTypeSlug = CHAT_DRIVE_TYPE_SLUG,
        )
    )

/**
 * Get the permission extension config for checking missing permissions. Uses the same drives and
 * permissions as the login flow.
 */
fun getPermissionExtensionConfig(): PermissionExtensionConfig {
    return PermissionExtensionConfig(
        appId = AppConfig.APP_ID,
        appName = AppConfig.APP_NAME,
        drives = targetDriveAccessRequest,
        circleDrives = circleDriveTargetRequest,
        permissions = appPermissions,
        returnUrl = ::returnUrl,
        requester = "chat",
    )
}

fun getVaultPermissionExtensionConfig(): PermissionExtensionConfig =
    VAULT_MINI_APP.permissionExtensionConfig(requester = "vault")

// Creating a circle grants Read on the profile drive, which the server only allows with its storage key.
val circleCreateDriveAccessRequest: List<TargetDriveAccessRequest> = listOf(
    TargetDriveAccessRequest(
        alias = profileLabeledDrive.drive.alias.toString(),
        type = profileLabeledDrive.drive.type.toString(),
        name = "Profile Drive",
        description = "Drive which contains your profile information",
        permissions = listOf(DrivePermission.Read),
        driveSlug = PROFILE_DRIVE_SLUG,
        driveTypeSlug = PROFILE_DRIVE_TYPE_SLUG,
        requireStorageKey = true,
    ),
)

fun getCirclePermissionExtensionConfig(): PermissionExtensionConfig {
    return PermissionExtensionConfig(
        appId = AppConfig.APP_ID,
        appName = AppConfig.APP_NAME,
        drives = circleCreateDriveAccessRequest,
        permissions = emptyList(),
        returnUrl = ::returnUrl,
        requester = "circles",
    )
}

fun getEmailPermissionExtensionConfig(): PermissionExtensionConfig =
    EMAIL_MINI_APP.permissionExtensionConfig(requester = "email")

// Stickers-specific permission config — drive-only, no extra app permissions.
// Mirrors the Vault/Moments optional-drive permission shape; the Stickers drive is
// mounted on demand (not in [mandatorySyncDrives]) the first time the user opens the
// sticker tray or saves a sticker.
val stickerTargetDriveAccessRequest: List<TargetDriveAccessRequest> = listOf(
    TargetDriveAccessRequest(
        alias = stickerLabeledDrive.drive.alias.toString(),
        type = stickerLabeledDrive.drive.type.toString(),
        name = stickerLabeledDrive.label,
        description = "Drive to store your saved stickers",
        permissions = listOf(DrivePermission.Read, DrivePermission.Write),
        driveSlug = STICKER_DRIVE_SLUG,
        driveTypeSlug = STICKER_DRIVE_TYPE_SLUG,
    )
)

/** Built in on the server: odin-core EmailApp. Its mail routes take any caller with Read and Write on its drive. */
val EMAIL_APP = HomebaseApp("email", Uuid.parse("4027937f-8a90-4f60-a5c3-18b850398482"), listOf(emailLabeledDrive.drive))

/** Built in on the server: odin-core VaultApp. */
// odin-core's DrivePermission.ReadWrite, which its app definitions grant: an app holds what its circle hands on.
val ODIN_READ_WRITE = listOf(DrivePermission.Read, DrivePermission.Write, DrivePermission.React, DrivePermission.Comment)

val VAULT_APP = HomebaseApp("vault", Uuid.parse("6d38d41a-99f5-4f45-a591-9862d83e1fc8"), listOf(vaultLabeledDrive.drive))

/** Built in on the server: odin-core LocationApp. */
val LOCATION_APP = HomebaseApp("location", Uuid.parse("177d78f6-4084-45f3-b6d1-1f4735936fac"), listOf(locationLabeledDrive.drive))
val WEBDROP_APP = HomebaseApp("webdrop", Uuid.parse("17bbd664-eed2-44d9-a66c-ddd310762b32"), listOf(webDropLabeledDrive.drive))

/** Built in on the server: odin-core FeedApp, whose registration the web Feed app shares. */
val FEED_APP = HomebaseApp("feed", Uuid.parse(FEED_APP_ID), listOf(feedLabeledDrive.drive, publicChannelLabeledDrive.drive))

/** Built in on the server: odin-core ContactsApp, installed on every identity. */
val CONTACTS_APP = HomebaseApp("contacts", Uuid.parse(CONTACTS_APP_ID), listOf(contactLabeledDrive.drive, profileLabeledDrive.drive))

// Location-specific permission config — drive-only, no extra app permissions.
// Mirrors the Vault/Moments optional-drive permission shape.
val locationTargetDriveAccessRequest: List<TargetDriveAccessRequest> = listOf(
    TargetDriveAccessRequest(
        alias = locationLabeledDrive.drive.alias.toString(),
        type = locationLabeledDrive.drive.type.toString(),
        name = "Location Drive",
        description = "Drive which contains your encrypted location history",
        permissions = listOf(DrivePermission.Read, DrivePermission.Write),
        driveSlug = LOCATION_DRIVE_SLUG,
        driveTypeSlug = LOCATION_DRIVE_TYPE_SLUG,
        // A drive this request creates, before the owner's browser does, is Private Share like the server's own.
        sharingModel = DriveSharingModel.SelectiveShare,
    )
)

// Transit read: emergency reads, its circle key copies, and contacts' drive keys; older identities grant it once.
val locationAppPermissions = listOf(AppPermissionType.ReceiveDataFromOtherIdentitiesOnMyBehalf)

val webDropTargetDriveAccessRequest: List<TargetDriveAccessRequest> = listOf(
    TargetDriveAccessRequest(
        alias = webDropLabeledDrive.drive.alias.toString(),
        type = webDropLabeledDrive.drive.type.toString(),
        name = webDropLabeledDrive.label,
        description = "Drive for files you share as self-destructing WebDrop links",
        permissions = listOf(DrivePermission.Read, DrivePermission.Write),
        driveSlug = WEBDROP_DRIVE_SLUG,
        driveTypeSlug = WEBDROP_DRIVE_TYPE_SLUG,
        allowAnonymousRead = true,
        // Anyone reads a drop by the id its link carries; nobody but the owner lists them.
        blockEnumeration = true,
    )
)

/** Email as its Set up registers it, after odin-core's EmailApp. */
val emailAppRegistration = AppRegistrationParams(
    appId = EMAIL_APP.id.toHexString(),
    name = "Homebase - Email",
    appSlug = EMAIL_APP.slug,
    drives = emailTargetDriveAccessRequest.map { it.copy(permissions = ODIN_READ_WRITE, sharingModel = DriveSharingModel.Private) },
    circles = listOf(
        AppCircleDeclaration(
            id = Uuid.parse("e210f78d-11b7-473f-9ca8-a837f7da369d"),
            slug = "email",
            name = "Email",
            description = "Members can use your email drive",
            emoji = "✉️",
            drives = emailTargetDriveAccessRequest.map { it.copy(permissions = ODIN_READ_WRITE, grantOnly = true) },
        ),
    ),
)

/** Vault as its Set up registers it, after odin-core's VaultApp. */
val vaultAppRegistration = AppRegistrationParams(
    appId = VAULT_APP.id.toHexString(),
    name = "Homebase - Vault",
    appSlug = VAULT_APP.slug,
    drives = vaultTargetDriveAccessRequest.map { it.copy(permissions = ODIN_READ_WRITE, sharingModel = DriveSharingModel.Private) },
    circles = listOf(
        AppCircleDeclaration(
            id = Uuid.parse("d6529de8-b0e9-4da5-a1f6-76f272da8346"),
            slug = "vault",
            name = "Vault",
            description = "Members can use your vault",
            emoji = "🔒",
            drives = vaultTargetDriveAccessRequest.map { it.copy(permissions = ODIN_READ_WRITE, grantOnly = true) },
        ),
    ),
    permissions = listOf(AppPermissionType.ReadConnections, AppPermissionType.SendPushNotifications),
)

/** Location as its Set up registers it, after odin-core's LocationApp: an install is the whole definition, circles too. */
val locationAppRegistration = AppRegistrationParams(
    appId = LOCATION_APP.id.toHexString(),
    name = "Homebase - Location",
    appSlug = LOCATION_APP.slug,
    drives = locationTargetDriveAccessRequest.map {
        it.copy(permissions = ODIN_READ_WRITE, attributes = mapOf("temporalReadMaxAgeSeconds" to 7.days.inWholeSeconds.toString()))
    },
    circles = listOf(
        AppCircleDeclaration(
            id = Uuid.parseHex(EMERGENCY_LOCATION_CIRCLE_ID),
            slug = "emergency",
            name = "Emergency Location Access",
            description = "Contains identities granted read access to your location in an emergency",
            emoji = "🚨",
            drives = locationTargetDriveAccessRequest.map { it.copy(permissions = listOf(DrivePermission.ConditionalTemporalRead), grantOnly = true) },
        ),
    ),
    permissions = locationAppPermissions,
)

/** WebDrop as its Set up registers it, after odin-core's WebDropApp: its permission keys mirror Chat's. */
val webDropAppRegistration = AppRegistrationParams(
    appId = WEBDROP_APP.id.toHexString(),
    name = "Homebase - Webdrop",
    appSlug = WEBDROP_APP.slug,
    drives = webDropTargetDriveAccessRequest.map { it.copy(permissions = ODIN_READ_WRITE) },
    circles = listOf(
        AppCircleDeclaration(
            id = Uuid.parse("a510f814-c605-4a5c-8bdd-cc0fbd2f627a"),
            slug = "webdrop",
            name = "Webdrop",
            description = "Members can drop files to you",
            emoji = "📥",
            drives = webDropTargetDriveAccessRequest.map {
                it.copy(permissions = listOf(DrivePermission.Write, DrivePermission.React), grantOnly = true)
            },
        ),
    ),
    // odin-core's WebDropApp's keys (its ManageContacts is left out: nothing here has it or uses it). Not Chat's list,
    // which changes for Chat's own reasons.
    permissions = listOf(
        AppPermissionType.ReadConnections,
        AppPermissionType.ReadConnectionRequests,
        AppPermissionType.ReadCircleMembers,
        AppPermissionType.SendDataToOtherIdentitiesOnMyBehalf,
        AppPermissionType.ReceiveDataFromOtherIdentitiesOnMyBehalf,
        AppPermissionType.SendPushNotifications,
        AppPermissionType.SendIntroductions,
        AppPermissionType.ManageProfile,
    ),
)

/** Feed as odin-core's FeedApp defines it, but its Stickers grant: Stickers is Chat's drive. */
val feedAppRegistration = AppRegistrationParams(
    appId = FEED_APP.id.toHexString(),
    name = "Homebase - Feed",
    appSlug = FEED_APP.slug,
    drives = feedTargetDriveAccessRequest.let { (feed, posts) ->
        listOf(
            feed.copy(permissions = ODIN_READ_WRITE, name = "Feed"),
            posts.copy(permissions = ODIN_READ_WRITE, name = "Public Posts", allowAnonymousRead = true, allowSubscriptions = true),
        )
    },
    circles = listOf(
        AppCircleDeclaration(
            id = Uuid.parse("cb29850c-d326-480b-9c91-deb0fbf061d7"),
            slug = "feed",
            name = "Feed",
            description = "Members can post to your feed",
            emoji = "📣",
            drives = feedTargetDriveAccessRequest.let { (feed, posts) ->
                listOf(
                    feed.copy(permissions = listOf(DrivePermission.Write, DrivePermission.React), grantOnly = true),
                    posts.copy(permissions = listOf(DrivePermission.Read), grantOnly = true),
                )
            },
        ),
    ),
    permissions = listOf(
        AppPermissionType.ReadConnections,
        AppPermissionType.ReadConnectionRequests,
        AppPermissionType.ReadCircleMembers,
        AppPermissionType.ReadWhoIFollow,
        AppPermissionType.ReadMyFollowers,
        AppPermissionType.ManageFeed,
        AppPermissionType.SendDataToOtherIdentitiesOnMyBehalf,
        AppPermissionType.ReceiveDataFromOtherIdentitiesOnMyBehalf,
        AppPermissionType.PublishStaticContent,
        AppPermissionType.SendPushNotifications,
    ),
)

private val photosDrive = TargetDriveAccessRequest(
    alias = photosLabeledDrive.drive.alias.toString(),
    type = photosLabeledDrive.drive.type.toString(),
    name = photosLabeledDrive.label,
    description = "Photos and videos backed up by Homebase Photos",
    // React and Comment: the server gates reactions and comment files on them.
    permissions = listOf(DrivePermission.Read, DrivePermission.Write, DrivePermission.React, DrivePermission.Comment),
    driveSlug = PhotobaseProtocol.DriveSlug,
    driveTypeSlug = PhotobaseProtocol.DriveTypeSlug,
    sharingModel = DriveSharingModel.SelectiveShare,
)

val photobaseAppRegistration = AppRegistrationParams(
    appId = PhotobaseProtocol.App.id.toHexString(),
    name = "Homebase Photos",
    appSlug = PhotobaseProtocol.App.slug,
    drives = listOf(photosDrive),
    circles = listOf(
        AppCircleDeclaration(
            slug = PhotobaseProtocol.CircleSlug,
            name = "Photos",
            description = "People who can see the photos you share through Homebase Photos",
            emoji = "📷",
            drives = listOf(
                photosDrive.copy(
                    permissions = listOf(DrivePermission.Read, DrivePermission.React, DrivePermission.Comment),
                    driveTypeSlug = null,
                    grantOnly = true,
                ),
            ),
        )
    ),
)

// Must match the desktop's own registration exactly (filesync app.rs, permission_request).
private val filesyncDrive = TargetDriveAccessRequest(
    alias = filesyncLabeledDrive.drive.alias.toString(),
    type = filesyncLabeledDrive.drive.type.toString(),
    name = filesyncLabeledDrive.label,
    description = "Files synced with your computers by Homebase Filesync",
    permissions = listOf(DrivePermission.Read, DrivePermission.Write, DrivePermission.React, DrivePermission.Comment),
    driveSlug = FilesyncProtocol.DriveSlug,
    driveTypeSlug = FilesyncProtocol.DriveTypeSlug,
    sharingModel = DriveSharingModel.SelectiveShare,
)

/** What sharing needs from Drive's own grant: the connections it picks people from. */
val filesyncSharingPermissions = listOf(AppPermissionType.ReadConnections)

val filesyncAppRegistration = AppRegistrationParams(
    appId = FilesyncProtocol.App.id.toHexString(),
    name = "Homebase Filesync",
    appSlug = FilesyncProtocol.App.slug,
    drives = listOf(filesyncDrive),
    // The transit keys as the desktop's own registration asks for them.
    permissions = filesyncSharingPermissions + listOf(
        AppPermissionType.ReceiveDataFromOtherIdentitiesOnMyBehalf,
        AppPermissionType.SendDataToOtherIdentitiesOnMyBehalf,
    ),
    circles = listOf(
        AppCircleDeclaration(
            slug = FilesyncProtocol.CircleSlug,
            name = "Filesync",
            description = "People who can see the files you share through Homebase Filesync",
            emoji = "📁",
            drives = listOf(
                // No Write: drive Write lets a member add files anywhere, whatever their share rows say.
                filesyncDrive.copy(
                    permissions = listOf(DrivePermission.Read, DrivePermission.React, DrivePermission.Comment),
                    driveTypeSlug = null,
                    grantOnly = true,
                ),
            ),
        )
    ),
)

/** Contacts as odin-core's ContactsApp defines it: people, connections, introductions, its circles and the profile. */
val contactsAppRegistration = AppRegistrationParams(
    appId = CONTACTS_APP.id.toHexString(),
    name = "Homebase - Contacts",
    appSlug = CONTACTS_APP.slug,
    drives = listOf(
        TargetDriveAccessRequest(
            alias = contactTargetDrive.alias.toString(),
            type = contactTargetDrive.type.toString(),
            name = "Contacts",
            description = "",
            permissions = ODIN_READ_WRITE,
            driveSlug = CONTACT_DRIVE_SLUG,
            driveTypeSlug = CONTACT_DRIVE_TYPE_SLUG,
        ),
        TargetDriveAccessRequest(
            alias = profileLabeledDrive.drive.alias.toString(),
            type = profileLabeledDrive.drive.type.toString(),
            name = "Standard Profile Info",
            description = "",
            permissions = ODIN_READ_WRITE,
            driveSlug = PROFILE_DRIVE_SLUG,
            driveTypeSlug = PROFILE_DRIVE_TYPE_SLUG,
            allowAnonymousRead = true,
        ),
    ),
    circles = listOf(
        AppCircleDeclaration(
            id = Uuid.parse("3d594614-f445-f6b0-0014-e9b77730b833"),
            slug = "friends",
            name = "Friends",
            description = "Your friends",
            emoji = "🤝",
            drives = listOf(
                TargetDriveAccessRequest(
                    alias = profileLabeledDrive.drive.alias.toString(),
                    type = profileLabeledDrive.drive.type.toString(),
                    name = "",
                    description = "",
                    permissions = listOf(DrivePermission.Read),
                    driveSlug = PROFILE_DRIVE_SLUG,
                    driveTypeSlug = PROFILE_DRIVE_TYPE_SLUG,
                    grantOnly = true,
                ),
            ),
        ),
    ),
    permissions = listOf(
        AppPermissionType.ReadConnections,
        AppPermissionType.ReadConnectionRequests,
        AppPermissionType.ReadCircleMembers,
        AppPermissionType.ManageContacts,
        AppPermissionType.ManageProfile,
        AppPermissionType.ReceiveDataFromOtherIdentitiesOnMyBehalf,
        AppPermissionType.SendIntroductions,
    ),
)

data class MiniApp(val app: HomebaseApp, val registration: AppRegistrationParams, val label: StringResource)

// The app's own registration, checked on its own sign-in: Chat has no part in an app's drive.
fun MiniApp.permissionExtensionConfig(
    requester: String,
    // Grants only: a drive that's missing comes back with the app's Set up, never from here.
    drives: List<TargetDriveAccessRequest> = registration.drives.map { it.copy(grantOnly = true) },
    permissions: List<AppPermissionType> = registration.permissions,
) = PermissionExtensionConfig(
    appId = registration.appId,
    appName = registration.name,
    drives = drives,
    permissions = permissions,
    returnUrl = ::returnUrl,
    requester = requester,
)

val LOCATION_MINI_APP = MiniApp(LOCATION_APP, locationAppRegistration, MR.string.location_label)
val VAULT_MINI_APP = MiniApp(VAULT_APP, vaultAppRegistration, MR.string.vault_label)
val EMAIL_MINI_APP = MiniApp(EMAIL_APP, emailAppRegistration, MR.string.email_label)
val WEBDROP_MINI_APP = MiniApp(WEBDROP_APP, webDropAppRegistration, MR.string.webdrop_label)
val PHOTOS_MINI_APP = MiniApp(PhotobaseProtocol.App, photobaseAppRegistration, MR.string.photobase_label)
val FILESYNC_MINI_APP = MiniApp(FilesyncProtocol.App, filesyncAppRegistration, MR.string.filesync_label)
val FEED_MINI_APP = MiniApp(FEED_APP, feedAppRegistration, MR.string.nav_feed)
val CONTACTS_MINI_APP = MiniApp(CONTACTS_APP, contactsAppRegistration, MR.string.contacts)

val MINI_APPS = listOf(
    LOCATION_MINI_APP, VAULT_MINI_APP, EMAIL_MINI_APP, WEBDROP_MINI_APP, PHOTOS_MINI_APP, FILESYNC_MINI_APP, FEED_MINI_APP,
    CONTACTS_MINI_APP,
)

fun miniAppOf(app: HomebaseApp): MiniApp? = MINI_APPS.firstOrNull { it.app == app }

fun chatPermissionRequests(): List<PermissionExtensionConfig> = listOf(
    getPermissionExtensionConfig(),
    getMomentsPermissionExtensionConfig(),
    getStickerPermissionExtensionConfig(),
    getCirclePermissionExtensionConfig(),
)

/** The mini apps' drives Chat still asks for, which its token still uses: its grant trim keeps them. */
fun miniAppDrivesChatAsksFor(): Set<Uuid> {
    val miniAppDrives = MINI_APPS.flatMap { it.app.drives }.map { it.alias }.toSet()
    return chatPermissionRequests().flatMap { it.drives + it.circleDrives.orEmpty() }
        .mapNotNull { Uuid.parseOrNull(it.alias) }.filter { it in miniAppDrives }.toSet()
}

/** Location's own registration as LocationAppPermissions checks it: its drive grant only, answered to "location-app". */
fun getLocationAppPermissionExtensionConfig(): PermissionExtensionConfig = PermissionExtensionConfig(
    appId = LOCATION_APP.id.toHexString(),
    appName = "Location",
    // Its own drive, which its own sign-in syncs and writes: a grant missing there is asked for here.
    drives = locationTargetDriveAccessRequest.map { it.copy(grantOnly = true) },
    permissions = locationAppPermissions,
    returnUrl = ::returnUrl,
    requester = "location-app",
)

// The drive only: what sharing needs besides is asked when sharing is turned on (FilesyncSharingSetup).
fun getFilesyncPermissionExtensionConfig() = FILESYNC_MINI_APP.permissionExtensionConfig(requester = "filesync", permissions = emptyList())

fun getPhotobasePermissionExtensionConfig(): PermissionExtensionConfig =
    PHOTOS_MINI_APP.permissionExtensionConfig(requester = "photobase")

fun getWebDropPermissionExtensionConfig(): PermissionExtensionConfig =
    WEBDROP_MINI_APP.permissionExtensionConfig(requester = "webdrop")

fun getFeedAppPermissionExtensionConfig(): PermissionExtensionConfig =
    FEED_MINI_APP.permissionExtensionConfig(requester = "feed-app")

fun getContactsAppPermissionExtensionConfig(): PermissionExtensionConfig =
    CONTACTS_MINI_APP.permissionExtensionConfig(requester = "contacts-app")

fun getLocationPermissionExtensionConfig(): PermissionExtensionConfig =
    // Location's drive request, not a grant: the owner page may make a missing drive.
    LOCATION_MINI_APP.permissionExtensionConfig(requester = "location", drives = locationTargetDriveAccessRequest)

fun getStickerPermissionExtensionConfig(): PermissionExtensionConfig {
    return PermissionExtensionConfig(
        appId = AppConfig.APP_ID,
        appName = AppConfig.APP_NAME,
        drives = stickerTargetDriveAccessRequest,
        permissions = emptyList(),
        returnUrl = ::returnUrl,
        requester = "stickers",
    )
}
