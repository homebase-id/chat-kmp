# Adding a New Typed Message Kind

This guide shows how to add a new "typed message kind" — a self-contained chat
message whose full descriptor rides on the message header (usually no payloads), with
its own bubble UI and composer. Examples in tree:

- **Event** (`dataType = 210`) — `homebase-chat/src/commonMain/kotlin/id/homebase/chat/event/`
- **DiceRoll** (`dataType = 212`) — `homebase-chat/src/commonMain/kotlin/id/homebase/chat/dice/`

For brevity this guide uses a hypothetical **Poll** kind throughout. Substitute
`Poll` / `poll` / `PollDescriptor` for your actual kind names.

---

## What is a typed message kind?

A chat message whose `appData.content` is a kind-specific descriptor JSON
(parsed by `MessageContentParser`) and `appData.dataType` is a reserved integer
that the receiver dispatches off. Receivers render a custom bubble for the
kind. The descriptor must fit in `appData.content` (capped by
`ChatProtocol.MaxHeaderContentBytes = 7000` bytes). Most kinds carry no payload;
see "Payload-bearing typed kinds" below for the two that do.

### When to use a typed kind vs. payload-attached vs. an add-on app

| If you want… | Build it as… |
|---|---|
| A self-contained content card (event, poll, dice, sticker) where the descriptor fits in <7 KB JSON, with no separate screen | **Typed message kind** (this doc) |
| A message with binary attachments (photo, video, document) — alongside text | **Payload-attached message** (use `sendNewMessage` + `PayloadRenderer`) |
| A whole new feature with its own bottom-bar icon and onboarding flow | **Add-on app** (`ADDING_ADDON_APPS.md`) |

Location is the awkward middle case: it has a header `dataType` (211) for
server-side queryability *and* a payload (`chat_loc`) for the descriptor + map
image. New typed kinds should not follow Location's pattern — pick a side.

---

## Anatomy — file/folder layout

```
homebase-chat/src/commonMain/kotlin/id/homebase/chat/poll/
    PollDescriptor.kt           — @Serializable wire format
    PollPreferences.kt          — (optional) keyValue-backed last-choice persistence
    PollComposerSheet.kt        — fullscreen Dialog composer
    PollBubble.kt               — in-stream bubble (handles null descriptor)
homebase-chat/src/commonTest/kotlin/id/homebase/chat/poll/
    PollDescriptorTest.kt       — descriptor-bound tests
```

Plus modifications to existing files (see Steps below). Class names are
load-bearing for Koin's `singleOf(::PollPreferences)` — renaming requires an
`AppModule.kt` update.

---

## Step 1 — Reserve a `dataType` integer

`homebase-chat/src/commonMain/kotlin/id/homebase/chat/services/ChatProtocol.kt`.
Taken integers are the `*MessageDataType` constants there; pick the next free one.
211 is Location, which is `MessageAppData`-shaped, not typed-descriptor-shaped.

```kotlin
const val ChatPollMessageDataType = <next free>
```

Add a one-line kdoc explaining what the kind is. Bump the comment block at the
top of the file (currently around lines 25-30) to mention the new kind so the
reservation is documented in the protocol's "kinds" preamble.

---

## Step 2 — Define the wire descriptor

`@Serializable data class PollDescriptor(...)` in
`homebase-chat/src/commonMain/kotlin/id/homebase/chat/poll/PollDescriptor.kt`.
Reference `EventDescriptor.kt` and `DiceRollDescriptor.kt` for canonical
shapes. Required pieces:

- All wire fields, with sensible defaults so additive changes don't break
  older clients.
- `schemaVersion: Int = 1` — forward-compat marker. Not currently inspected
  by anything in tree, but bump it on a breaking shape change so a future
  parser can route old payloads.
- A summary helper (e.g. `summaryLine(): String`) returning a one-liner for
  the conversation-list preview / push notification text. Keep it ≤80 chars;
  this becomes `displayLabel`.
- `isValid(): Boolean` — bounds-check every field (allowed enum values, list
  sizes, string lengths). The parser will treat invalid descriptors the same
  as malformed JSON (renders the unparseable chip), so be strict here.
  Reference `DiceRollDescriptor.isValid()` as the canonical example.

---

**Don't duplicate envelope fields in the descriptor.** The HomebaseFile envelope already
carries the message identity, sender, and timestamp — your descriptor JSON must NOT
repeat them:

- No `xxxId` — the HomebaseFile uniqueId already identifies the message.
- No `createdByOdinId` / authorId — read `HomebaseFile.fileMetadata.originalAuthor`.
- No `createdAtUtcMs` — read the message's `userDate` (or `fileMetadata.created`).

Duplicating these wastes the 7 KB `MaxHeaderContentBytes` budget, lets the two copies
drift, and forces every consumer to decide which one to trust. Also keep user-text caps
tight (e.g. title ≤80 codepoints, description ≤280 codepoints) so the descriptor stays
comfortably under 7 KB at the maximum slot/option count.

## Step 3 — Add to `MessageContent`

`homebase-chat/src/commonMain/kotlin/id/homebase/chat/services/content/MessageContent.kt`.
Add a sealed-interface subtype:

```kotlin
data class Poll(val descriptor: PollDescriptor?) : MessageContent {
    override val displayLabel: String get() = descriptor?.summaryLine() ?: UNPARSEABLE_POLL_LABEL
}
```

And add `UNPARSEABLE_POLL_LABEL = "Poll"` to the existing companion object
alongside `UNPARSEABLE_EVENT_LABEL` and `UNPARSEABLE_DICE_LABEL`.

**Important:**

