package id.homebase.chat.services.content

import id.homebase.chat.agentui.AgentUiActionDescriptor
import id.homebase.chat.agentui.AgentUiDescriptor
import id.homebase.chat.agentui.AgentUiTreeResult
import id.homebase.chat.calling.CallEventDescriptor
import id.homebase.chat.calling.CallOutcome
import id.homebase.chat.contactcard.ContactCardDescriptor
import id.homebase.chat.profilecard.ProfileCardDescriptor
import id.homebase.chat.fileshare.FileShareDescriptor
import id.homebase.chat.dice.DiceRollDescriptor
import id.homebase.chat.event.EventDescriptor
import id.homebase.chat.groodle.GroodleDescriptor
import id.homebase.chat.moments.MomentDescriptor
import id.homebase.chat.poll.PollDescriptor
import id.homebase.chat.services.builder.LocationPreviewDescriptor
import id.homebase.chat.viewonce.ViewOnceDescriptor
import id.homebase.notifshared.EVENT_NOTIF_SENTINEL

/**
 * Typed rich-content riding on the message header (parsed from `dataType` +
 * `appData.content`). Distinct from regular text/media messages, which keep
 * their existing path through [id.homebase.chat.services.MessageAppData].
 *
 * Adding a new kind (poll, doodle, sticker, …): follow the full recipe in
 * `ADDING_TYPED_MESSAGE_KIND.md` at the repo root. The default [actions]
 * policy is [ActionPolicy.StructuredOneShot] — override only if your kind
 * needs edit/reply/forward/inline-reactions.
 */
sealed interface MessageContent {

    /**
     * Chat-action surface this content kind exposes in the message bubble's
     * long-press menu and hover affordances. Subtypes pick a profile, the
     * dispatchers (`MessageItem`, `Menu`) read booleans — no `is X`
     * type-checks scattered through the UI layer.
     */
    val actions: ActionPolicy get() = ActionPolicy.StructuredOneShot

    /**
     * Short human-readable label for **local UI only** — chat-list preview,
     * search index, and the sender's optimistic-write preview. May contain
     * the full content (event title, poll question, etc.); never blank.
     *
     * Do NOT use this as the over-the-wire push-notification body — that
     * leaks content to the recipient's push provider. Use [notificationLabel]
     * for the wire path.
     */
    val displayLabel: String

    /**
     * Privacy-aware label that travels over the wire as the push
     * `unEncryptedMessage` (see [id.homebase.chat.services.ChatMessageSenderService]).
     * Defaults to [displayLabel] for kinds where there's no leak to worry
     * about (text/media — the recipient's notification reads it anyway).
     *
     * Subtypes that carry sensitive content (e.g. [Event.descriptor] title)
     * override this to emit only the bare minimum the recipient needs to
     * render a usable notification — for events, that's a sentinel-prefixed
     * start timestamp so the recipient can compute "in 1 hour" locally
     * without ever seeing the title.
     */
    val notificationLabel: String get() = displayLabel

    /** False for messages the recipient should receive without a push, e.g. a log entry for a call they took. */
    val pushesToRecipient: Boolean get() = true

    /** False when the payloads belong to the message itself (card art, viewer-only media), so no conversation-level surface may list or quote them. */
    val payloadsAreConversationMedia: Boolean get() = true

    /**
     * A scheduled event with optional location, meeting URL, and RSVP via reactions.
     *
     * [descriptor] is nullable so that a malformed/unknown-version event message
     * (parser couldn't decode the JSON, or [EventDescriptor.isValid] would fail)
     * still surfaces as an Event of unknown shape — the bubble renders the
     * "unsupported format" chip rather than the message disappearing.
     */
    data class Event(val descriptor: EventDescriptor?) : MessageContent {
        override val actions: ActionPolicy = ActionPolicy(
            allowEdit = false,            // events are immutable announcements
            allowReply = true,            // organizer pings, RSVP nudges, follow-up Qs
            allowForward = false,         // forwarding an event out of context loses RSVP
            allowShare = false,           // copy-text of "Title @ time" adds little
            allowInlineReactions = false, // RSVP happens in the detail dialog
            allowReactionDetails = false, // RSVP rollup is the dialog's roster
        )
        override val displayLabel: String get() = descriptor?.title ?: UNPARSEABLE_EVENT_LABEL

        // Wire label: sentinel + start time. Title stays local — the
        // recipient's NotificationBodyFormer parses the token and renders
        // "Event in 1 hour" / "Event on Thu, May 14" from its own clock.
        // For unparseable descriptors (no start time to send), fall back
        // to the generic English label rather than emitting a sentinel
        // with a zero timestamp.
        override val notificationLabel: String
            get() = descriptor?.let { "$EVENT_NOTIF_SENTINEL${it.startUtcMs}" }
                ?: UNPARSEABLE_EVENT_LABEL
    }

