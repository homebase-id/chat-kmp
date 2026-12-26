# AgentUi: agent-composed interactive cards

A typed message kind (dataType 219) where an agent composes a card from a fixed set of native
blocks, and people act on it (approve, pick, fill in) without leaving the chat. Actions come back
as typed messages (dataType 220). Follows `ADDING_TYPED_MESSAGE_KIND.md`; it is the third
payload-bearing kind, and has no composer or attachment entry (only agents send it).

For which node to use when, and examples of good and bad cards, see `AGENT_UI_GUIDE.md`.

## A2UI decision

Evaluated Google's A2UI spec v0.8 (the page marks it legacy; v0.9.1 is current, v1.0 a candidate).
We adopt a subset of its shape, not its transport or styling.

Taken: the flat component list with string ids and a root id; the component names where they
overlap (Column, Row, Card, Text, Image, Divider, List, Button, CheckBox as `toggle`, TextField as
`textInput`, MultipleChoice as `select`); the `userAction` idea (action name plus context values).

Dropped: the JSONL stream (`surfaceUpdate`, `beginRendering`, `deleteSurface`; an edit replaces the
whole tree); data-model binding and JSON-pointer paths (inputs hold local state and are read when
an action fires); URL images (an image names one of this message's own payloads); Video, Audio,
Modal, Tabs, Slider, DateTime; every style or size prop.

Added: `chip`, `table`, `progress`, `listItem`, `facts`, `badge`, and `url` on `button`. A carousel is
`list` with `direction: "horizontal"`. A callout is a nested `card` with a `tone`, not a node of its own.

Re-check against A2UI when bumping `schemaVersion`.

## Wire format

### 1. Header (`appData.content`, dataType 219): `AgentUiDescriptor`

```json
{"schemaVersion":1,"fallback":"Draft post for X and LinkedIn","title":"Draft post","rev":0}
```

- `fallback`: required, non-blank, at most 1000 code points. Shown while the tree loads and if it
  fails.
- `title`: optional, at most 80 code points. The card's one-line summary (conversation list, pins,
  search, "Copy") is the title, or the first 80 code points of `fallback` without one.
- `rev`: integer, 0 or more. The agent bumps it on every edit.
- `tree`: optional, the whole tree object from section 2, inline. Present only when the descriptor
  with it still fits the header (below). When present the receiver renders it from the header and
  ignores any `agent_ui` payload.
- No id, author or timestamp: the envelope has them. An invalid header renders the "please update"
  chip (`AgentUi(null)`); the message is never dropped. `schemaVersion` other than 1 is invalid.
- Push notification text is the generic "Agent card", never the content.

### 2. Tree: inline or payload

The app caps `appData.content` at `MaxHeaderContentBytes` = 7000 bytes after encryption
(`HomebaseProtocol.fitsHeaderContent`, the same rule a long text message uses), which is base64 of
AES-CBC with PKCS7 padding: `4 * ceil((16 * (floor(n / 16) + 1)) / 3)` for `n` plaintext
bytes. That allows at most 5247 bytes of descriptor JSON. The agent minifies the tree, puts it in
`tree`, and keeps it there when `AgentUiDescriptor.withInlineTree` says the whole descriptor fits;
otherwise the header has no `tree` and the tree goes in the payload. With a typical 100-byte
fallback and title that leaves about 5.1 KB of tree, which holds every showcase card except long
reports and big tables. The inline tree is decoded off the main thread when the message is mapped
(`MessageContentParser.parseForDisplay`; plain `parse` leaves it raw), and rides on `MessageContent.AgentUi.inlineTree`, so the card has its
full height on the first frame and does no fetch.

Payload key `agent_ui` (`ChatProtocol.PAYLOAD_KEY_AGENT_UI`; the server requires `^[a-z0-9_]{8,10}$`),
contentType `application/json`, encrypted with the message key.

```json
{"root":"id","nodes":[{"id":"id","type":"column","fallback":"optional plain text", "...":"props"}]}
```

Every node may carry `fallback`. An unknown `type` renders its `fallback` (nothing if absent).

A payload tree is fetched when the message is surfaced (`ChatMessageStream.onMessagesSurfaced`, for
every conversation, open or not), not when the bubble is composed. `AgentUiTreeLoader` dedups
in-flight fetches and keeps the last 200 decoded trees in memory, keyed by file, payload
`lastModified` and iv; the bytes stay in the drive payload cache. A card scrolled away and back, or
warmed before the chat opens, has its full height on the first frame. Until a payload tree is ready
the card shows the fallback in a fixed-minimum-height placeholder, so it grows once and does not
start from a one-line bubble.

### 3. Images

Separate payloads `chat_web0` to `chat_web9`. `{ "type":"image", "payloadKey":"chat_web0", "alt":"..." }`.
`alt` is required. A key that is not an image payload of this message, or a missing `alt`, renders
the alt/fallback text. Remote URLs are not a thing.