- `descriptor` **must be nullable**. The receiver-side parse-failure branch
  returns `Poll(descriptor = null)` so the bubble can render the unparseable
  chip. Sender-side construction always supplies a non-null descriptor;
  `MessageContentParser.serialize` enforces that with `requireNotNull`.
- `displayLabel` runs outside Compose — it's a plain Kotlin getter consumed
  by the conversation-list preview, push notification text, and search
  index. Use a hardcoded English fallback constant. The bubble itself uses
  the localized `chat_poll_unparseable` resource (Step 8).

---

## Step 4 — Choose an `ActionPolicy`

Every `MessageContent` subtype carries an `ActionPolicy` that controls what
the long-press menu shows. The dispatcher reads it once
(`MessageItem.kt:49`) and conditionally wires callbacks — there are *no*
hard-coded `if (is X)` checks anywhere in the menu code, so this is the
single point where you decide what users can do with your message.

The eight flags:

| Flag | Controls |
|---|---|
| `allowEdit` | "Edit" entry — edits route through `ChatMessageSenderService.updateMessage` |
| `allowReply` | "Reply" entry — sets reply-to on the composer |
| `allowForward` | "Forward to…" entry — opens the recipient picker |
| `allowShare` | "Share" / copy text |
| `allowInlineReactions` | Emoji quick-strip on long-press + "Add reaction" hover icon |
| `allowCopy` | "Copy" entry — copies the message text |
| `allowPin` | "Pin" / "Unpin" entry — off for a kind whose sent form has no menu to unpin it (Moment) |
| `allowReactionDetails` | "Show all reactions" — per-emoji reactor breakdown sheet |

Two presets in the `MessageContent` companion:

- **`Standard`** — all eight true. Used by plain text + media messages (the
  `messageContent == null` fall-through in `MessageItem.kt:49`).
- **`StructuredOneShot`** — turns off six flags and leaves `allowCopy` and `allowPin` at their default of true, so Copy and Pin still show. The default for typed kinds.

### How to override

```kotlin
data class Poll(val descriptor: PollDescriptor?) : MessageContent {
    override val actions: ActionPolicy = ActionPolicy(
        allowEdit = false,           // poll question is immutable
        allowReply = false,          // replies confuse vote tallies
        allowForward = false,        // votes are conversation-scoped
        allowShare = false,
        allowInlineReactions = true, // votes ARE reactions
        allowReactionDetails = true, // "who voted what" matters
    )
    override val displayLabel: String get() = descriptor?.summaryLine() ?: UNPARSEABLE_POLL_LABEL
}
```

Document the *why* for each non-default flag in a comment — the next person
to read this needs to understand the product reasoning.

### What each existing kind does, and why

- **Event** — `StructuredOneShot`. RSVP happens via reactions, but inside the
  bubble's own detail dialog (`EventBubble.kt`), not via the long-press menu.
  The detail dialog bypasses `ActionPolicy` entirely; the policy is only
  about the long-press surface.
- **DiceRoll** — `StructuredOneShot`. Rolls are immutable historical records
  — no reactions, no edit, no reply.
- **Plain text + media** — falls back to `Standard` because
  `messageContent == null`.

### Pattern: in-bubble interactions vs. long-press menu

If your kind needs a custom interaction (RSVP, vote, react with constraints),
prefer the **Event approach**: handle it in the bubble itself with a
tap-to-open detail dialog, and keep `ActionPolicy.StructuredOneShot` so the
long-press menu stays clean. Don't try to expose your interaction through the
standard "react" or "reply" flows — the policy flags are coarse and you'll
fight the dispatcher.

---

## Step 5 — Wire the parser

`homebase-chat/src/commonMain/kotlin/id/homebase/chat/services/content/MessageContentParser.kt`.
Three branches:

```kotlin
// In parse(...), add a case to the existing when:
ChatProtocol.ChatPollMessageDataType -> parsePoll(content)

// New private helper, mirroring parseEvent / parseDiceRoll:
private fun parsePoll(content: String): MessageContent.Poll = try {
    val descriptor = OdinSystemSerializer.deserialize<PollDescriptor>(content)
    if (descriptor.isValid()) {
        MessageContent.Poll(descriptor)
    } else {
        Logger.w(tag = TAG) { "Poll descriptor failed validation" }
        MessageContent.Poll(descriptor = null)
    }
} catch (e: Exception) {
    Logger.w(tag = TAG, throwable = e) { "Poll parse failed; rendering chip" }
    MessageContent.Poll(descriptor = null)
}

// In serialize(...):
is MessageContent.Poll ->
    OdinSystemSerializer.serialize(
        requireNotNull(content.descriptor) { "Poll descriptor must be non-null on send" }
    )

// In dataTypeFor(...):
is MessageContent.Poll -> ChatProtocol.ChatPollMessageDataType
```

### The two big traps

- **Never return `null` from `parsePoll` on failure.** Returning `null`
  routes the message into `ChatMessageStream`'s `MessageAppData`-fallback
  path; the descriptor JSON fails to deserialize as `MessageAppData`; the
  message vanishes from the stream. Always return `Poll(descriptor = null)`
  on parse or validation failure — the bubble renders the unparseable chip.
- **Don't add the new dataType to the `null` allowlist** (`{0, 202, 211}`).
  That allowlist is for kinds whose `appData.content` is a `MessageAppData`
  (plain text/media, status, location). Typed descriptor kinds go in the
  parsing `when` arms.

---

## Step 6 — Add the bubble

`homebase-chat/src/commonMain/kotlin/id/homebase/chat/poll/PollBubble.kt`.
Signature:

```kotlin
@Composable
fun PollBubble(descriptor: PollDescriptor?, modifier: Modifier = Modifier) {
    if (descriptor == null) {
        UnparseablePollChip(modifier)
        return
    }
    // … render the full UI from descriptor
}
```