    /**
     * A dice roll: chosen die size, results, sum. Renders face images + sum line.
     * [descriptor] follows the same nullability contract as [Event.descriptor].
     */
    data class DiceRoll(val descriptor: DiceRollDescriptor?) : MessageContent {
        override val actions: ActionPolicy = ActionPolicy(
            allowEdit = false,           // rolls are immutable records of what happened
            allowReply = true,           // people quote-reply rolls in conversation
            allowForward = false,        // a roll without its conversation is meaningless
            allowShare = false,          // copy-text of "Rolled 30 (3d10)" adds little
            allowInlineReactions = true, // emoji reactions on rolls — yes
            allowReactionDetails = true, // who reacted with what is interesting
        )
        override val displayLabel: String get() = descriptor?.summaryLine() ?: UNPARSEABLE_DICE_LABEL
    }

    /**
     * A group-scheduling poll: candidate time slots that recipients vote on
     * (Yes/No/Maybe per slot). Votes are recorded as chat reactions, not edits,
     * and the tally is rendered inside the bubble's own fullscreen detail dialog —
     * so [actions] is [ActionPolicy.StructuredOneShot]: no edit (the poll is
     * immutable; it can only be deleted), no reply/forward, and no inline-reaction
     * surface (the vote codes would otherwise leak into the long-press emoji
     * strip). Deletion is not governed by ActionPolicy and remains available.
     * [descriptor] follows the same nullability contract as [Event.descriptor].
     */
    data class Groodle(val descriptor: GroodleDescriptor?) : MessageContent {
        override val displayLabel: String get() = descriptor?.summaryLine() ?: UNPARSEABLE_GROODLE_LABEL
    }

    /**
     * A simple choice poll: a question + 2–10 options, optional multi-select.
     * Votes are chat reactions; tallying and option rendering happen inside the
     * bubble — so [actions] inherits [ActionPolicy.StructuredOneShot] (no edit,
     * reply, forward, share, or inline-reaction surface).
     * [descriptor] follows the same nullability contract as [Event.descriptor].
     */
    data class Poll(val descriptor: PollDescriptor?) : MessageContent {
        override val displayLabel: String get() = descriptor?.summaryLine() ?: UNPARSEABLE_POLL_LABEL
    }

    /** A call log entry; [descriptor] follows the same nullability contract as [Event.descriptor]. */
    data class CallEvent(val descriptor: CallEventDescriptor?) : MessageContent {
        override val displayLabel: String get() = descriptor?.summaryLine() ?: UNPARSEABLE_CALL_LABEL

        // Only the callee gets the push, so it reads from their side.
        override val notificationLabel: String
            get() = descriptor?.let { if (it.video) "Missed video call" else "Missed call" } ?: UNPARSEABLE_CALL_LABEL

        override val pushesToRecipient: Boolean
            get() = descriptor?.outcome == CallOutcome.NoAnswer || descriptor?.outcome == CallOutcome.Cancelled
    }

    /**
     * A shared contact card (name, organization, phones, emails) — produced by sharing a vCard
     * into the app. [descriptor] follows the same nullability contract as [Event.descriptor].
     */
    data class ContactCard(val descriptor: ContactCardDescriptor?) : MessageContent {
        override val actions: ActionPolicy = ActionPolicy(
            allowEdit = false,            // it is a snapshot of someone else's details, not your text
            allowReply = true,            // "is this the right number?"
            allowForward = true,          // passing a contact on is what you do with one, and the
                                          // card is self-contained — no conversation to lose
            allowShare = false,           // the detail view copies each value on its own
            allowInlineReactions = true,
            allowReactionDetails = true,  // reactions are on, so who-reacted must be too
        )
        override val displayLabel: String
            get() = descriptor?.summaryLine()?.ifBlank { null } ?: UNPARSEABLE_CONTACT_LABEL

        // A contact's name is somebody else's PII; it must not reach the recipient's push
        // provider. Generic wire label — the real card renders from the decrypted header.
        override val notificationLabel: String get() = UNPARSEABLE_CONTACT_LABEL

        // A card's photo is the subject's avatar, not a picture shared into the conversation.
        override val payloadsAreConversationMedia: Boolean get() = false
    }

    data class ProfileCard(val descriptor: ProfileCardDescriptor?) : MessageContent {
        override val actions: ActionPolicy = ActionPolicy(
            allowEdit = false,
            allowReply = true,
            // A circle card may only reach that circle; a forward would carry it past the audience its sender chose.
            allowForward = false,
            allowShare = false,
            allowInlineReactions = true,
            allowReactionDetails = true,
        )
        override val displayLabel: String get() = ProfileCardDescriptor.LABEL

