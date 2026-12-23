# Writing AgentUi cards: a guide for agent authors

How to compose a card that looks like part of the app. The wire format, validation and edit rules
are in [`AGENT_UI.md`](AGENT_UI.md); this page is about choosing nodes and staying inside the limits.
Every number below comes from `AgentUiLimits`, `AgentUiDescriptor`, `AgentUiActionDescriptor`,
`Dimens.AgentUi` and `AgentUiRenderer.kt`.

## What the reader sees

- The card is at most **360 dp wide** (520 dp on windows 600 dp and wider), with 16 dp padding and
  a 24 dp corner. Plan for a phone: about 330 dp of content width.
- A root `card` does not draw a second box, and its `tone` is ignored: the bubble always has the
  normal incoming or outgoing message colour, like a text message. For a highlighted or error block,
  nest a `card` with a `tone` inside the root.
- A display `chip` is a label, not a button: selected shows as a filled tag with a check, unselected
  as plain muted text. Neither takes taps; use `select` for choices.
- Colours and type come from the reader's Material 3 theme. You pick a role (`tone`, `style`), never
  a colour or size. Light and dark mode both work without you doing anything.
- Until the tree is ready, and whenever it is invalid, the reader sees `fallback`. Write it as a
  complete one-line summary ("Draft post for X and LinkedIn, waiting for approval"), not "Loading".

## Nodes and when to use them

| Node | Use it for | Avoid |
|---|---|---|
| `card` | The root (its `tone` is ignored), or one highlighted block inside it, where `tone` applies. `tone: error` adds an error icon and is for failures only. | Cards inside cards inside cards. One level of nesting is enough. |
| `column` | Stacking blocks. `spacing` small (8 dp) is the default; medium (16 dp) separates sections. | A column with one child. |
| `row` | A few short items side by side: chips, buttons. It wraps onto new lines when it runs out of width. | Long text in a row; it wraps unpredictably. |
| `text` | All prose. `title` once at the top, `body` for content, `label` for small headings, `caption` for metadata. Chat markdown works (bold, italic, links, lists). | Several `title`s. Markdown images (they render as link text). Tones for decoration: `primary` and `error` mean something. |
| `image` | A picture the person should look at. It keeps its own shape, at most 320 dp tall; only shapes outside 9:16 to 3:1 are cropped. Tapping it opens the app's full-screen viewer, which pages through every image on the card. | Text baked into an image (small on a phone, invisible to screen readers). |
| `list` | `vertical`: repeated items. `horizontal`: a carousel of 260 dp items, usually images. | A horizontal list of text; it scrolls sideways and hides content. |
| `chip` | Display-only tags ("X", "LinkedIn"); `selected` marks the ones that apply. | Chips as buttons. They take no taps; use `select` for a choice. |
| `badge` | A short status on a pill: "Shipped" (`success`), "Late" (`warning`), "Failed" (`error`), "New" (`primary`), "Draft" (`neutral`, the default). Display only. | Sentences in a badge; tones as decoration. |
| `listItem` | One row of a list: `title`, a muted `subtitle`, a smaller `caption`, and one `trailing` node (a button, badge or chip; anything else is dropped) at the end, at most 160 dp wide. Consecutive list items in a `column`, `list` or card are split by dividers. | Markdown bullet lists of things the person acts on or scans; a whole layout as `trailing`. |
| `facts` | Label/value pairs: totals, dates, status, an address (at most 12). The label column is as wide as its widest label, up to 40%, so keep labels short. | A two-column `table` for the same; bold-label markdown lines. |
| `divider` | Splitting two sections that spacing alone does not separate. | A divider between every block. |
| `table` | Small tabular data. A column whose cells all look numeric is right-aligned and narrower. | Wide tables: 8 columns is the cap, but 3 or 4 is what fits on a phone. |
| `progress` | A running job. `value` 0..1, or null while you cannot say. | Progress you never update. Edit the card (bump `rev`) as the job moves. |
| `button` | Actions. One `filled` primary action, `tonal` or `outlined` secondaries, `destructive` for discard or delete, `text` for minor ones. A `label` is required. With `copy` instead of `action` it copies text on the device, with `url` it opens a link (see below). | Two `filled` buttons. More than three buttons in a row. An action button that only opens a link. |
| `toggle` | An on/off setting, sent with a button (`include`) or on its own (`action`). | A toggle with an `action` for something the person will flip twice: it can be sent once per `rev`. |
| `textInput` | Short free text (`multiline` for a few lines). Set `maxLength` to what you will accept. | Long documents. A single-line input with an `action` sends on the keyboard's send key. |
| `select` | One choice out of a few options, shown as chips. With an `action` the pick is sent at once; picking the current option again sends nothing. | Dozens of options (50 is the cap; ten is already a lot of chips). |
| `multiSelect` | Several choices out of a few options ("Post to: X, LinkedIn"), shown as chips that toggle. `value` is the preselected ids; `min`/`max` bound the count, and a button that `include`s it stays disabled outside that range. Sent only through a button's `include`, as the picked ids joined by `,` in option order. | An `action` on it (ignored: taps never send). Commas in option ids (the option is dropped). |