The unparseable chip handles the `descriptor == null` branch — render a
tonal-surface row with an icon and `stringResource(MR.string.chat_poll_unparseable)`.
Mirror `EventBubble`'s `UnparseableEventBubble` private composable
(`EventBubble.kt`) or `DiceRollBubble`'s null branch
(`DiceRollBubble.kt`).

Then dispatch in
`homebase-chat/src/commonMain/kotlin/id/homebase/chat/widget/MessageBubbleRaw.kt`:

```kotlin
is MessageContent.Poll -> {
    PollBubble(descriptor = content.descriptor, modifier = modifier)
    return
}
```

---

## Step 6b — Conversation-list preview icon + title

The conversation list shows a typed message as `<kind icon> <title>` (a poll bubble icon
next to the poll question, etc.). In
`homebase-chat/src/commonMain/kotlin/id/homebase/chat/data/LastMessagePreview.kt`, add your kind to `LastMessageKind`,
with the word it is stored as, which never changes, and its name for one without a title; and to
`MessageContent.lastMessageKind`. Give it the Material icon your bubble uses in `LastMessageKind.icon`
(`widget/MessageContentLabel.kt`).

The text is `MessageContent.displayLabel` — the same value that already feeds notifications and
search (Step 3) — so no new string resource is needed. Cover the new kind in
`TypedMessageContentLabelTest`.

The row is drawn from a `LastMessagePreview`, the same for a message on the device and for the one kept in the
conversation file: the kind and its title, nothing else. An app that doesn't know the word shows the row with its time and no text.

---

## Step 7 — Composer + attachment-sheet entry

### Composer

`PollComposerSheet(conversationId, onDismiss, onSent)` — fullscreen `Dialog`
mirroring `EventComposerSheet.kt` / `DiceRollComposerSheet.kt`. Inside, use
Koin to get `ChatMessageSenderService`:

```kotlin
val sender: ChatMessageSenderService = koinInject()
…
sender.sendNewTypedMessage(
    messageUniqueId = Uuid.random(),
    conversationId = conversationId,
    content = MessageContent.Poll(descriptor),
    previousMessageUniqueId = null,
)
```

`sendNewTypedMessage` passes `payloadBundle = null` unless you supply one (see
"Payload-bearing typed kinds") and derives the
header `dataType` from `MessageContentParser.dataTypeFor(content)`. You don't
plumb either through manually.

### Attachment sheet

`homebase-chat/src/commonMain/kotlin/id/homebase/chat/widget/AttachmentOptions.kt`:
add `onPollClick: () -> Unit` to `AttachmentOptions`'s parameter list, and
render a new `AttachmentOption` entry with a Material icon, the
`chat_poll_share` label, and `testTag("attachment_poll")`.

Update `homebase-chat/src/commonTest/kotlin/id/homebase/chat/widget/AttachmentOptionsTest.kt`
— the three `setSpec` blocks each call `AttachmentOptions(...)` and need
`onPollClick = {}` added.

### ConversationContent wiring

`homebase-chat/src/commonMain/kotlin/id/homebase/chat/widget/ConversationContent.kt`:
mirror the `showEventComposer` / `showDiceRollComposer` pattern.

```kotlin
var showPollComposer by remember { mutableStateOf(false) }
…
AttachmentOptions(
    …
    onPollClick = {
        showAttachmentSheet = false
        showPollComposer = true
    },
)
…
if (showPollComposer) {
    PollComposerSheet(
        conversationId = conversation.conversation.id,
        onDismiss = { showPollComposer = false },
        onSent = { showPollComposer = false },
    )
}
```

---

## Step 8 — Strings

`homebase-common/src/commonMain/composeResources/values/strings.xml`. Minimum
set:

- `chat_poll_share` — attachment-sheet label.
- `chat_poll_composer_title` — composer title bar.
- `chat_poll_unparseable` — bubble's null-descriptor chip. Use the existing
  pattern: `"Unable to display this poll. Please update the app."`.
- Whatever kind-specific labels the composer needs.

English-only is the norm — the existing `chat_event_*` and `chat_dice_*`
families don't have Danish translations and CI is fine with that.

---

## Step 9 — DI (only if you have kind-specific singletons)

`homebase-core/src/commonMain/kotlin/id/homebase/core/di/AppModule.kt`.
Register kind-specific singletons:

```kotlin
singleOf(::PollPreferences)
```

Platform actuals (sensors, etc.) live in each `platformModule()` — see
`AppModule.android.kt` / `AppModule.native.kt` / `AppModule.desktop.kt`.

Most typed kinds need nothing here.

---

## Step 10 — Tests

- `PollDescriptorTest.kt`:
  - `isValid()` boundary cases (allowed enum values, list size limits,
    string length caps).
  - Round-trip via `MessageContentParser.serialize` → `parse` (asserts the
    descriptor survives the OdinSystemSerializer round trip).
  - Parse-failure path: hand-craft an invalid descriptor JSON, parse it,
    assert the result is `MessageContent.Poll(descriptor = null)` — **not**
    `null`. The displayLabel should be `UNPARSEABLE_POLL_LABEL`.
- **Don't** add parser-routing tests for a new kind. Those live in
  `homebase-chat/src/commonTest/kotlin/id/homebase/chat/services/content/MessageContentParserTest.kt`
  and stay kind-agnostic. Just confirm your descriptor round-trips.
- Update `AttachmentOptionsTest.kt` callsites to pass `onPollClick = {}`.

---

## Things that happen automatically (don't touch them)

### Defragmenter probe