        // The picture is the card itself, not media shared into the conversation.
        override val payloadsAreConversationMedia: Boolean get() = false
    }

    /**
     * A shared location (static pin, or a live share via [LocationPreviewDescriptor.liveShareUntilMs]).
     * The coordinate descriptor rides in the header (`appData.content`) — like Event — so editing it
     * (start/stop a live share) goes through the raw-header `updateMessage` path. The map PNG stays a
     * `chat_loc` payload. The bubble renders via the existing media path (this kind falls through), so
     * keep a media-like action surface. [descriptor] follows the [Event.descriptor] nullability contract.
     */
    data class Location(val descriptor: LocationPreviewDescriptor?) : MessageContent {
        override val actions: ActionPolicy = ActionPolicy(
            allowEdit = false,            // no free-text edit; the live-share toggle lives on the bubble
            allowReply = true,
            allowForward = false,
            allowShare = true,
            allowInlineReactions = true,
            allowReactionDetails = true,
        )
        override val displayLabel: String get() =
            descriptor?.caption?.ifBlank { null }
                ?: descriptor?.address?.ifBlank { null }
                ?: UNPARSEABLE_LOCATION_LABEL
    }

    /**
     * A single photo or video the recipient can open once. The media is a payload, unlike the other
     * typed kinds, and must never be loaded outside the viewer. [descriptor] follows the
     * [Event.descriptor] nullability contract.
     */
    data class ViewOnce(val descriptor: ViewOnceDescriptor?) : MessageContent {
        // Reply and react work like any message, and a reply quotes just the icon and kind word. The payload leaves the viewer by no other route.
        override val actions: ActionPolicy = ActionPolicy(
            allowEdit = false,
            allowReply = true,
            allowForward = false,
            allowShare = false,
            allowInlineReactions = true,
            allowReactionDetails = true,
            allowCopy = false,
        )
        override val payloadsAreConversationMedia: Boolean get() = false
        override val displayLabel: String get() = descriptor?.summaryLine() ?: UNPARSEABLE_VIEW_ONCE_LABEL
    }

    /** Files the sender shared from their Filesync drive. [descriptor] follows the [Event.descriptor] nullability contract. */
    data class FileShare(val descriptor: FileShareDescriptor?) : MessageContent {
        override val actions: ActionPolicy = ActionPolicy(
            allowEdit = false,            // it describes a share made in Filesync, not text
            allowReply = true,            // "thanks, got them"
            allowForward = false,         // the share reaches only the people it was made with
            allowShare = false,
            allowInlineReactions = true,
            allowReactionDetails = true,  // reactions are on, so who-reacted must be too
        )
        override val displayLabel: String get() = descriptor?.summaryLine() ?: UNPARSEABLE_FILE_SHARE_LABEL

        // File and folder names stay off the push provider.
        override val notificationLabel: String get() = UNPARSEABLE_FILE_SHARE_LABEL
    }

    /**
     * An agent-composed interactive card (AGENT_UI.md). [descriptor] follows the [Event.descriptor]
     * nullability contract. [inlineTree] is the decoded header tree; null when it rides in the payload or is still raw.
     */
    data class AgentUi(val descriptor: AgentUiDescriptor?, val inlineTree: AgentUiTreeResult? = null) : MessageContent {
        override val actions: ActionPolicy = ActionPolicy(
            allowEdit = false,            // only the agent edits, through its own tool
            allowReply = true,            // people talk back about the card
            allowForward = false,         // actions belong to this conversation and images are payloads
            allowShare = false,
            allowInlineReactions = true,
            allowReactionDetails = true,
        )
        override val displayLabel: String get() = descriptor?.summaryLine() ?: UNPARSEABLE_AGENT_UI_LABEL

        // The card text is agent-authored content; it must not reach the recipient's push provider.
        override val notificationLabel: String get() = UNPARSEABLE_AGENT_UI_LABEL

        // The card's tree and chat_web images belong to the card.
        override val payloadsAreConversationMedia: Boolean get() = false
    }

    /** A person's action on an [AgentUi] card, read by the agent. [descriptor] follows the [Event.descriptor] nullability contract. */
    data class AgentUiAction(val descriptor: AgentUiActionDescriptor?) : MessageContent {
        override val actions: ActionPolicy = ActionPolicy.StructuredOneShot.copy(allowCopy = false)
        override val displayLabel: String get() = descriptor?.summaryLine() ?: UNPARSEABLE_AGENT_ACTION_LABEL
        override val notificationLabel: String get() = UNPARSEABLE_AGENT_ACTION_LABEL