Unknown node types render their `fallback` (or nothing), so older apps show the `fallback` of a
node they do not know. Give every `listItem`, `facts` and `badge` a `fallback` that says the same in
one line ("Order #1042: shipped"), and do the same for any node added after them.

A callout (a highlighted note, a warning, an error) is a nested `card` with a `tone` and a `text` in
it, not a node of its own: `primary` for a highlight, `secondary` for a quiet note, `error` for a
failure.

## Designing a card

- **One card, one job.** Decide the one thing the reader should decide or learn, and leave out what it
  doesn't need: a second topic goes in another message, notes on tools or method nowhere.
- **One order.** Title, a sentence or two with your recommendation, the evidence, the question, the
  actions. At most four texts besides captions, and two `select`/`multiSelect` questions.
- **Start on your recommendation.** Preselect it with the select's `value` instead of writing "(my pick)"
  in a label, on a select that a button `include`s: one with its own `action` can't send the option it
  starts on. Say why you'd pick it in the text, and never offer a button that contradicts a possible pick.
- **Name pictures people choose between.** Put each in a `column` with a `caption` that matches its
  option in the select under them.
- **Structure over prose.** Use `listItem` for things in a list and `facts` for label/value data;
  keep `text` for a sentence or two. A card that is one long markdown block reads like a wall of text.
- **Keep text body-size.** One `title` at the top; everything else `body`, `label` or `caption`.
  Markdown headings and bold lines are not section titles.
- **Two or three actions at most**, in one `row` at the bottom: one `filled` primary, the others
  `tonal`, `outlined` or `text`. Never one button per line.
- **Links are links.** Use a `url` button or an inline markdown link, never an action button that
  makes you send the link back.

## Actions

- `action` = `{ "id": "approve", "include": ["caption", "notify"] }`. The acting node's own value is
  always sent; `include` adds other inputs (at most 19, so 20 values in all).
- An action is sent once per `rev`. The control shows a spinner and stays disabled until you edit
  the card. If the send fails, the app re-enables it and shows "Couldn't send that action".
- After a terminal action (Approve posts something), edit the card to remove or disable the
  buttons, and reject actions whose `rev` is older than the card's.
- The reply holds at most 2796 bytes of serialized values. Do not prefill inputs so that an action
  is already over that budget: `AgentUiTree.overBudgetActions()` lists such actions; refuse the tree.
  A `multiSelect` counts at its longest possible value (its `max` longest ids), so set `max` or keep
  ids short when many options share a reply.

```json
{"id":"nets","type":"multiSelect","label":"Post to","min":1,
 "options":[{"id":"x","label":"X"},{"id":"li","label":"LinkedIn"},{"id":"ig","label":"Instagram"}],
 "value":["x","li"]},
{"id":"post","type":"button","label":"Post","style":"filled","action":{"id":"post","include":["nets"]}}
```

Tapping Post sends `{"nets":"x,li"}`; with no network picked the button is disabled.

- While a send is in flight the control shows a spinner. Once it is sent, the button settles on a
  check with its own label, stays disabled for this `rev`, and the card's other actions keep their
  own once-per-`rev` state. The app also reads your earlier replies in the loaded chat, so a
  reopened chat still shows the check and never sends the same action twice at one `rev`. You do
  not need to edit the card just to stop a spinner; reply with a message if that is all you need.
- The reply shows on the card, like a poll vote: a line above the card's time reads "You chose Keep
  · 10:42", and in a group each member's latest choice at the current `rev` is listed (three, then
  "+N more"). It takes no row in the chat and is not the chat list's last message. Only when the card
  is not loaded does the reply show as a quiet line ("You chose Keep") that scrolls to the card.

