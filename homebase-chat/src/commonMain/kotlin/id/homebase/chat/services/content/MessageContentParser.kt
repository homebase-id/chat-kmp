package id.homebase.chat.services.content

import co.touchlab.kermit.Logger
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.agentui.AgentUiActionDescriptor
import id.homebase.chat.agentui.AgentUiDescriptor
import id.homebase.chat.agentui.AgentUiHeaderFields
import id.homebase.chat.agentui.AgentUiTreeResult
import id.homebase.chat.agentui.AgentUiTree
import id.homebase.chat.agentui.agentUiImageKeys
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.chat.contactcard.ContactCardDescriptor
import id.homebase.chat.profilecard.ProfileCardDescriptor
import id.homebase.chat.fileshare.FileShareDescriptor
import id.homebase.chat.dice.DiceRollDescriptor
import id.homebase.chat.event.EventDescriptor
import id.homebase.chat.groodle.GroodleDescriptor
import id.homebase.chat.moments.MomentDescriptor
import id.homebase.chat.calling.CallEventDescriptor
import id.homebase.chat.poll.PollDescriptor
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.builder.LocationPreviewDescriptor
import id.homebase.chat.viewonce.ViewOnceDescriptor

/**
 * Parses the `appData.content` JSON for a typed rich-content message.
 *
 * Three return shapes:
 *
 * 1. **Recognized typed kind, valid content** — `MessageContent.X(descriptor)`
 *    with the parsed descriptor. The bubble renders the full UI.
 * 2. **Recognized typed kind, broken content** (malformed JSON, schema drift,
 *    validation failure) — `MessageContent.X(descriptor = null)`. The bubble
 *    renders the kind-specific "unable to display, update the app" chip.
 *    Returning `null` here would route the message into the text-fallback
 *    path, where the descriptor JSON would fail to deserialize as
 *    `MessageAppData` and the message would disappear from the stream.
 * 3. **`null` return** — the [dataType] is part of the explicit
 *    "MessageAppData-shaped" allowlist (plain text/media, status, location).
 *    The caller deserializes the content as `MessageAppData`.
 *
 * Anything else — a non-zero [dataType] this build doesn't recognize —
 * surfaces as [MessageContent.Unknown] so the user sees an "update the app"
 * chip rather than a vanished message.
 */
object MessageContentParser {

    private const val TAG = "MessageContentParser"

    /** [parse] plus the AgentUi inline tree decoded against [payloads]; only a shown message needs it. */
    fun parseForDisplay(dataType: Int?, content: String?, payloads: List<PayloadDescriptor>?): MessageContent? =
        when (val parsed = parse(dataType, content)) {
            is MessageContent.AgentUi -> parsed.withDecodedTree(payloads)
            else -> parsed
        }

    fun parse(dataType: Int?, content: String?): MessageContent? {
        if (dataType == null || content.isNullOrBlank()) return null
        return when (dataType) {
            ChatProtocol.ChatEventMessageDataType -> parseEvent(content)
            ChatProtocol.ChatDiceRollMessageDataType -> parseDiceRoll(content)
            ChatProtocol.ChatGroodleMessageDataType -> parseGroodle(content)
            ChatProtocol.ChatPollMessageDataType -> parsePoll(content)
            ChatProtocol.ChatCallEventMessageDataType -> parseCallEvent(content)
            ChatProtocol.ChatContactCardMessageDataType -> parseContactCard(content)
            ChatProtocol.ChatProfileCardMessageDataType -> parseProfileCard(content)
            ChatProtocol.ChatViewOnceMessageDataType -> parseViewOnce(content)
            ChatProtocol.ChatFileShareMessageDataType -> parseFileShare(content)
            ChatProtocol.ChatAgentUiMessageDataType -> parseAgentUi(content)
            ChatProtocol.ChatAgentUiActionMessageDataType -> parseAgentUiAction(content)
            ChatProtocol.ChatMomentMessageDataType -> parseMoment(content)
            // MessageAppData-shaped dataTypes — caller deserializes content
            // as MessageAppData. 0 = plain text/media; 211 = Location, whose
            // descriptor lives on a payload (the header content is still a
            // MessageAppData); 202 = status, but ChatMessageStream filters it
            // before reaching us — it's listed here so the Defragmenter probe
            // (which calls this parser too) doesn't false-positive on
            // historical status messages.
            // Location: NEW messages carry the LocationPreviewDescriptor verbatim in the header
            // (like Event) → MessageContent.Location. OLD messages have a MessageAppData header
            // (descriptor on the chat_loc payload) → parseLocation fails and returns null, so they
            // flow through the media path unchanged.
            ChatProtocol.ChatLocationMessageDataType -> parseLocation(content)
            0,
            ChatProtocol.ChatStatusMessageDataType -> null
            // Any other non-zero dataType is a typed kind a future version of
            // the app will know about. Surface it so the user sees a visible
            // "update the app" chip instead of a silently-dropped message.
            else -> MessageContent.Unknown(dataType)
        }
    }

