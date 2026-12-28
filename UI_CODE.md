# UI code

How UI code is written here. How a screen looks is [`UI_DESIGN.md`](UI_DESIGN.md), how it behaves is
[`UI_BEHAVIORS.md`](UI_BEHAVIORS.md), and which component to use for a value is [`SPECIAL_FIELDS.md`](SPECIAL_FIELDS.md).

## Checklist

All UI code must follow **Material 3** guidelines and the **kmp-compose-multiplatform** skill. Before
writing or modifying any screen/composable, verify:

- Use `Icons.AutoMirrored.*` for directional icons (back arrows, forward) — never `Icons.Default.ChevronLeft`
- Use `collectAsStateWithLifecycle()` — never `collectAsState()` for ViewModel StateFlows
- All user-facing strings must use `stringResource()` from compose resources — never hardcode text.
  This includes overflow chips and badges (e.g. `"+$n"`, `"$count items"`) — `homebase-common`'s
  `ArchitectureTest.kt` runs Konsist against every Composable on JVM CI and fails the build if it
  sees a `Text("…")` / `Text(text = "…")` literal, regardless of `$` interpolation. Build the
  string outside the composable (e.g. `stringResource(MR.string.foo_more, n)`) or pass a variable
  in. The pre-existing `moments_detail_shared_with_more` (`+%1$d`) is the canonical resource for
  the "+N" overflow case if you need another.
- Use `start`/`end` padding, not `left`/`right` (RTL support)
- Use Material 3 color roles from `MaterialTheme.colorScheme` — never hardcode colors (one exception:
  white over a photo or video, [`UI_DESIGN.md`](UI_DESIGN.md))
- Use Material 3 typography from `MaterialTheme.typography` — never hardcode text styles
- Provide `contentDescription` on all meaningful icons/images for accessibility
- UiState should be a flat `data class` with `_uiState.update { }` pattern
- One-time events (navigation, snackbar) should use separate `SharedFlow`, not stored in UiState

## Compose & Flow gotchas

- **Don't write `snapshotFlow { ... }.distinctUntilChanged()`** — `snapshotFlow` already
  dedups internally with structural equality (`!=`) before emitting, so the trailing
  `.distinctUntilChanged()` runs the *same* comparison a second time. For scalar samples
  it's just waste; for samples like `Pair<Int, List<...>>` the doubled O(n) `List.equals`
  on every snapshot commit can stall the Compose UI dispatcher (Main) for seconds during
  bursty mutations like `LazyListState.scrollToItem`. If you genuinely need a different equality (e.g.
  comparing only one field of a heavy value), shape the snapshotFlow block to *return*
  that key — don't bolt distinctUntilChanged on top.

- **Don't use `LazyListState.firstVisibleItemIndex` as an array index without
  clamping.** Compose's idiom for "land at the bottom on first frame, no flash" is
  `LazyListState(firstVisibleItemIndex = Int.MAX_VALUE)` — LazyColumn clamps the
  sentinel during its first measure pass, but anything reading the field *before*
  that measure runs (a `snapshotFlow {}` body, a `derivedStateOf`, a save-scroll
  effect on the same frame the state was created) gets `Int.MAX_VALUE` back. Using
  that as `for (i in firstVisibleIndex downTo 0)` walks ~2.1B iterations and
  freezes the UI dispatcher for seconds. Use the
  `LazyListState.boundedFirstVisibleItemIndex(itemsSize: Int)` extension in
  `id.homebase.core.util.ScrollPosition.kt` — it returns `null` for an empty list
  and a clamped index otherwise.

- **A list whose new rows land on top calls `StayAtTop(listState, firstRow)`** (`ScrollPosition.kt`).
  A lazy list with keys holds on to its first row, so a new one stays hidden above the edge. `firstRow`
  is whatever the list draws first, a header or a chip above the rows included. Call it where the state
  is owned or passed in, outside the list's content. Not for a list opened at a given row, which has to
  stay in view.

- **Don't put `.focusable()` on a pager page or anything inside one** — gaining focus
  scrolls the pager to that page and cuts off a fling under way. Use `.focusTarget()`.

## Strings & Unicode

User-entered text (messages, descriptions, names, link previews) can contain emoji and other
non-BMP characters that Kotlin `String` stores as UTF-16 surrogate pairs. Chopping such a
string with `take(n)`, `substring(0, n)`, `dropLast`, `subSequence`, etc. can split a
surrogate pair in half and produce a lone surrogate that breaks rendering and downstream
serialization.

- To truncate user content to a length budget, use `String.truncateToCodePoints(n)` from
  `id.homebase.api.util.StringExtensions` — it advances past surrogate pairs.
- To cut text a user reads (a preview, a caption, a title or a file name), use `String.truncateToGraphemes(n)` from the
  same package: it counts characters as a reader does, and never ends inside an emoji with a skin tone, a family, a flag,
  a keycap or a letter with its accents, which `truncateToCodePoints` cuts in half.
- For avatar initials from a display name, use `String.initials()` from
  `id.homebase.core.util.StringExtensions` — it splits on whitespace and returns
  first-of-first + first-of-last uppercased. Do not write `name.take(2).uppercase()`.
- `take`/`substring` remain correct for known-ASCII content: URLs, hex/base64, UUIDs,
  device tokens, byte arrays.

### `strings.xml` apostrophes

Do **not** escape apostrophes as `\'` in `composeResources/values/strings.xml`. Compose
Resources is not Android aapt — a plain `'` is correct and is the existing convention
(e.g. `Couldn't save the contact.`). Write `won't`, `doesn't`, `you're`, not `won\'t`.