### Copy buttons

A button with `copy` copies that text to the reader's clipboard and briefly shows "Copied". It
never sends an action and never reaches you, and it stays usable after other actions are sent
and on the sender's own card (but not on a display-only preview). Use it for codes, links and commands the person will paste
elsewhere.

```json
{"id":"cp","type":"button","label":"Copy code","style":"tonal","copy":"ABC-123"}
```

`copy` is a non-blank string of at most 2000 code points, and a button has either `copy` or
`action`, never both; anything else refuses the tree (copied text is never silently cut).
Older apps that do not know `copy` show the button disabled.

### Link buttons

A button with `url` opens that link in the reader's browser and shows an open-in-new icon after its
label, so it never looks like an action. It sends nothing to you, and like a copy button it stays
usable after other actions are sent.

```json
{"id":"track","type":"button","label":"Track order","style":"outlined","url":"https://acme.example/orders/1042"}
```

`url` must start with `https://` (lowercase), have a host, and hold no spaces or `user@`; anything
outside ASCII URL characters must be percent-encoded. At most 2000 characters. A button has at most one of `action`, `copy` and `url`; a bad `url` or two of them
refuses the tree. Older apps that do not know `url` show the button disabled, so put a link the
person must have in the text too.

## Limits

| What | Limit | Over it |
|---|---|---|
| Inline tree (whole descriptor in the header) | 5247 bytes of descriptor JSON (7000 encrypted) | send the tree as the `agent_ui` payload instead (`AgentUiDescriptor.withInlineTree` decides) |
| Payload tree | 64 KB | tree invalid, fallback shown |
| Nodes | 200 | tree invalid |
| Depth | 10 levels | tree invalid |
| Children per node | 50 | tree invalid |
| JSON nesting | 8 | tree invalid |
| Images | 10 (`chat_web0` to `chat_web9`) | tree invalid |
| `fallback` | 1000 code points, non-blank | header invalid: the reader sees the "please update the app" chip |
| `title` | 80 code points | header invalid |
| Text, node `fallback` | 2000 code points | clamped |
| Labels, alt, table cells | 200 code points | clamped |
| Table | 20 rows x 8 columns | clamped |
| Facts | 12 items, label and value 200 code points each | clamped |
| Select and multiSelect options | 50 | clamped |
| multiSelect `min`/`max` | 0 to the option count, `min` at most `max` | clamped |
| Input value, `maxLength` | 1000 code points | clamped |
| Button `copy` | 2000 code points, non-blank, no `action` | tree invalid |
| Button `url` | `https://`, 2000 characters, no `action` or `copy` | tree invalid |

## When a tree is refused

`AgentUiTree.decode` returns `Invalid(reason)`, and the reason names the node and the field, so you
can fix the tree from it alone: `text node 't0' has no markdown (it has "text"; put it in
"markdown")`, `button 'b1' has no label`, `image 'i10' is image 11, limit 10`, `unknown node type
'link' (n3) has no fallback`, `child 'ghost' of 'root' is not in nodes`. "nothing to show" lists up
to five such problems. Props the decoder does not know are ignored, never refused, so newer cards
keep rendering on older apps; a misplaced prop only shows up in a reason when it leaves the node empty.

Inline is better: the card renders on the first frame with no fetch. A short card with a title,
a paragraph, a few chips and three buttons fits inline with room to spare; long reports and big
tables go in the payload.

### Images

- Upload each image as a separate payload `chat_web0`..`chat_web9` on the same message, with an
  embedded preview and the standard thumbnails. The card shows the preview at once, then the
  640 px (`THUMB_MEDIUM`) thumbnail; the full-screen viewer loads the full image.
- Send images at least 1280 px on the long edge, so the thumbnail is sharp. Older apps crop every image
  to 16:9, so keep the subject near the middle.