The Defragmenter (`DefragmenterViewModel` + `LiveDefragSource` in
`homebase-core`) runs a probe over every chat-message file's
`appData.content` to decide whether the row is salvageable. The probe lives
in `homebase-core/src/commonMain/kotlin/id/homebase/core/di/AppModule.kt`
(the `decodeMessageContentProbe` block, currently around line 275). It has
three arms:

1. Status messages → deserialize as `StatusMessageData`.
2. **Anything `MessageContentParser.parse` recognizes → return non-null →
   "decoded".**
3. Everything else → deserialize as `MessageAppData`.

Adding your typed kind's parser branch in Step 5 *is* what wires the
Defragmenter. Concretely:

- `MessageContentParser.parse(213, validJson)` returns
  `MessageContent.Poll(descriptor)` for a valid poll → probe sees non-null →
  marks the row decoded ✓.
- `MessageContentParser.parse(213, garbage)` returns
  `MessageContent.Poll(null)` for a malformed poll → probe still sees
  non-null → marks decoded ✓ (the bubble renders the unparseable chip; the
  file isn't broken, just unrenderable).
- `MessageContentParser.parse(213, "")` returns `null` (per the early-return
  on blank content) → probe falls through to `MessageAppData.deserialize`,
  which throws → flagged as broken. This is correct: an empty-content
  typed-kind row genuinely is corrupt.

You **do not** edit the probe. Don't add `213 ->` branches to it. The probe
is generic on purpose so future kinds slot in for free. The only reason it
exists at all is because it predates the parser's "always returns non-null
for known dataTypes" contract; that contract makes the probe a one-liner
that delegates to the parser. Touching the probe is how you accidentally
re-introduce the silent-message-drop bug for unknown kinds.

If your descriptor's `isValid()` is *too* strict (rejecting messages that
older senders legitimately produce), the probe still passes — `Poll(null)`
is non-null — so the Defragmenter won't quarantine the row. But the user
will see the unparseable chip even on legitimate older messages, which is a
UX bug, not a defrag bug. Fix `isValid()` if that happens, not the probe.

### Older clients render an "update the app" chip