        // A tap in a group must not buzz everyone's phone; the agent reads the message from the drive.
        override val pushesToRecipient: Boolean get() = false
    }

    /** A moment (ADDING_TYPED_MESSAGE_KIND.md, "Moment"). [descriptor] follows the [Event.descriptor] nullability contract. */
    data class Moment(val descriptor: MomentDescriptor?) : MessageContent {
        override val displayLabel: String get() = descriptor?.summaryLine() ?: MomentDescriptor.LABEL
        override val notificationLabel: String get() = MomentDescriptor.LABEL

        override val actions: ActionPolicy
            get() = if (descriptor?.isRetractedShare == true) TakenBackMomentActions else MomentActions

        // Shared, not sent: no push.
        override val pushesToRecipient: Boolean get() = false
    }

    /**
     * A typed message whose [dataType] this client doesn't recognize — typically
     * a newer kind (poll, doodle, …) sent from a more up-to-date peer. The
     * receiver can't render the content itself; the bubble shows an
     * "update the app" chip with the dataType for diagnostics. Distinct from
     * [Event] / [DiceRoll] with a null descriptor: there we know the *kind*
     * but failed to parse it; here we don't even know what kind it is.
     */
    data class Unknown(val dataType: Int) : MessageContent {
        override val displayLabel: String get() = UNKNOWN_LABEL

        // This build cannot vouch for what an unknown kind's payload is.
        override val payloadsAreConversationMedia: Boolean get() = false
    }

    companion object {
        // Plain-English fallbacks used by displayLabel (push notifications,
        // conversation-list previews, search index) when the descriptor failed
        // to parse. The bubble itself uses the localized chat_*_unparseable
        // string from compose resources, but those resources are only reachable
        // from a @Composable; this getter must work outside composition.
        const val UNPARSEABLE_EVENT_LABEL = "Event"
        const val UNPARSEABLE_DICE_LABEL = "Dice roll"
        const val UNPARSEABLE_GROODLE_LABEL = "Groodle"
        const val UNPARSEABLE_POLL_LABEL = "Poll"
        const val UNPARSEABLE_CALL_LABEL = "Call"
        const val UNPARSEABLE_CONTACT_LABEL = "Contact"
        const val UNPARSEABLE_LOCATION_LABEL = "Location"
        const val UNPARSEABLE_VIEW_ONCE_LABEL = "Media"
        const val UNPARSEABLE_AGENT_UI_LABEL = "Agent card"
        const val UNPARSEABLE_AGENT_ACTION_LABEL = "Action"
        const val UNPARSEABLE_FILE_SHARE_LABEL = "Shared files"
        const val UNKNOWN_LABEL = "Unknown message"
    }

}

/**
 * Per-message-kind affordance flags. Lets the UI dispatcher gate every
 * action on a boolean instead of `when (content)` ladders that grow each
 * time a new content kind lands.
 *
 * [Standard] = full chat-action surface (text + media messages).
 * [StructuredOneShot] = locked down to kind-specific interaction (events
 * RSVP via the detail dialog; polls vote; etc.). No edit, reply, forward,
 * share, inline reactions, or per-emoji reactor breakdown.
 */
data class ActionPolicy(
    val allowEdit: Boolean,
    val allowReply: Boolean,
    val allowForward: Boolean,
    val allowShare: Boolean,
    /** Long-press emoji quick-strip + the right-of-bubble "AddReaction" hover icon. */
    val allowInlineReactions: Boolean,
    /** "Show all reactions" / per-emoji reactor breakdown sheet. */
    val allowReactionDetails: Boolean,
    val allowCopy: Boolean = true,
    val allowPin: Boolean = true,
) {
    companion object {
        val Standard = ActionPolicy(
            allowEdit = true,
            allowReply = true,
            allowForward = true,
            allowShare = true,
            allowInlineReactions = true,
            allowReactionDetails = true,
        )

        val Sticker = Standard.copy(allowEdit = false, allowShare = false, allowCopy = false)

        // Edit stays: it is how a caption gets added later.
        val Captionless = Standard.copy(allowCopy = false)

        val VoiceNote = Captionless.copy(allowEdit = false)

        val StructuredOneShot = ActionPolicy(
            allowEdit = false,
            allowReply = false,
            allowForward = false,
            allowShare = false,
            allowInlineReactions = false,
            allowReactionDetails = false,
        )
    }
}

// Taken back, a moment is drawn as a plain photo message; editing as text would overwrite the descriptor.
private val TakenBackMomentActions = ActionPolicy.Standard.copy(allowEdit = false)

// Sent, a moment is drawn as a line with no menu: nothing to copy, and no way to unpin.
private val MomentActions = ActionPolicy.StructuredOneShot.copy(allowCopy = false, allowPin = false)