    private fun parseEvent(content: String): MessageContent.Event = try {
        MessageContent.Event(OdinSystemSerializer.deserialize<EventDescriptor>(content))
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "failed to parse Event descriptor; rendering unsupported-format chip" }
        MessageContent.Event(descriptor = null)
    }

    private fun parseDiceRoll(content: String): MessageContent.DiceRoll = try {
        val descriptor = OdinSystemSerializer.deserialize<DiceRollDescriptor>(content)
        if (descriptor.isValid()) {
            MessageContent.DiceRoll(descriptor)
        } else {
            // Include mode + first chain entry's results.size + sample so the
            // log says *why* validation failed, not just "it failed". Without
            // this the build-1420 mode=OE + faces=4 stale-closure bug was
            // indistinguishable from any other invalid descriptor.
            val first = descriptor.rolls.firstOrNull()
            val sample = first?.results?.take(4)?.joinToString(",") ?: "(none)"
            Logger.w(tag = TAG) {
                "DiceRoll descriptor failed validation; " +
                    "faces=${descriptor.faces} " +
                    "mode=${descriptor.mode} " +
                    "chainSize=${descriptor.rolls.size} " +
                    "firstResultsSize=${first?.results?.size ?: 0} " +
                    "firstResultsSample=[$sample]"
            }
            MessageContent.DiceRoll(descriptor = null)
        }
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "failed to parse DiceRoll descriptor; rendering unsupported-format chip" }
        MessageContent.DiceRoll(descriptor = null)
    }

    private fun parseGroodle(content: String): MessageContent.Groodle = try {
        val descriptor = OdinSystemSerializer.deserialize<GroodleDescriptor>(content)
        if (descriptor.isValid()) {
            MessageContent.Groodle(descriptor)
        } else {
            Logger.w(tag = TAG) {
                "Groodle descriptor failed validation; " +
                    "slots=${descriptor.slots.size} " +
                    "titleLen=${descriptor.title.length} " +
                    "tz=${descriptor.timezone}"
            }
            MessageContent.Groodle(descriptor = null)
        }
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "failed to parse Groodle descriptor; rendering unsupported-format chip" }
        MessageContent.Groodle(descriptor = null)
    }

    /**
     * NEW-format location: the header IS a [LocationPreviewDescriptor]. Returns null when the header
     * isn't a descriptor (old MessageAppData-shaped location messages) so the caller treats it as
     * MessageAppData and the bubble renders off the chat_loc payload — the back-compat path.
     */
    private fun parseLocation(content: String): MessageContent? = try {
        MessageContent.Location(OdinSystemSerializer.deserialize<LocationPreviewDescriptor>(content))
    } catch (_: Exception) {
        null
    }

    private fun parseCallEvent(content: String): MessageContent.CallEvent = try {
        val descriptor = OdinSystemSerializer.deserialize<CallEventDescriptor>(content)
        if (descriptor.isValid()) {
            MessageContent.CallEvent(descriptor)
        } else {
            Logger.w(tag = TAG) { "CallEvent descriptor failed validation" }
            MessageContent.CallEvent(null)
        }
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "CallEvent parse failed; rendering chip" }
        MessageContent.CallEvent(null)
    }

    private fun parsePoll(content: String): MessageContent.Poll = try {
        val descriptor = OdinSystemSerializer.deserialize<PollDescriptor>(content)
        if (descriptor.isValid()) {
            MessageContent.Poll(descriptor)
        } else {
            Logger.w(tag = TAG) { "Poll descriptor failed validation" }
            MessageContent.Poll(null)
        }
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "Poll parse failed; rendering chip" }
        MessageContent.Poll(null)
    }

    private fun parseFileShare(content: String): MessageContent.FileShare = try {
        val descriptor = OdinSystemSerializer.deserialize<FileShareDescriptor>(content)
        if (descriptor.isValid()) {
            MessageContent.FileShare(descriptor)
        } else {
            Logger.w(tag = TAG) { "FileShare descriptor failed validation" }
            MessageContent.FileShare(null)
        }
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "FileShare parse failed; rendering chip" }
        MessageContent.FileShare(null)
    }

    private fun parseContactCard(content: String): MessageContent.ContactCard = try {
        val descriptor = OdinSystemSerializer.deserialize<ContactCardDescriptor>(content)
        if (descriptor.isValid()) {
            MessageContent.ContactCard(descriptor)
        } else {
            Logger.w(tag = TAG) {
                "ContactCard descriptor failed validation; " +
                    "nameLen=${descriptor.displayName.length} " +
                    "phones=${descriptor.phones.size} emails=${descriptor.emails.size}"
            }
            MessageContent.ContactCard(null)
        }
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "ContactCard parse failed; rendering chip" }
        MessageContent.ContactCard(null)
    }

    private fun parseProfileCard(content: String): MessageContent.ProfileCard = try {
        val descriptor = OdinSystemSerializer.deserialize<ProfileCardDescriptor>(content)
        if (descriptor.isValid()) {
            MessageContent.ProfileCard(descriptor)
        } else {
            Logger.w(tag = TAG) { "ProfileCard descriptor failed validation; schemaVersion=${descriptor.schemaVersion}" }
            MessageContent.ProfileCard(null)
        }
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "ProfileCard parse failed; rendering chip" }
        MessageContent.ProfileCard(null)
    }

    private fun parseViewOnce(content: String): MessageContent.ViewOnce = try {
        val descriptor = OdinSystemSerializer.deserialize<ViewOnceDescriptor>(content)
        if (descriptor.isValid()) {
            MessageContent.ViewOnce(descriptor)
        } else {
            Logger.w(tag = TAG) { "ViewOnce descriptor failed validation; kind=${descriptor.kind}" }
            MessageContent.ViewOnce(null)
        }
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "ViewOnce parse failed; rendering chip" }
        MessageContent.ViewOnce(null)
    }

    private fun parseAgentUi(content: String): MessageContent.AgentUi {
        val (descriptor, inlineTree) = try {
            OdinSystemSerializer.deserialize<AgentUiDescriptor>(content) to null
        } catch (e: Exception) {
            // A tree the parser refuses (nested too deep) still leaves a readable header, so the card shows its fallback.
            try {
                OdinSystemSerializer.deserialize<AgentUiHeaderFields>(content).descriptor() to AgentUiTreeResult.Invalid("tree unreadable")
            } catch (_: Exception) {
                Logger.w(tag = TAG, throwable = e) { "AgentUi parse failed; rendering chip" }
                return MessageContent.AgentUi(null)
            }
        }
        if (!descriptor.isValid()) {
            Logger.w(tag = TAG) { "AgentUi descriptor failed validation" }
            return MessageContent.AgentUi(null)
        }
        return MessageContent.AgentUi(descriptor, inlineTree)
    }

    private fun MessageContent.AgentUi.withDecodedTree(payloads: List<PayloadDescriptor>?): MessageContent.AgentUi {
        val d = descriptor ?: return this
        val tree = d.tree ?: return this
        return copy(descriptor = d.copy(tree = null), inlineTree = AgentUiTree.decodeParsed(tree, agentUiImageKeys(payloads)))
    }

    private fun parseAgentUiAction(content: String): MessageContent.AgentUiAction = try {
        val descriptor = OdinSystemSerializer.deserialize<AgentUiActionDescriptor>(content)
        if (descriptor.isValid()) {
            MessageContent.AgentUiAction(descriptor)
        } else {
            Logger.w(tag = TAG) { "AgentUiAction descriptor failed validation" }
            MessageContent.AgentUiAction(null)
        }
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "AgentUiAction parse failed; rendering chip" }
        MessageContent.AgentUiAction(null)
    }

    private fun parseMoment(content: String): MessageContent.Moment = try {
        val descriptor = OdinSystemSerializer.deserialize<MomentDescriptor>(content)
        if (descriptor.isValid()) {
            MessageContent.Moment(descriptor)
        } else {
            Logger.w(tag = TAG) { "Moment descriptor failed validation; keys=${descriptor.keys?.size} marked=${descriptor.target != null}" }
            MessageContent.Moment(null)
        }
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "Moment parse failed; rendering chip" }
        MessageContent.Moment(null)
    }

    /**
     * Senders only ever construct a [MessageContent] subtype with a real
     * descriptor, so a null descriptor — or a [MessageContent.Unknown] kind —
     * here means a programming error rather than a malformed wire payload.
     */
    fun serialize(content: MessageContent): String = when (content) {
        is MessageContent.Event ->
            OdinSystemSerializer.serialize(
                requireNotNull(content.descriptor) { "Event descriptor must be non-null on send" }
            )
        is MessageContent.DiceRoll ->
            OdinSystemSerializer.serialize(
                requireNotNull(content.descriptor) { "DiceRoll descriptor must be non-null on send" }
            )
        is MessageContent.Groodle ->
            OdinSystemSerializer.serialize(
                requireNotNull(content.descriptor) { "Groodle descriptor must be non-null on send" }
            )
        is MessageContent.Poll ->
            OdinSystemSerializer.serialize(
                requireNotNull(content.descriptor) { "Poll descriptor must be non-null on send" }
            )
        is MessageContent.CallEvent ->
            OdinSystemSerializer.serialize(
                requireNotNull(content.descriptor) { "CallEvent descriptor must be non-null on send" }
            )
        is MessageContent.ContactCard ->
            OdinSystemSerializer.serialize(
                requireNotNull(content.descriptor) { "ContactCard descriptor must be non-null on send" }
            )
        is MessageContent.ProfileCard ->
            OdinSystemSerializer.serialize(
                requireNotNull(content.descriptor) { "ProfileCard descriptor must be non-null on send" }
            )
        is MessageContent.ViewOnce ->
            OdinSystemSerializer.serialize(
                requireNotNull(content.descriptor) { "ViewOnce descriptor must be non-null on send" }
            )
        is MessageContent.FileShare ->
            OdinSystemSerializer.serialize(
                requireNotNull(content.descriptor) { "FileShare descriptor must be non-null on send" }
            )
        is MessageContent.Location ->
            OdinSystemSerializer.serialize(
                requireNotNull(content.descriptor) { "Location descriptor must be non-null on send" }
            )
        is MessageContent.AgentUi ->
            OdinSystemSerializer.serialize(
                requireNotNull(content.descriptor) { "AgentUi descriptor must be non-null on send" }
            )
        is MessageContent.AgentUiAction ->
            OdinSystemSerializer.serialize(
                requireNotNull(content.descriptor) { "AgentUiAction descriptor must be non-null on send" }
            )
        is MessageContent.Moment ->
            OdinSystemSerializer.serialize(
                requireNotNull(content.descriptor) { "Moment descriptor must be non-null on send" }
            )
        is MessageContent.Unknown ->
            error("Unknown message kind (dataType=${content.dataType}) cannot be serialized")
    }

    fun dataTypeFor(content: MessageContent): Int = when (content) {
        is MessageContent.Event -> ChatProtocol.ChatEventMessageDataType
        is MessageContent.DiceRoll -> ChatProtocol.ChatDiceRollMessageDataType
        is MessageContent.Groodle -> ChatProtocol.ChatGroodleMessageDataType
        is MessageContent.Poll -> ChatProtocol.ChatPollMessageDataType
        is MessageContent.ContactCard -> ChatProtocol.ChatContactCardMessageDataType
        is MessageContent.ProfileCard -> ChatProtocol.ChatProfileCardMessageDataType
        is MessageContent.CallEvent -> ChatProtocol.ChatCallEventMessageDataType
        is MessageContent.ViewOnce -> ChatProtocol.ChatViewOnceMessageDataType
        is MessageContent.FileShare -> ChatProtocol.ChatFileShareMessageDataType
        is MessageContent.Location -> ChatProtocol.ChatLocationMessageDataType
        is MessageContent.AgentUi -> ChatProtocol.ChatAgentUiMessageDataType
        is MessageContent.AgentUiAction -> ChatProtocol.ChatAgentUiActionMessageDataType
        is MessageContent.Moment -> ChatProtocol.ChatMomentMessageDataType
        is MessageContent.Unknown ->
            error("Unknown message kind (dataType=${content.dataType}) cannot be re-sent")
    }

    /**
     * True for kinds whose descriptor is stored VERBATIM in `appData.content`
     * (Event/DiceRoll/Groodle/Poll — the kinds [parse] decodes straight from the
     * header), as opposed to the `MessageAppData` envelope used by plain text /
     * media / Location (the dataTypes [parse] returns null for).
     *
     * Editing such a message must write the descriptor JSON directly to the header.
     * Routing it through the envelope builder strips the descriptor's required
     * fields, so the next read fails to parse and renders the unsupported-format
     * chip. Used by [ChatMessageSenderService.updateMessage].
     */
    fun usesRawHeaderContent(content: MessageContent?): Boolean = when (content) {
        is MessageContent.Event,
        is MessageContent.DiceRoll,
        is MessageContent.Groodle,
        is MessageContent.Poll,
        is MessageContent.CallEvent,
        is MessageContent.ContactCard,
        is MessageContent.ProfileCard,
        is MessageContent.ViewOnce,
        is MessageContent.FileShare,
        is MessageContent.AgentUi,
        is MessageContent.AgentUiAction,
        is MessageContent.Moment,
        is MessageContent.Location -> true
        is MessageContent.Unknown, null -> false
    }
}