Receivers running an older version of the app — one that doesn't know about
your `dataType` — surface the message as `MessageContent.Unknown(N)` and
render the `UnknownMessageBubble` chip ("Unknown message type — please
update the app. (type N)"). Forward-compat is built in; you don't write
code for it. The chip is in
`homebase-chat/src/commonMain/kotlin/id/homebase/chat/widget/UnknownMessageBubble.kt`.

### `displayLabel` flows everywhere

The conversation-list preview, push notification text, and search index all
read your descriptor's summary helper via `ChatMessageStream.kt:481-482`,
which writes `messageAppData.message = JsonPrimitive(messageContent.displayLabel)`.
Make `summaryLine()` (or whatever you named it) good and you're done.

---

## Wire-up checklist (copy into PR description)

```
- [ ] ChatProtocol.kt: const ChatPollMessageDataType = 213
- [ ] PollDescriptor.kt: @Serializable wire format with isValid() + summary helper
- [ ] MessageContent.Poll(descriptor: PollDescriptor?) + UNPARSEABLE_POLL_LABEL
- [ ] ActionPolicy decided — default StructuredOneShot, override only if your kind
      needs reactions/edit/reply/forward (document the *why* in a comment)
- [ ] MessageContentParser: parsePoll() returns Poll(null) on failure (NOT null);
      serialize/dataTypeFor branches
- [ ] PollBubble.kt: handles descriptor == null with "update the app" chip
- [ ] MessageBubbleRaw.kt: dispatch branch for MessageContent.Poll
- [ ] PollComposerSheet.kt: fullscreen Dialog using sendNewTypedMessage
- [ ] AttachmentOptions.kt: onPollClick parameter + entry
- [ ] AttachmentOptionsTest.kt: pass onPollClick = {} in all setSpec blocks
- [ ] ConversationContent.kt: showPollComposer state + wire-up + sheet block
- [ ] strings.xml: chat_poll_share, chat_poll_composer_title, chat_poll_unparseable
- [ ] AppModule.kt: register kind-specific singletons (only if needed)
- [ ] PollDescriptorTest.kt: isValid + round-trip + parse-failure
- [ ] Defragmenter probe NOT touched (it's generic on purpose; Step 5's parser
      branch is what wires it)
```

---

## Known gotchas

- **`descriptor` MUST be nullable on the `MessageContent` subtype.** Every
  existing kind enforces this. The parser uses null to signal "I know it's a
  Poll but couldn't decode the JSON." The bubble renders an unparseable chip
  on null. The sender path `requireNotNull`s before serializing.
- **The 7000-byte header limit.** `ChatProtocol.MaxHeaderContentBytes`. If
  your descriptor could exceed it (e.g. embedded base64 image data), you
  need a payload-based design, not a typed kind.
- **Payloads on a typed message are the exception.** `sendNewTypedMessage`
  takes an optional `payloadBundle`, but a payload is a fetch and a cache
  entry. Use it only as described in "Payload-bearing typed kinds".
- **Don't override `actions = ActionPolicy.Standard` casually.** Polls and
  dice rolls shouldn't be edited or forwarded. The default
  `StructuredOneShot` is the right answer for almost every typed kind.
- **Don't replicate the recipe inline anywhere.** This doc is the single
  source of truth — link to it from code comments, don't restate it. The
  old kdoc at `MessageContent.kt:13-19` rotted because the recipe grew and
  the comment didn't keep up; that's why this file exists.

## Payload-bearing typed kinds

`sendNewTypedMessage(..., payloadBundle = bundle)` lets a typed kind carry media.
Five kinds do:

- **Event cover photo** (`event/EventComposerSheet.kt`): an optional image under
  `chat_web0`, rendered above the card.
- **ViewOnce** (`dataType = 216`, `viewonce/`): exactly one photo or video under
  `chat_web0`, which only the viewer may ever load.
- **AgentUi** (`dataType = 219`, `agentui/`): an agent-sent JSON tree under `agent_ui` plus images
  under `chat_web0..9`; see `AGENT_UI.md`. It has no composer or attachment entry.
- **Moment** (`dataType = 221`, `moments/`): a moment shared as one carries its photos and videos
  under `chat_web0..n`, as a media message does; see "Moment" below.
- **ProfileCard** (`dataType = 222`, `profilecard/`): the sender's profile card, its picture
  (the card export, the circle card for a circle share) under `chat_web0`; the descriptor holds
  `schemaVersion`, `circleId` (the circle whose card was sent; absent for the public card) and `cardId`
  (the stored card, its profile attribute's id; all zeros for a card never stored, absent on older
  messages).
  "Open card" opens that card in the app, or, when the reader can't read it, the one `pickCard` finds, and says so. Not forwardable: a circle card
  must not leave the circle it was sent to.

A kind whose content is usually small but can outgrow the header (AgentUi) can carry it either
way: an optional field in the descriptor when the encrypted descriptor still fits
`MaxHeaderContentBytes`, a payload otherwise. Check the encrypted size, not the plaintext
(`HomebaseProtocol.fitsHeaderContent`, which `ChatMessageSizer` uses too). The bytes already live in the drive payload cache, so do
not add a second byte cache; AGENT_UI.md §2 describes how AgentUi loads and holds decoded trees.

For a kind whose media must stay private, as ViewOnce's does:

- Build the bundle with `MessageAttachmentBuilder.buildSingle(..., payloadKey =
  PAYLOAD_KEY_MESSAGE_WEB + "0")`, then `withoutThumbnails()`. `ChatMessageSenderService`
  also sets `seedCache = false` and `omitThumbnails = true` for 216, which covers the
  thumbnails the video processor generates during encryption.
- Keep the header `previewThumbnail` null.
- Dispatch the bubble before any media code in `MessageBubbleRaw`, and give
  it a custom `ActionPolicy`: reply and inline reactions on; `allowCopy = false`, forward and
  share off, so the payload leaves only through the viewer.
- Make `collectConversationOverview` skip the kind, and refuse it in
  `forwardMessage`.
- Leave `ChatMediaAutoSaveRules` alone: it already rejects any `dataType != 0`.

## Moment (`dataType = 221`)

A moment is a chat photo, video or set of them that someone marked as worth keeping. It is a
typed kind with three shapes, told apart by `target` and `retracts`:

- **Shared as a moment.** The message carries the photos and videos as `chat_web0..n` payloads,
  built exactly as a media message's (`sourceHashes = true`). The text written with them is the
  descriptor's `description`, and the payloads' source hashes ride in its `sh`.

  ```json
  {"schemaVersion":1,"description":"Temple at dawn","sh":{"chat_web0":"5b0e…","chat_web1":"9c41…"}}
  ```

- **Marked afterwards.** No payloads. `target` is the `uniqueId` of an earlier message in the same
  conversation, the same reference a reply quotes (`ReplyPreview.replyUniqueId`); `keys` names
  which of its payloads (absent: all its photos and videos); `sh` copies the target's source
  hashes for those keys when it has them. It is a message of its own because a member can't change
  someone else's message.

  ```json
  {"schemaVersion":1,"target":"0d6f…","keys":["chat_web1"],"sh":{"chat_web1":"9c41…"}}
  ```

- **A retraction.** No payloads, never a row. `retracts` is the `uniqueId` of a moment message in
  the same conversation; `keys` names which of the photos it shows to take out (absent: all of
  them). It is how the photo's owner removes a moment someone else made from their photo, since
  they can't change or delete that member's message. It is quiet exactly as the other shapes are
  (same `dataType`).

  ```json
  {"schemaVersion":1,"retracts":"7a21…","keys":["chat_web1"]}
  ```

A shared moment its sender removed carries `"retracted":true`: its message is edited in place
through the ordinary message update, keeping its photos, description and `sh`. It is no longer a
moment anywhere, and in the chat it is an ordinary photo or video bubble (its description as the
text), with a plain message's actions except edit (`Moment.actions`).
Forwarding a shared moment sends an ordinary media message (`dataType` 0, its description as the
text, its `sh` kept), so a forward never makes a moment elsewhere and pushes and counts as unread
like any message. An older app reading it ignores the field.

No id, author or time: the envelope has them (the sharer is `originalAuthor`; the photo's owner is
the target's author). `description` is capped at 280 code points and `keys`/`sh` at
`MaxPayloadsPerFile` (25) entries, about 2.6 KB at most, far under `MaxHeaderContentBytes`.
`sh` is read leniently, like `MessageAppData.sh`: an entry that isn't a UUID drops only itself.
`isValid()` refuses a blank `keys` entry, `keys` without a `target` or `retracts`, both over their
caps, `target` together with `retracts`, and `retracted` on anything but a shared moment.

**Shown as a status line, never a bubble.** The
conversation shows a moment as one line in the status-message style: "Anna shared a moment".
Moments in a row by the same sharer collapse into one line with a count ("Anna shared 3 moments")
until any other message or status line comes between; tapping it hands the newest moment's id to
`ConversationListUiAction.OpenMoment`. A run also ends at a new day. A mark whose loaded target is deleted or has lost the chosen
photos drops out of the line; one whose target isn't loaded still counts, so the line can count a
moment the stream later drops (missing target, duplicate photo). A retraction never shows. A mark I
hid, or that a loaded retraction from its photo's owner takes all of, drops out of the line; a
shared moment that is retracted, hidden by me or wholly retracted by its owner is a photo bubble
instead. Only loaded retractions are seen by the line, like loaded targets. With a descriptor that doesn't parse,
the message is a bubble showing the Unknown chip, which is also what an older app shows.

**Quiet.** A moment never knocks on the conversation's door:

- No push: `MessageContent.Moment.pushesToRecipient` is false, so `sendNewTypedMessage` sends it
  without an app notification.
- Not unread and no reorder: `leavesConversationRow` is true for a moment, so the live bump skips
  it, and the cold-load queries in `ChatReadCount.sq` exclude `dataType` 221 next to 202 and 220.
  The unread counts already count only `dataType = 0`.

**Stream.** `MomentStream.momentsIn(conversationId)` reads the conversation's moments from the
local database, newest first, each resolved to its media: its own payloads, or the target's chosen
ones. A marked moment whose target isn't here (or is deleted, or has none of the chosen payloads)
is skipped. A source hash appears once in the stream: a photo already in an earlier moment is left
out of a later one, and a later moment left with nothing is skipped. The check trusts the sender's
hash; the earliest by the server's time wins, and a target's own hashes beat a mark's copies.
Moments and targets past the conversation's exit cutoff are left out. A retracted shared moment is
left out, and so are the photos a retraction takes out of a moment, before duplicates are dropped,
so a later moment of the same photo that isn't retracted can show it.
A mark never beats the moment message it marks.

**Whose retraction counts.** A retraction is honoured only when whoever posted it is the photo's
owner: whoever posted the message here (its `sender`, null being me), so a forwarder owns their
forward. For a mark, that is the marked message's poster; for a shared moment, its own (who would
normally retract it with `retracted` instead). Anyone else's retraction, an unsent one, one of a retraction, and one of a
moment that isn't here change nothing; an unsent retraction keeps its bubble with retry. Retractions of one moment add up; one naming no `keys` takes it all.

**Hide for me.** Anyone can hide a moment for themselves. It is a local tag on the moment message
(`ChatProtocol.MomentHiddenTag`, `MessageUiModel.isMomentHidden`), written the way a message pin
is (`ChatMessageActionService.hideMoment`: the optimistic tag write, then an
update-local-metadata-tags outbox row), so it syncs across my own devices and never reaches
anyone else. My stream (`momentsIn`) leaves hidden moments out, before duplicates are dropped; the
chat-wide facts the menu decides on (`ConversationMoments`) don't, so a hidden photo still counts
against a duplicate mark. There is no unhide yet. Between two different moments of one photo the
winner goes by each viewer's server time, so it can differ per viewer.

**Sending.** `ChatMessageSenderService.shareMoment` and `.markMoment` (`moments/MomentSend.kt`)
send the two shapes. Photos' selection sends the shared shape ("Share as moment", `MomentShareService`): a chat
picked from the recipient list, an optional description, the Moments send quality, and each item's Photos ID
as its source hash. Its `ActionPolicy` is `StructuredOneShot`.

**Marking afterwards.** The message long-press menu (own and received) starts
with a moment entry, decided by `momentMenuEntry` (`moments/MomentMark.kt`) for the item
long-pressed in a multi-item message, else for the whole set:

- **"Mark as moment"** on a message with moment media (`momentMedia()`: the photos and videos of a
  plain message or a moment; never stickers, a link preview, a location map or another typed
  kind's art such as an event cover) that is on the server, not deleted, and not a moment message
  itself.
- **"Remove from moments"** instead, when my sent marks show that item in the stream (or, for the
  whole set, any item); a mark of mine whose photo someone else's earlier moment shows doesn't
  count. Every sent mark of mine of the message that names the item changes (`planMomentUnmark`),
  whether or not it shows anything: for the whole set it is deleted; for one item it is edited in
  place through the ordinary message update to name only its other items (its `sh` narrowed to
  match), or deleted when it named no other. Marks are metadata only; the marked message stays.
  Each change stands alone; unless every one went through (a delete counts only once queued), a
  snackbar says the remove didn't finish, and with no mark to change, that there was nothing to
  remove.
- **"Remove from moments" by the photo's owner.** On a message I posted here (as for
  retractions), when every item is shown by my marks or named by someone else's mark (`ConversationMoments.others`:
  their sent marks of it, less what honoured retractions took), Remove also sends a retraction for
  each of their marks naming the item (`planMomentRetractions`: for the whole set, the whole mark;
  for one item, that item, or the whole mark when it named only that). My own marks change as
  above. Each retraction is sent on its own and counts like a mark change. My retractions still
  sending already take their marks out of `others`, so Remove isn't offered, or sent, twice.