The bubble shows the payload's embedded `previewThumbnail` at once and then loads the
`THUMB_MEDIUM` server thumbnail, never the full image; the agent uploads standard thumbnail sizes
with each image. The image box takes the image's own shape from the payload's thumbnail sizes (between 9:16 and 3:1, at most 320 dp tall; 16:9 when unknown), so loading never changes the card height.
Tapping an image opens the conversation's full-screen viewer (`MediaDownloadHandler.mediaViewerFor`),
which loads the full payload and pages through the card's images only, with no caption.

### 4. Node catalog

| type | props |
|---|---|
| `column`, `row` | `children` (ids), `spacing`: none, small, medium |
| `card` | `children`, `tone`: default, primary, secondary, error (applies to nested cards only; the root card always uses the normal message bubble colour) |
| `text` | `markdown` (chat markdown subset, links open on tap), `style`: title, body, label, caption; `tone`: default, primary, secondary, error |
| `image` | `payloadKey`, `alt` |
| `chip` | `label`, `selected?` (display only) |
| `badge` | `label`, `tone`: neutral, primary, success, warning, error (display only, takes no taps) |
| `listItem` | `title`, `subtitle?`, `caption?`, `trailing?` (the id of one button, badge or chip; another node type is dropped) |
| `facts` | `items` `[{label,value}]`: label/value rows; an item with neither is dropped |
| `divider` | |
| `list` | `children`, `direction`: vertical, horizontal |
| `table` | `header` (strings), `rows` (arrays of strings) |
| `progress` | `value` 0..1 or null (indeterminate), `label?` |
| `button` | `label` (required: a blank label refuses the tree), `style`: filled, tonal, outlined, text, destructive; at most one of `action`, `copy` (a non-blank string of at most 2000 code points, copied to the clipboard on the device and never sent) and `url` (`https://` and a host, ASCII URL characters only (percent-encode the rest), no userinfo, at most 2000 characters; opened on the device and never sent); two of them, or a bad `url`, refuse the tree |
| `toggle` | `label`, `value`, `action?` (fires on change) |
| `textInput` | `label`, `value`, `multiline`, `maxLength`, `action?` (single-line only: fires on the keyboard's send key) |
| `select` | `label`, `options` `[{id,label}]`, `value?`, `action?` (fires on pick) |
| `multiSelect` | `label`, `options` `[{id,label}]` (ids without `,`), `value?` (array of ids), `min?` (0), `max?` (option count); no `action`: sent only via `include`, and an including button is disabled while the count is outside `min..max` |

`action` = `{ "id": "[a-z0-9_.-]{1,64}", "include": [nodeIds] }`. An invalid id drops the action
(the button is disabled). The acting node's own value is always sent; `include` adds other input
nodes. Ids that are not inputs are ignored.

Enums outside the list fall back to the first listed value (`body`, `default`, `small`, `filled`,
`vertical`, `neutral`). Wrong JSON types read as absent.

### 5. Limits

| Limit | Value | Over the limit |
|---|---|---|
| inline: whole descriptor, encrypted | 7000 bytes (5247 plaintext) | sent as payload instead |
| payload bytes (checked before parsing) | 64 KB | tree invalid |
| JSON nesting | 8 | tree invalid (an inline tree too deep to parse still leaves the header's fallback) |
| nodes in the list | 200 | tree invalid |
| tree depth | 10 | tree invalid |
| children per node | 50 | tree invalid |
| images | 10 | tree invalid |
| each ref'd id used once (no cycle, no diamond), ids unique, root present | | tree invalid |
| something visible: non-blank text, a labelled chip or badge, a list item, facts, a table, an image, an input, a button, or an unknown node with a fallback | | tree invalid |
| button `label` non-blank; `copy` non-blank, at most 2000 code points; `url` https, at most 2000 characters; at most one of `action`, `copy`, `url` | | tree invalid |
| text / fallback | 2000 code points | clamped |
| labels, table cells, alt | 200 code points | clamped |
| table | 20 rows x 8 columns | clamped |
| facts | 12 items; label and value 200 code points each | clamped |
| options | 50 | clamped |
| multiSelect `min`/`max` | 0 to option count, `min` <= `max` | clamped |
| `include` | 19 ids (the acting node makes 20) | clamped |
| input value | 1000 code points (`maxLength` 1 to 1000) | clamped |

An invalid tree shows the header `fallback`. Missing child ids are dropped. The `Invalid` reason
names the node and field (`text node 't0' has no markdown (it has "text"; put it in "markdown")`);
"nothing to show" and a missing root list up to five things the decoder dropped or found empty.
Unknown props are ignored, never refused. `AgentUiTree.decode`
is pure, common and never throws, so the agent can use it to validate before sending.

### 6. Action reply (dataType 220): `AgentUiActionDescriptor`

```json
{"schemaVersion":1,"target":"<AgentUi message uniqueId>","rev":2,"actionId":"approve","label":"Approve","values":{"caption":"..."}}
```

- `values`: node id to string. Toggles `"true"`/`"false"`, selects the option id, multiSelects the picked ids
  joined by `,` in option order (`""` for none), inputs the text.
  At most 20 entries, each at most 1000 code points; the values serialized at most 2796 bytes
  (`AgentUiActionDescriptor.valuesFit`) and the whole descriptor at most 4096 bytes. The app stops a
  text input growing past the budget but never cuts what it already holds; the agent refuses a tree
  whose defaults already overflow an action (`AgentUiTree.overBudgetActions`), counting each
  included multiSelect at its longest possible value.
- `target` points at another message. Who acted is the server-set sender of this message
  (`originalAuthor`), never a field here. The agent identity itself cannot act.
- Push: none (`pushesToRecipient = false`). Older apps show the Unknown chip for each action.

### 7. Edit semantics

The agent bumps `rev` in the header (an update) and sends the new tree the same way as a new card:
inline if it fits, and then deletes any old `agent_ui` payload; otherwise it uploads the payload and
leaves `tree` out of the header. Receivers re-render from the new header, or re-fetch when the
payload's `lastModified` or iv changes (both are in the loader key, and the fetch is cache-addressed
by `lastModified`). Typed text survives an edit unless that input's default changed.

An action whose `rev` is older than the card's is stale: the agent must reject it. After a terminal
action (for example Approve posts something) the agent must edit the card to remove the buttons.
The app disables an action after one send per `rev`, and re-enables it if the send fails. While the
send is in flight the control shows a spinner; after it succeeds the button shows a check and stays
disabled (saved with the list item). The app also treats your own replies in the loaded conversation
(`AgentUiConversation.answeredByYou`, same target and `rev`) as sent, so reopening the chat neither
spins nor sends the same action again. A reply whose card is loaded is folded onto it, like a poll
vote (`foldAgentUiReplies` before clustering, so it never splits the agent's cluster): the card lists
each sender's latest choice at its `rev` above the footer (`AgentUiConversation.choices`, yours first,
three then "+N more"). A reply whose card is not loaded renders as a muted line with short values;
tapping it scrolls to the card. Replies are never the chat list's last message or its sort key
(`dataType NOT IN (202, 220)` in `selectAllConversationPlusLastMessage`, `leavesConversationRow` on
the live path), never count as unread, and push no notification (`pushesToRecipient = false`, also on
desktop).

### Card as a message bubble

A card sits in the same message wrapper as a text bubble and takes no gesture of its own: long-press
(touch), double-tap to react and right-click (pointer) open the usual message menu, and the card
never highlights as a whole. Its text and tables are selectable on a pointer device; buttons, inputs
and images keep their own taps, and right-click on an image opens that image's menu. The card takes
the cluster corners, the group sender name and the timestamp footer ("edited" once `rev` is above 0).
Copy in the menu copies the card's title, text, list items, facts and table rows (the `fallback` while a payload tree
is not loaded).

