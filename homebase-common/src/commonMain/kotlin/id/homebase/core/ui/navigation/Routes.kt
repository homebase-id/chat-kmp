package id.homebase.core.ui.navigation

import kotlin.jvm.JvmField
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Companion = this on each object route: the serializer lookup tries a static Companion first, and a missing one costs a thrown exception.
@Serializable
sealed class Route {

    @Serializable
    @SerialName("app-loading")
    data object AppLoading : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("login")
    data object Login : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("home")
    data object Home : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("settings")
    data object Settings : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("profile-avatar-edit")
    data object ProfileAvatarEdit : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("profile-card")
    data class ProfileCard(val sentCard: Boolean = false, val sentCircleId: String? = null) : Route()

    @Serializable
    @SerialName("profile-card-editor")
    data class ProfileCardEditor(val design: Boolean = false) : Route()

    @Serializable
    @SerialName("profile-card-viewer")
    data class ProfileCardViewer(val odinId: String) : Route()

    @Serializable
    @SerialName("create-conversation")
    data object CreateConversation : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("create-conversation-select-members")
    data object CreateConversationSelectMembers : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("create-conversation-group")
    data class CreateConversationGroup(val contactIds: List<String>) : Route()

    @Serializable
    @SerialName("message")
    data class MessageInfo(val conversationId: String, val messageId: String, val fileId: String) :
        Route()

    @Serializable
    @SerialName("archived-conversations")
    data object ArchivedConversations : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("conversation")
    data object ChatList : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("conversation-settings")
    data class ConversationSettings(val conversationId: String) : Route()

    @Serializable
    @SerialName("conversation-media")
    data class ConversationMedia(val conversationId: String) : Route()

    @Serializable
    @SerialName("group-settings")
    data class GroupSettings(val conversationId: String) : Route()

    @Serializable
    @SerialName("group-add-members")
    data class GroupAddMembers(val conversationId: String) : Route()

    @Serializable
    @SerialName("group-edit")
    data class GroupEdit(val conversationId: String) : Route()

    @Serializable
    @SerialName("examples")
    data object Examples : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("notification-settings")
    data object NotificationSettings : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("appearance-settings")
    data object AppearanceSettings : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("help")
    data object Help : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("developer-menu")
    data object DeveloperMenu : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("dev-scheduled-push-test")
    data object DevScheduledPushTest : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("dev-call-lab")
    data object DevCallLab : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("storage-settings")
    data object StorageSettings : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("account-settings")
    data object AccountSettings : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("media-settings")
    data object MediaSettings : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("keyboard-settings")
    data object KeyboardSettings : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("defragmenter")
    data object Defragmenter : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("email")
    data object Email : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("email-thunderbird")
    data object EmailThunderbirdSetup : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("email-secrets")
    data object EmailSecrets : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("email-mode-switch")
    data object EmailModeSwitch : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("vault")
    data object Vault : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("webdrop")
    data object WebDrop : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("filesync")
    data object Filesync : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("photobase")
    data object Photobase : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("photo-backup-keep-open")
    data object PhotoBackupKeepOpen : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("photo-backup-status")
    data object PhotoBackupStatus : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("photo-library")
    data object PhotoLibrary : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("photo-moment-albums")
    data object PhotoMomentAlbums : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("photo-gallery")
    data class PhotoGalleryView(val key: String) : Route()

    // Not a tab: pushed over the screen that needs Filesync, and pops back to it once set up.
    @Serializable
    @SerialName("filesync-setup")
    data object FilesyncSetup : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("filesync-trash")
    data object FilesyncTrash : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("filesync-recent")
    data object FilesyncRecent : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("opened-file")
    data class OpenedFile(val path: String, val name: String, val mimeType: String? = null, val sizeBytes: Long = 0) : Route()

    @Serializable
    @SerialName("vault-entry-detail")
    data class VaultEntryDetail(val fileId: String, val sectionTitle: String) : Route()

    @Serializable
    @SerialName("vault-note-editor")
    data class VaultNoteEditor(
        val sectionId: String?,
        val entryId: String? = null,
    ) : Route()

    @Serializable
    @SerialName("contactbook")
    data object ContactBook : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("contactbook-detail")
    data class ContactBookDetail(val uniqueId: String, val odinId: String? = null) : Route()