- **"Hide for me"** on someone else's message, when no item is shown by my marks, every item is
  named by another member's mark, and one of theirs naming it isn't hidden yet. When only marks I hid cover
  it, there is no entry: it is still a moment for the duplicate check, and there is no unhide. It hides each of their
  marks naming the item, whole (a mark is hidden as one moment, not per photo). Each hide stands
  alone; a snackbar says it's hidden, or that it didn't finish.
- **A shared moment** offers nothing here, since a status line has no menu: its Remove and Hide
  are in the viewer's detail menu (below).
- **Never a Photos copy.** Removing or hiding a moment never touches a copy in the Photos library.
- **Only sent marks are moments.** Sent means its create reached the server
  (`MessageUiModel.isOnServer`): an edit re-adds the pending tag, but a mark whose edit is pending or
  failed is still on the server and stays a moment and in the status line. A mark whose create is
  still sending or failed shows as its own bubble with retry and delete, so it never turns the
  entry into Remove. A mark of mine still sending does
  count against a duplicate.
- **Not before the first read.** Until the conversation's moments are read, the menu has no moment
  entry and a mark is refused.
- **No duplicates.** Items already in the chat's stream (same source hash, else same message and
  payload key, `momentMediaKey`) are left out of the mark. With none left, nothing is sent and a
  snackbar says it's already a moment. A mark just sent joins the held state's media keys at once,
  so a quick second tap finds it.