- `alt` is required and is what screen readers read. Describe the picture ("Slide one: the spring
  launch"), not the file ("image1.png"). A missing `alt` or a key that is not an image payload of
  this message shows the alt or fallback text instead.

## A good card

A draft post waiting for approval: one title, the images in a carousel, the text, the target
networks, and one clear primary action.

```json
{"root":"card","nodes":[
  {"id":"card","type":"card","children":["head","pics","caption","chips","actions"]},
  {"id":"head","type":"text","style":"title","markdown":"Draft post"},
  {"id":"pics","type":"list","direction":"horizontal","children":["img0","img1"]},
  {"id":"img0","type":"image","payloadKey":"chat_web0","alt":"Slide one: the spring launch"},
  {"id":"img1","type":"image","payloadKey":"chat_web1","alt":"Slide two: the team"},
  {"id":"caption","type":"text","markdown":"Spring is here. **Meet** the new release."},
  {"id":"chips","type":"row","children":["ch_x","ch_li"]},
  {"id":"ch_x","type":"chip","label":"X","selected":true},
  {"id":"ch_li","type":"chip","label":"LinkedIn","selected":true},
  {"id":"actions","type":"row","children":["approve","edit","discard"]},
  {"id":"approve","type":"button","label":"Approve","style":"filled","action":{"id":"approve"}},
  {"id":"edit","type":"button","label":"Edit","style":"tonal","action":{"id":"edit"}},
  {"id":"discard","type":"button","label":"Discard","style":"destructive","action":{"id":"discard"}}
]}
```

Fallback: `"Draft post for X and LinkedIn, waiting for your approval"`.

An order summary: list items with a status badge at the end, the totals as facts, and the actions
in one row at the bottom, the primary first and a link out beside it.

```json
{"root":"card","nodes":[
  {"id":"card","type":"card","children":["head","o1","o2","sum","actions"]},
  {"id":"head","type":"text","style":"title","markdown":"Acme orders this week"},
  {"id":"o1","type":"listItem","title":"Order #1042","subtitle":"2 items · $42.00","caption":"Delivered Tuesday","trailing":"o1s","fallback":"Order #1042: delivered"},
  {"id":"o1s","type":"badge","label":"Delivered","tone":"success","fallback":"Delivered"},
  {"id":"o2","type":"listItem","title":"Order #1043","subtitle":"1 item · $18.50","caption":"Payment failed","trailing":"o2s","fallback":"Order #1043: payment failed"},
  {"id":"o2s","type":"badge","label":"Payment failed","tone":"error","fallback":"Payment failed"},
  {"id":"sum","type":"facts","items":[{"label":"Orders","value":"2"},{"label":"Total","value":"$60.50"},{"label":"Next delivery","value":"Friday"}],"fallback":"2 orders, $60.50 in all"},
  {"id":"actions","type":"row","children":["retry","track"]},
  {"id":"retry","type":"button","label":"Retry payment","style":"filled","action":{"id":"retry_1043"}},
  {"id":"track","type":"button","label":"View orders","style":"outlined","url":"https://acme.example/orders"}
]}
```

Fallback: `"Two Acme orders this week: #1042 delivered, #1043 payment failed"`.

## A bad card

```json
{"root":"c","nodes":[
  {"id":"c","type":"column","children":["t1","t2","img","inner","b1","b2","b3","b4"]},
  {"id":"t1","type":"text","style":"title","markdown":"POST READY!!!"},
  {"id":"t2","type":"text","style":"title","tone":"error","markdown":"Please review"},
  {"id":"img","type":"image","payloadKey":"chat_web0","alt":"image"},
  {"id":"inner","type":"card","tone":"primary","children":["inner2"]},
  {"id":"inner2","type":"card","children":["body"]},
  {"id":"body","type":"text","markdown":"![logo](https://example.com/logo.png) Here is the post text..."},
  {"id":"b1","type":"button","label":"Approve","style":"filled","action":{"id":"approve"}},
  {"id":"b2","type":"button","label":"Approve and schedule","style":"filled","action":{"id":"schedule"}},
  {"id":"b3","type":"button","label":"Edit"},
  {"id":"b4","type":"chip","label":"Discard"}
]}
```

What is wrong with it:

- The root is a `column` rather than a `card`, and two `title`s compete; the `error` tone on a title
  says something failed when nothing did. (A root `card`'s tone would not colour the bubble anyway;
  put a highlighted or error block in a nested `card`.)
- `alt: "image"` tells a screen-reader user nothing.
- A card in a card in a card for one paragraph. The remote image in the markdown never loads.
- Four buttons stacked one per line, two of them `filled`. "Edit" has no `action`, so it is
  disabled. "Discard" is a chip, which takes no taps.
- No `fallback` worth reading if the tree fails.

The same order summary as one markdown block ("**Order #1042** — 2 items — $42.00 — Delivered…")
with "Retry", "Open orders" and "Contact" as action buttons one per line is also bad: the reader
scans a wall of text, and "Open orders" makes the agent send back a link a `url` button opens at once.