### 8. Reference: draft-post card

See `AgentUiFixtures.draftPostCardJson()` in `homebase-chat/src/commonTest/.../agentui/`:

```json
{"root":"card","nodes":[
  {"id":"card","type":"card","children":["head","pics","caption","chips","actions"]},
  {"id":"head","type":"text","style":"title","markdown":"Draft post"},
  {"id":"pics","type":"list","direction":"horizontal","children":["img0","img1"]},
  {"id":"img0","type":"image","payloadKey":"chat_web0","alt":"Slide one: the spring launch"},
  {"id":"img1","type":"image","payloadKey":"chat_web1","alt":"Slide two: the team"},
  {"id":"caption","type":"text","style":"body","markdown":"Spring is here. **Meet** the new release."},
  {"id":"chips","type":"row","spacing":"small","children":["ch_x","ch_li","ch_ig"]},
  {"id":"ch_x","type":"chip","label":"X","selected":true},
  {"id":"ch_li","type":"chip","label":"LinkedIn","selected":true},
  {"id":"ch_ig","type":"chip","label":"Instagram"},
  {"id":"actions","type":"row","spacing":"small","children":["approve","edit","discard"]},
  {"id":"approve","type":"button","label":"Approve","style":"filled","action":{"id":"approve"}},
  {"id":"edit","type":"button","label":"Edit","style":"tonal","action":{"id":"edit"}},
  {"id":"discard","type":"button","label":"Discard","style":"destructive","action":{"id":"discard"}}
]}
```

## Security

No webview, no scripts, nothing remote is ever fetched (a remote image would leak the reader's IP). A
`url` button only hands its `https` link to the system's link handler when the person taps it, like
a markdown link. Markdown images
render as link text. The tree is untrusted: validated, clamped, and a property test
(`AgentUiTreePropertyTest`) feeds random and oversized trees. Agent text is content, never app copy;
BiDi and zero-width characters are clamped by length only and render as content.

## Known gaps

- Text input in the message list: verify the IME does not cover the field on Android, and focus on web.
- Typed text is saved with the list item (`rememberSaveable`), so it survives scrolling away and
  back, but not leaving the chat. A sent action is also recovered from your replies in the loaded
  conversation slice; a reply older than that slice is not, so the agent still rejects stale or
  duplicate actions by `rev`.