- **One at a time.** While a mark or remove of a message runs, its menu has no moment entry and a
  second start is ignored. Success says so in a snackbar, since the status line can be far from
  the message; a failure names the step and passes the server's reason on (UI_BEHAVIORS.md).

**Sharing from the attachment editor.** The full-screen attachment editor of a
conversation shows a "Share as moment" switch in its tool row, after the quality chip, off by default.
While it's on, the destination label reads "Moment for <chat>" and the caption hint "Describe this
moment". In a window under 600dp wide the quality chip drops its name, so the row fits on one line.

- **Only photos and videos.** The switch is offered by `canShareAsMoment`, the rule `shareMoment`
  enforces (`isPhotoOrVideo` on the content type the send gives each item, never a sticker), so it
  never offers a set the send refuses. It is hidden while view-once is on; view-once is hidden
  while the switch is on. Adding an item that doesn't qualify hides the switch and turns it off. The
  chat-list camera, which picks its recipient later, has no switch.
- **Send shares one moment.** With the switch on, Send shares the set as one moment (`shareMoment`)
  instead of a message, and the caption is its description. A reply being written stays in the
  composer.
- **The Moments quality for this send.** Turning it on starts this send at the Moments app's send
  quality (`SendQualityApp.Moments`, HD by default, which is how a Standard chat setting moves to
  HD; assumed to be the intent). The quality chip then changes this send's quality, not a setting,
  and turning the moment off restores the chat setting. The quality still goes through
  `UserUploadBuilder` as for any send.
- **Pointing instead of copying** (`shareOrMarkMoment`, planned by `planMomentShare`). Each item's
  source hash is read off the main thread by the builder's own rule (UPLOADS.md section 3.8), once:
  the shared items carry it into the build. An item someone else in this conversation already sent
  (a loaded message, on the server, not deleted, not a moment message) is not uploaded again but
  marked, one mark per message, credited to its sender, planned by the menu's `planMomentMark`. A
  match must also agree with the payload: the same kind (photo or video), the same shape within 2%,
  no larger than the pick (the same size when it was sent untouched), for a video the same length
  within a second when both are known, and the pick rendered upright at the payload's inline
  preview size within a mean difference of 24 per channel of that preview (`looksLike`; a video
  compares its poster). These catch a mistaken match, not a deliberate one: **pointing trusts the
  other member's message** (its hash, size and preview are theirs to write), so a member who has my
  photo can make a pointed moment show their copy, credited to them. A pick that fails a check,
  whose size is unknown, or that was trimmed or edited is shared. An unedited pick is left out when
  my own moments already hold its hash (`ConversationMoments.myMediaKeys`), or when someone else's
  moment holds it and the same checks pass against that moment's payload
  (`ConversationMoments.othersMedia`); otherwise it is shared. An item whose hash can't be read is
  shared, and before the moments are read everything is. Only the loaded messages and the held
  `ConversationMoments` are looked at, so a match beyond the loaded window is sent as a copy.
- **Order and outcome.** Video posters are made first, as for any send. The shared part is built
  and sent first, then the marks, each on its own; `MomentMarkHandler.markForShare` plans each mark
  against the moments held then (those the share read, if the chat has switched since) and says
  whether it was sent, already a moment, busy (a mark
  or remove of that message is running) or unchecked (the moments weren't read); busy and unchecked
  count as failed. The caption
  goes with the shared part, else with the first mark sent. The outcome is shared, already a
  moment (nothing sent), partly shared (naming the part that failed and the reason) or failed, each
  with its own snackbar.
- **Work in progress.** While a share runs (`MessageListUiState.sharingMomentIn`, the conversation,
  set before the work and cleared in a `finally`), that conversation's editor stays open: Send shows
  a spinner described as "Sharing…" and is disabled for as long as the share runs, and the caption,
  quality chip, moment switch, add-more, item removal, crop, draw, trim and the sticker toggle are
  disabled, and anything that would change the set there (a drop, a paste, an edit) is ignored
  (`changesEditorSetOf`). A second share in that conversation is ignored. My shared moment counts
  as mine while it is still sending, and the moments held take its hashes as soon as it is queued
  (`ConversationMoments.withShared`). The
  message placeholder isn't used: it draws a message bubble, and a moment is a status line. A share
  in another conversation runs on its own (`sharingMomentIn` is a set). When everything went, or
  the new photos went and only some marks failed, the editor that shared closes and the caption
  clears if it is still the one sent. When marks went but the new photos failed, that editor stays
  open holding only the items that went nowhere, caption kept unless a mark carried it. Already a moment or failed leaves
  both, to try again.

`ConversationMoments` (my sent marks by the message they mark, and the stream's media keys) is
read from the database when the conversation opens, whenever the chat database changes for it
(`ChatMessageStream.databaseChanges`: a batch for it, a finished sync, an upload ending) and
whenever a moment in its loaded window changes.


**The viewer from a chat.** Tapping a moment status line (`OpenMoment`) opens the
Moments app's viewer (Timeline, Album and Reels, the detail pager, reactions and comments) filtered
to that chat, at the first moment of the tapped line's run still in the stream (none: the viewer
opens at the top and says the moment is no longer available): `Route.ChatMoments`, whose detail is `Route.ChatMomentDetail`,
both fed by one `ChatMomentsSource` (homebase-core, `moments/services/ChatMomentsSource.kt`) held
by the feed's back-stack entry. Its header is a back arrow and the chat's name (as the chat's own
header names it), with no app bottom bar; `offers.create` is false, so there is no create button.

- **What it shows.** `MomentStream.momentsFlow` (my stream as `momentsIn` reads it: sent moments
  only, with my retractions still sending already counted, resolved, deduplicated, retractions honoured, what I hid left out), re-read on the same
  signals as `ConversationMoments`, my own optimistic writes (a reaction, a hide) included. The
  source gives the viewer one `MomentsLoad` (the moments and Loading, Loaded or Failed) so the list
  and the spinner can't disagree; a first read that fails ends the spinner and the next change reads
  again. Each moment's media are the payloads it resolved to: its own for a shared
  moment, the marked message's chosen ones for a mark. Timeline sorts by when it became a moment,
  Album by when its photos were sent.
- **Who and when.** The detail's audience line is "Shared by <who made it a moment>" (as in R1 of
  #2833: Anna's photo marked by Ben reads "Shared by Ben"), with "Sent by <the photo's poster>"
  under it for a mark, and when it was shared. "Show in chat" returns to the conversation and jumps
  to the status line of a shared moment, or to the marked message (`selectConversationOnChatList`
  with the message id, as the conversation media screen does).
- **One set of reactions and comments**, the message's own: the shared moment's, or for a mark,
  the marked message's. Reactions are chat reactions on that message (`toggleReaction`,
  `getReactions`), which post nothing in the chat. Comments are that message's replies in the chat
  (`MomentStream.repliesTo`: one read of the conversation, newest first, back to the oldest
  moment's message, grouped by the message each reply quotes, not deleted; re-read only on a change
  in this conversation; see OPTIMIZE.md), read-only: posting one from the viewer would send a chat reply, a
  bubble in the chat, so the viewer has no composer (`MomentsSource.offers.newComments` is false)
  and no "be the first" line. A reply can be reacted to; editing and deleting replies stays in the
  chat. Counts show as in the Moments app; nothing prompts.