    /** Generic "add contact to circle" picker — reachable from any circle in the Contact
     *  Book's Circles tab, not just emergency location access. */
    @Serializable
    @SerialName("contactbook-circle-member-add")
    data class CircleMemberAdd(val circleId: String, val circleName: String) : Route()

    /** Contacts that qualify for one of this app's circles but are not in it yet. */
    @Serializable
    @SerialName("contactbook-enrollment-candidates")
    data object EnrollmentCandidates : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("contactbook-add")
    // identityOnly: launched from a chat flow, where a contact is only useful if it has a
    // Homebase ID (you can't message someone without one) — so the manual-entry affordances
    // are hidden and the screen stays a Homebase ID lookup.
    data class AddContact(val identityOnly: Boolean = false) : Route()

    @Serializable
    @SerialName("feed")
    data object Feed : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("post_detail")
    data class PostDetail(
        val postId: String,
        // Set for a quoted post that may be on none of our drives: read from its author over peer.
        val authorOdinId: String? = null,
        val channelId: String? = null,
        val permalink: String? = null,
    ) : Route()

    @Serializable
    @SerialName("post_compose")
    data class PostCompose(val embeddedPostJson: String? = null, val fromShare: Boolean = false) : Route()

    @Serializable
    @SerialName("feed_following")
    data object Following : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("moments")
    data object Moments : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("moment-detail")
    data class MomentDetail(
        val momentId: String,
        /**
         * Optional payload-key to land the detail screen's carousel on a
         * specific media item — e.g. when the user tapped one cell of a
         * multi-image post in the feed. `null` (or unmatched) starts at
         * page 0.
         */
        val initialPayloadKey: String? = null,
        /**
         * When true, the detail screen opens with its comments sheet already
         * expanded — used by the timeline card's comment button so a tap
         * lands the user straight in the comment thread. Only honoured on the
         * initial page; vertically-swiped neighbours start with comments
         * collapsed.
         */
        val openComments: Boolean = false,
    ) : Route()

    /** One chat's moments in the Timeline, scrolled to the first of [momentIds] that is among them. */
    @Serializable
    @SerialName("chat-moments")
    data class ChatMoments(val conversationId: String, val momentIds: List<String> = emptyList()) : Route()

    /** [MomentDetail] for [ChatMoments]: pages through the same chat's moments. */
    @Serializable
    @SerialName("chat-moment-detail")
    data class ChatMomentDetail(
        val conversationId: String,
        val momentId: String,
        val initialPayloadKey: String? = null,
        val openComments: Boolean = false,
    ) : Route()

    @Serializable
    @SerialName("moment-compose")
    data object MomentCompose : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("moment-audience")
    data object MomentAudience : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("create-moment-group")
    data object CreateMomentGroup : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("apps-settings")
    data object AppsSettings : Route() { @JvmField internal val Companion = this }

    /** [page] names an `AppsPage` in homebase-core. */
    @Serializable
    @SerialName("app-settings")
    data class AppSettings(val page: String) : Route()

    @Serializable
    @SerialName("location")
    data object Location : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("location-history")
    data object LocationHistory : Route() { @JvmField internal val Companion = this }

    /** Read-only history viewer for a contact's emergency-retrieved location data
     *  (memory-only store; see EmergencyLocateStore). */
    @Serializable
    @SerialName("location-peer-history")
    data class LocationPeerHistory(val peerDomain: String, val peerName: String) : Route()

    @Serializable
    @SerialName("location-live")
    data object LocationLive : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("location-find-device")
    data class LocationFindDevice(val deviceId: String? = null) : Route()

    @Serializable
    @SerialName("location-share")
    data class LocationShare(val conversationId: String) : Route()

    @Serializable
    @SerialName("chat-share-contact")
    data class ShareContact(val conversationId: String) : Route()

    /** In-app picker to grant emergency-location-access circle membership to one or more
     *  contacts — replaces the old owner-console browser deep link. */
    @Serializable
    @SerialName("location-emergency-contact-add")
    data object LocationEmergencyContactAdd : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("location-emergency")
    data object LocationEmergency : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("location-history-overview")
    data object LocationHistoryOverview : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("location-live-sharing")
    data object LocationLiveSharing : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("location-settings")
    data object LocationSettings : Route() { @JvmField internal val Companion = this }

    @Serializable
    @SerialName("crop")
    data class Crop(val requestId: String, val lockedAspect: String? = null) : Route()

    @Serializable
    @SerialName("draw")
    data class Draw(val requestId: String) : Route()
}