- **Remove and Hide** in the detail menu, decided by `ChatMoment.viewerRemoval` and described to
  the viewer by `MomentsSource.removal` (its label, no dialog, its failure text): on my shared
  moment, Remove edits it to `retracted`; on my mark, Remove deletes the mark; either one, on photos
  I posted, then retracts everyone else's marks of them, as Remove in the chat does; on someone
  else's mark of my photo, Remove sends a retraction of the whole mark; otherwise Hide for me (the
  local tag). No dialog: the moment leaves the stream and the detail closes; a failure keeps it and
  says why. Once my own moment is gone the removal counts as done: a retraction of others' marks
  that fails says so on its own (`MomentsSource.notices`), not as "couldn't remove".
- **Editing the description** is the sharer's, as in the Moments app: it edits the moment message's
  descriptor in place through the ordinary message update.
- **What it doesn't offer.** Adding people and the delivery list (`offers.audienceTools` false),
  posting comments and upload progress (`offers.uploads` false: a moment's
  sending shows in the chat). Saving and sharing a photo or video work as in the Moments app, from the chat
  drive. Videos play inline with the Moments viewer's own player.

**The Moments button and the other ways in.** A chat with moments in my stream
(`momentsIn`) shows a Moments icon button in its top bar, beside ⋮, while any of them is unseen;
otherwise ⋮ → Moments is the way in.

- **What it shows** (`unseenMoments`, `moments/UnseenMoments.kt`). A moment is unseen when someone
  else posted it and the server stamped it (`created`, which the sender can't set) after the chat's
  seen-up-to. The icon is tinted primary with a badge and reads as a plural count ("3 new moments")
  to a screen reader.
- **Tap** opens the viewer (`OpenMoment`) at the oldest unseen moment, or the newest with none
  unseen. **⋮ → Moments**, next to Search, opens the whole stream at the top.
- **One read.** `MomentStream.conversationMomentsFlow` gives the chat's `ConversationMoments` and
  its unseen moments (`MomentsInChat`) from one read per change; the count follows the seen-up-to
  (`ConversationParticipantLookup.momentsSeenUpToFlow`) without a reread.
- **Seen state** is a watermark per chat: `momentsSeenUpTo` in the conversation file's
  `localAppData.content` (`ConversationLocalAppDataJson`), the owner-private content that already
  carries `lastReadTime` and the draft. It syncs across my own devices that way and never reaches
  anyone else. A moment is seen once its detail page is shown (the settled pager page, the wide
  pane, Reels): `MomentDetailViewModel.markShown` calls `MomentsSource.markShown`, which only
  `ChatMomentsSource` keeps; for a moment someone else posted
  it hands its `created` to `ConversationService.markMomentsSeen`, which does nothing unless that is
  past the stored value (the conversation file's, not the merged model's, so a value another
  device's write dropped is written again, as the later of it and the merged value) or its last push
  failed to queue, then writes optimistically and queues the push. Every
  write of that content (draft, read marker, seen-up-to) stamps and queues under one lock per
  conversation, shared app-wide (`LocalAppDataLocks`), so no write drops another's field and the
  pushes queue in stamp order. It only
  moves forward, and the conversation merges keep the later of the two values. Being a watermark, opening a moment marks the older ones seen too, and
  the wide pane and Reels, which start on the newest, mark everything. Like every field of that
  content, two devices writing it at once can lose one write: the last push wins the whole content.
  An older app on another of my devices doesn't know the field, so its next write of that content
  (a read, a draft) drops it, and moments read as unseen again until that device updates.
