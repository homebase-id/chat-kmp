# Adding an Add-on App

This guide shows how to scaffold a new "add-on app" (a top-level feature reachable
from the bottom navigation bar) following the pattern established by **Vault** on the
`add-vault-feature-scaffold` branch. Use it as a recipe — each step cites the real
Vault file you can diff against.

Canonical reference: `git show add-vault-feature-scaffold:<path>` for any of the
files mentioned below.

## What is an add-on app?

A self-contained feature that:

1. Shows up as a **toggleable icon** in a phone's bottom navigation bar. Desktop and web show every available app in the side rail, whatever the switch.
2. Has an **onboarding screen** the first time the user taps it, with *Set it up* and
   *Dismiss* options.
3. When set up, it gets its drive's grant through an "Extend Permissions" dialog and **mounts the
   drive** as an optional drive, which adds it to the auth WebSocket's subscription.
4. Has a **Settings sub-page** with a switch to hide its icon and (optionally) a
   biometrics switch plus other app specific settings.
5. Optionally gates the main screen behind **device biometrics** on entry.

Everything the user toggles is persisted in the encrypted local key/value store — no
server round-trip for the UI flags themselves.

## Anatomy — file/folder layout

Assuming a new add-on called **Foo**:

```
homebase-common/src/
  commonMain/kotlin/id/homebase/core/foo/
    FooBiometricAuth.kt          # expect (only if biometric-gated)
    FooPreferences.kt            # iconVisible / biometricsEnabled flags (NO `activated`)
  androidMain/.../foo/FooBiometricAuth.android.kt
  appleMain/.../foo/FooBiometricAuth.apple.kt
  jvmMain/.../foo/FooBiometricAuth.jvm.kt   # returns Unavailable

homebase-core/src/commonMain/kotlin/id/homebase/core/ui/screens/foo/
  FooScreen.kt                   # coordinator: scaffold, pickers, dialogs
  FooContent.kt                  # list/grid body (loading, empty, populated states)
  FooViewModel.kt                # single VM: combines streams, dispatches actions
  FooUiState.kt                  # UiState + UiAction + UiEvent + FooError

  FooStream.kt                   # EventBus → incremental StateFlow (real-time data)
  FooService.kt                  # metadata CRUD via OutboxSync + OptimisticWriter
  FooUploaderService.kt          # upload/download/append orchestration (if file-backed)

  auth/
    FooBiometricGate.kt          # biometric session + privacy overlay (if gated)
  gallery/                       # (if media-heavy)
    FooGalleryScreen.kt          # scaffold + pager + top bar
    FooGalleryDetailSheet.kt     # editing sheet
    FooZoomableImage.kt          # pinch-zoom-pan composable
  components/
    FooLockedContent.kt          # lock screen (if biometric-gated)
    FooEmptyState.kt             # empty state prompt
    ...                          # feature-specific reusable composables
  model/
    FooEntry.kt                  # domain model + HomebaseFile mapper
    FooSection.kt                # grouping model (if applicable)
    FooFileContent.kt            # @Serializable JSON schemas for appData.content
  settings/
    FooSettingsScreen.kt
    FooSettingsViewModel.kt
    FooSettingsUiState.kt
  onboarding/
    FooOnboardingScreen.kt       # intro + Setup/Dismiss buttons
```

Class names are load-bearing: Koin's `viewModelOf(::FooViewModel)` binds by
constructor reference, so renaming the VM requires an `AppModule.kt` update.

---

## Mandatory vs Optional Drives

The sync engine distinguishes two categories of drives:

| Category | Constant / Source | Examples |
|---|---|---|
| **Mandatory** | `mandatorySyncDrives` in `AppConfig.kt` | Chat, Contacts |
| **Optional** | `DriveRegistry` (files on the Chat drive) | Feed, Vault, … |

**Mandatory drives** (`chatLabeledDrive`, `contactLabeledDrive`) are always mounted. They cannot
be removed and require no user action. These are the minimum set needed for the chat app to
function. (Profile data is loaded via the public `/pub/profile` HTTP endpoint, not via the
drive sync engine, so the profile drive is intentionally absent from the mandatory list.)

**Optional drives** are persisted as a **single singleton file** on the user's **Chat drive**:

- `fileType = RegistryDriveFileType` (4242)
- `uniqueId = REGISTRY_UNIQUE_ID` (a fixed well-known UUID — exactly one such file per identity)
- `appData.content = OdinSystemSerializer.serialize(List<LabeledDrive>)`

The Chat drive is mandatory and synced to the local SQLDelight index on every device, so
`DriveRegistry.loadDrives()` is a pure local read of one row by `(identityId, chatDrive,
REGISTRY_UNIQUE_ID)` — offline-safe, no HTTP. The sync pipeline decrypts `appData.content`
before storing (`ServerFile.decryptAppData`), so consumers read plaintext.

Writes are read-modify-write against the singleton file via
`DriveUploadProvider.uploadFile` (initial create, `versionTag=null`) or
`updateFileByUniqueId` (subsequent edits, `versionTag=X`). The file itself is never deleted;
"unmount" is just "remove this drive from the array and rewrite the file." Concurrent edits
from two devices land as `VersionTagMismatch`; the loser re-fetches and retries, merging its
delta into the winner's list (up to `MAX_CONFLICT_RETRIES`).

### Bootstrap on login

`AuthConnectionCoordinator.onAuthStateChanged(Authenticated)` calls
`DriveRegistry.bootstrap()` before opening the WebSocket. Bootstrap tries the local DB
first (cold boot of a returning user — free, offline-safe) and falls back to a single
`getFileHeaderByUid` HTTP call against the Chat drive if local is empty (fresh login,
or local DB wiped). The result is mounted into `DriveSyncManager` AND passed
explicitly to `connect()` and `start(initialBaseline=…)`, so the first WS connect
already subscribes to the full set and the observer's diff baseline matches.

Without bootstrap the fresh-login path would: connect WS with mandatory only → wait
for the first sync cycle to deliver the registry file → observer fires → debounced
WS reconnect with the full set. The targeted server fetch saves that round-trip.

### Cross-device propagation

A drive activated on Device A updates the registry file; the Chat-drive sync engine delivers
the updated file to Device B's local index; `DriveRegistry`'s `BatchReceived` observer matches
on `uniqueId == REGISTRY_UNIQUE_ID`, diffs the new list against the in-memory baseline, and
calls `AuthConnectionCoordinator.mountDrive(drive, persist = false)` for additions /
`unmountDrive(driveId, persist = false)` for removals. Both paths hot-update DriveSyncManager
and schedule a debounced WebSocket reconnect.

The same channel handles unmount: removing a drive on Device A shrinks the list and writes a
new revision; Device B's sync sees the updated file (it's still there, just with a smaller
list), the observer diffs out the removed alias, and unmounts locally.

### No default seed

There is no "first-startup seeds Feed" behaviour. A fresh install starts with mandatory drives
only. Feed (or any other add-on) appears on all devices only after the user explicitly
activates it once, somewhere.

### Activation is the drive lifecycle — use `OptionalDriveActivation`

**An app's drive is a mounted drive, and only `DriveSyncManager` syncs it.** An app never runs its
own `DriveSync` (its constructor is internal to `homebase-api`), and doesn't page the drive's files
from the server in place of the sync: its screens read the local index, which is what makes them
fast, and update from the drive's events. A big drive goes in `collectionTail` (`AppModule.kt`) so
it syncs after the small ones.

The one exception is Filesync: its drive can hold 200,000 files, and their headers must not flood
the local database, so it is never mounted and its browser lists folders over the network.

An optional add-on has no `activated` boolean of its own. **Activation == the drive is
mounted.** Reading and performing activation both go through one shared, injectable helper,
`id.homebase.core.sync.OptionalDriveActivation` (registered as a `single` in `AppModule.kt`):

```kotlin
class OptionalDriveActivation(driveSyncManager, authConnectionCoordinator) {
    // READ: drive is mounted right now (mandatory + already-registered drives read true;
    // a not-yet-activated optional drive reads false). Reflects the cross-device DriveRegistry.
    fun isActivated(drive: LabeledDrive): Boolean
    fun isActivatedFlow(drive: LabeledDrive): Flow<Boolean>   // reactive form for a ViewModel

    // WRITE: register (persist to DriveRegistry) + mount. Idempotent; only the user-enable
    // path calls it — pre-mounted/already-registered drives need no call.
    suspend fun activate(drive: LabeledDrive)
}
```

Two kinds of caller, and the helper serves both without conflating them:

- **Pre-mounted drives** — mandatory drives (Chat, Contacts) are always mounted, and an
  optional drive activated in a previous session is mounted at login by
  `AuthConnectionCoordinator`'s registry pre-mount loop. For these, activation is a pure
  read: `isActivated()` returns true, nothing to mount. **Feature code never re-mounts at
  login** — the pre-mount loop owns that.
- **Enable-on-demand drives** — an optional app the user has not activated yet calls
  `activate()` exactly **once**, when the user completes the *Extend Permissions* flow. From
  then on it is a pre-mounted drive on every subsequent start.

> Do NOT keep a device-local `activated` preference flag. It diverges across devices
> (activated on Device A, but Device B's local flag stays `false`), and a feature gating on
> it re-mounts at login and races the pre-mount loop — the exact bug `OptionalDriveActivation`
> exists to prevent. Vault, Moments, Location, and Stickers all derive activation from the
> drive; copy that, not a flag.

`activate()` is `AuthConnectionCoordinator.mountDrive(drive, persist = true)` under the hood —
it persists to `DriveRegistry`, hot-mounts in `DriveSyncManager`, and schedules a debounced
WebSocket reconnect (~500ms) so real-time push arrives without an app restart. The symmetric
`authConnectionCoordinator.unmountDrive(driveId)` handles user-initiated removal.

### Unmounting on 403 Forbidden

If `DriveSyncManager` receives a `BackendEvent.DriveResult.PermissionDenied` event (emitted by
`DriveSync` when the server returns 403), it calls `unmountDrive()` automatically. This clears the
sync indicator without touching `DriveRegistry`, and for an own drive opens the extend-permissions
dialog. When the user grants the access again, the grant check on the owner console's return mounts
it again; otherwise, and for a peer owner's drive, it is attempted again on the next startup
(session-only unmount, not a permanent removal).

---

## Step 1 — Preferences (runtime flags)

Reference: `homebase-common/src/commonMain/kotlin/id/homebase/core/vault/VaultPreferences.kt`.

A class of device-local UI flags backed by `DatabaseManager.keyValue`. **No `activated`
flag** — activation is the drive's mount state, read via `OptionalDriveActivation` (see
above). Preferences hold only what is genuinely device-local:

| Flag | Default | Set by |
| --- | --- | --- |
| `iconVisible` | `true` | Settings switch; also flipped to `false` when user dismisses onboarding |
| `biometricsEnabled` | `true` | Settings switch; gates `FooScreen` on entry |

Template (copy `VaultPreferences.kt`, rename, and give each key a **fresh UUID**):

```kotlin
class FooPreferences(private val databaseManager: DatabaseManager) {

    private val keyValue get() = databaseManager.keyValue

    private val _iconVisible = MutableStateFlow(readBoolean(ICON_VISIBLE_KEY, default = true))
    val iconVisible: StateFlow<Boolean> = _iconVisible.asStateFlow()

    private val _biometricsEnabled = MutableStateFlow(readBoolean(BIOMETRICS_KEY, default = true))
    val biometricsEnabled: StateFlow<Boolean> = _biometricsEnabled.asStateFlow()

    // setIconVisible / setBiometricsEnabled follow the same upsert-then-update shape.
    // There is NO setActivated — activation is the drive's mount state (OptionalDriveActivation).

    /**
     * Clear all in-memory state for a clean login. Called from
     * `onPostAuthenticated` in `AppModule.kt`. Re-reads boolean flags
     * from the DB (which returns defaults after a logout wipe) and
     * zeroes biometric session timestamps.
     */
    fun reset() {
        _iconVisible.value = readBoolean(ICON_VISIBLE_KEY, default = true)
        _biometricsEnabled.value = readBoolean(BIOMETRICS_KEY, default = true)
        // Clear any in-memory session state (biometric timestamps, flags, etc.)
    }

    private fun readBoolean(key: Uuid, default: Boolean): Boolean {
        val bytes: ByteArray = runCatching {
            keyValue.selectByKey(key) { _, data -> data }
        }.getOrNull() ?: return default
        return if (bytes.isEmpty()) default else bytes[0].toInt() != 0
    }

    private fun encode(value: Boolean): ByteArray = byteArrayOf(if (value) 1 else 0)

    companion object {
        // Bump the penultimate byte for each new add-on — see the ownership
        // table below for the next free 0a0Nxx slot. The `0a0N01` slot is the
        // retired ACTIVATED_KEY (activation now derives from the drive); leave it unused.
        val ICON_VISIBLE_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0N02")
        val BIOMETRICS_KEY:  Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0N03")
    }
}
```

**UUID namespacing.** These keys must be stable across releases, so never reuse an
existing range. Current owners:

| Range | Owner |
|---|---|
| `0000...0a01xx` | Vault |
| `0000...0a02xx` | Moments |
| `0000...0a03xx` | Location |
| `0000...0a04xx` | Contact Book (contact manager) |
| `0000...0a05xx` | `ServerIpStore` (network diagnostics) |
| `0000...0a06xx` | Event reminders |
| `0000...0a07xx` | Email |
| `0000...0a08xx` | Dice rolls, and `DeveloperPreferences.CONNECTION_REVIEW_KEY` (both use `0a0801`) |
| `0000...0a09xx` | `DeveloperPreferences` (profile card) |
| `0000...0a0axx` | Filesync |
| `0000...0a0bxx` | Profile card |
| `0000...0a0cxx` | Calls |
| `0000...0a0dxx` | Bottom-bar defaults migration |
| `0000...0a0exx` | Feed |
| `0000...0a0fxx` | **next free** — claim it here when you take it |

---

## Step 2 — Strings

Reference: `homebase-common/src/commonMain/composeResources/values/strings.xml`.

Add these keys under the prefix `foo_`:

```
foo_label
foo_onboarding_title   foo_onboarding_body_1   foo_onboarding_body_2
foo_onboarding_setup   foo_onboarding_dismiss
foo_permission_dialog_title   foo_permission_dialog_text
foo_permission_extend   foo_permission_cancel
foo_welcome
foo_settings_section   foo_settings_open
foo_settings_show_icon   foo_settings_biometrics
foo_biometric_prompt_title   foo_biometric_prompt_subtitle
```

Naming convention: `<feature>_<context>_<detail>`. Every user-facing string goes
through `stringResource()` — never hardcoded (CLAUDE.md).

---

## Step 3 — Routes

Reference: `homebase-common/src/commonMain/kotlin/id/homebase/core/ui/navigation/Routes.kt`.

Add three serializable objects to the `Route` sealed class:

```kotlin
@Serializable @SerialName("foo")            data object Foo : Route()
@Serializable @SerialName("foo-onboarding") data object FooOnboarding : Route()
@Serializable @SerialName("foo-settings")   data object FooSettings : Route()
```

---

## Step 4 — ViewModels + UiState

Reference: `VaultViewModel.kt`, `VaultUiState.kt`.

Two VMs. The onboarding VM mixes a `StateFlow<FooUiState>` (for the dialog-visible
flag) with a **`SharedFlow<FooUiEvent>`** (for one-time navigation signals):

```kotlin
class FooViewModel(
    private val fooPreferences: FooPreferences,
    private val optionalDriveActivation: OptionalDriveActivation,
) : ViewModel() {
    private val _uiState = MutableStateFlow(FooUiState())
    val uiState: StateFlow<FooUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<FooUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<FooUiEvent> = _events.asSharedFlow()

    // Activation derived from the mounted drive — the cross-device source of truth.
    // AppNavHost reads this to route the Foo icon to the feature vs. onboarding.
    val isActivated: StateFlow<Boolean> =
        optionalDriveActivation.isActivatedFlow(fooLabeledDrive)
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                optionalDriveActivation.isActivated(fooLabeledDrive),
            )

    fun onAction(action: FooUiAction) {
        when (action) {
            FooUiAction.SetupClicked ->
                _uiState.update { it.copy(showPermissionDialog = true) }

            FooUiAction.DismissOnboardingClicked -> viewModelScope.launch {
                fooPreferences.setIconVisible(false)
                _events.tryEmit(FooUiEvent.CloseOnboarding)
            }

            FooUiAction.PermissionExtendClicked -> viewModelScope.launch {
                // Register + mount the drive ONCE on first enable. isActivated flips true
                // when the mount lands in driveStatuses; no local `activated` flag to set.
                optionalDriveActivation.activate(fooLabeledDrive)
                _uiState.update { it.copy(showPermissionDialog = false) }
                _events.tryEmit(FooUiEvent.Activated)
            }

            FooUiAction.PermissionCancelClicked ->
                _uiState.update { it.copy(showPermissionDialog = false) }
        }
    }
}

data class FooUiState(val showPermissionDialog: Boolean = false)

sealed interface FooUiAction {
    data object SetupClicked : FooUiAction
    data object DismissOnboardingClicked : FooUiAction
    data object PermissionExtendClicked : FooUiAction
    data object PermissionCancelClicked : FooUiAction
}

sealed interface FooUiEvent {
    data object Activated : FooUiEvent
    data object CloseOnboarding : FooUiEvent
}
```

The **Settings VM** is simpler — one flat `FooSettingsUiState` mirroring the
preferences, kept in sync via two `viewModelScope.launch { prefs.xxx.collect { … } }`
blocks in `init`.

> `FooViewModel` takes `OptionalDriveActivation` (the shared add-on drive primitive)
> so the *Extend Permissions* click can register + mount the drive, and so `isActivated`
> can be derived from the drive's mount state. See Step 9b.

> **Rule (from CLAUDE.md):** one-time events go in `SharedFlow`, persistent state in
> `StateFlow`. Composables must use `collectAsStateWithLifecycle()`.

---

## Step 5 — Onboarding screen

Reference: `VaultOnboardingScreen.kt`.

Standard `Scaffold` + `TopAppBar` + centered `Column`: icon, title, two body
paragraphs, a `FilledTonalButton` (*Set it up*), a `TextButton` (*Dismiss*).

- **Dismiss** → `onAction(DismissOnboardingClicked)` — VM sets `iconVisible = false`
  and emits `CloseOnboarding`.
- **Set it up** → `onAction(SetupClicked)` — VM opens the permission `Dialog`.
- **Extend** inside the dialog → `onAction(PermissionExtendClicked)` — VM calls
  `optionalDriveActivation.activate(fooLabeledDrive)` (register + mount) and emits `Activated`.
- **Cancel** inside the dialog → `onAction(PermissionCancelClicked)` — closes dialog.

---

## Step 6 — Main feature screen (optional biometric gate)

Reference: `VaultScreen.kt`.

If your add-on is sensitive, gate entry behind biometrics:

```kotlin
@Composable
fun FooScreen(onNavigateBack: () -> Unit) {
    val fooPreferences = koinInject<FooPreferences>()
    val title = stringResource(MR.string.foo_biometric_prompt_title)
    val subtitle = stringResource(MR.string.foo_biometric_prompt_subtitle)

    var authorized by remember {
        mutableStateOf(
            !fooPreferences.biometricsEnabled.value || fooPreferences.isAuthSessionValid()
        )
    }
    var unlockAttempt by remember { mutableStateOf(0) }
    var isAuthenticating by remember { mutableStateOf(false) }

    LaunchedEffect(authorized, unlockAttempt) {
        if (authorized || isAuthenticating) return@LaunchedEffect
        isAuthenticating = true
        when (authenticateBiometric(title, subtitle)) {
            BiometricResult.Success, BiometricResult.Unavailable -> {
                fooPreferences.recordAuthSuccess()
                authorized = true
            }
            BiometricResult.Failure -> { /* stay on locked screen */ }
        }
        isAuthenticating = false
    }

    // When !authorized, show a locked screen with an "Unlock" button
    // that increments unlockAttempt to re-trigger biometrics.
    // When authorized, render the feature content.
}
```

The expect declaration in `homebase-common/commonMain/.../foo/FooBiometricAuth.kt`:

```kotlin
sealed interface BiometricResult {
    data object Success : BiometricResult
    data object Failure : BiometricResult
    data object Unavailable : BiometricResult
}

expect suspend fun authenticateBiometric(title: String, subtitle: String): BiometricResult
```

Actuals follow the Vault pattern:

- **Android** — `androidx.biometric.BiometricPrompt` from the `FragmentActivity`
  returned by `ActivityProvider.getActivity()`. Handles `BIOMETRIC_STRONG |
  BIOMETRIC_WEAK | DEVICE_CREDENTIAL`.
- **iOS (appleMain)** — `LAContext.evaluatePolicy(LAPolicyDeviceOwnerAuthentication, …)`
  on the main dispatcher.
- **JVM (desktop)** — returns `BiometricResult.Unavailable`; `FooScreen` treats
  Unavailable the same as Success so desktop users are not locked out.

If the add-on doesn't need biometrics, skip this step, skip the biometric actuals,
and drop the biometric Switch in Step 7.

---

## Step 6b — Data layer (three-service pattern)

Reference: `VaultStream.kt`, `VaultService.kt`, `VaultUploaderService.kt`,
`VaultViewModel.kt`. Chat equivalents: `ConversationStream`, `ConversationService`,
`ChatMessageSenderService`.

Any add-on backed by an encrypted drive should split its data layer into three
services. This pattern gives you real-time updates, optimistic UI, and testable
units with clear boundaries.

### The three services

| Service | Responsibility | Dependencies |
|---------|---------------|--------------|
| `FooStream` | Real-time data observation via EventBus; holds in-memory StateFlows; provides optimistic mutation methods | `DatabaseManager`, `CredentialsManager`, `EventBus`, `CoroutineScope` |
| `FooService` | Metadata CRUD (create/rename/delete/reorder items); enqueues to outbox with optimistic DB writes | `OutboxSync`, `OptimisticWriter` |
| `FooUploaderService` | File upload/download/append; encryption + thumbnails; depends on `FooService` for metadata updates that accompany payload changes | `OutboxSync`, `OptimisticWriter`, `PayloadBundleEncryptionService`, `FileOperationsProvider`, `DriveFileProvider`, `LocalAttachmentContextStore`, `FooService` |

### FooStream — real-time observation

Cold-loads all data from the local DB on init, then observes `EventBus` for
incremental updates. Exposes two `StateFlow`s that the ViewModel combines:

```kotlin
class FooStream(
    private val databaseManager: DatabaseManager,
    private val credentialsManager: CredentialsManager,
    private val eventBus: EventBus,
    private val scope: CoroutineScope,
) {
    private val driveId = fooLabeledDrive.drive.alias

    private val _items = MutableStateFlow<List<FooItem>>(emptyList())
    val items: StateFlow<List<FooItem>> = _items.asStateFlow()

    private val _isLoaded = MutableStateFlow(false)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    init {
        scope.launch { observeEvents() }
    }

    /**
     * Load data from the local DB. Called from `onPostAuthenticated` in
     * `AppModule.kt` — never from `init`, because the singleton survives
     * logout and `init` only runs once per app process.
     */
    fun start() {
        scope.launch { loadAll() }
    }

    /**
     * Clear all in-memory state so a subsequent [start] loads cleanly
     * for a different identity. Called from `onPostAuthenticated` before
     * [start]. Must clear: StateFlows, resurrection-prevention sets,
     * pending-operation tracking, and any other session-scoped state.
     */
    fun reset() {
        _items.value = emptyList()
        _isLoaded.value = false
        // Clear deletion-tracking sets, pending-delete maps, etc.
    }

    suspend fun loadAll() { /* QueryBatch from local DB → emit to StateFlows */ }

    private suspend fun observeEvents() {
        eventBus.events.collect { event ->
            when (event) {
                // Incremental: merge new/updated files into in-memory state.
                // BatchReceived is a DataEvent (WS push + OptimisticWriter).
                // DriveSync itself is silent — see DriveEvent.Stopped below.
                is BackendEvent.DataEvent.BatchReceived ->
                    if (event.driveId == driveId) processBatch(event.batchData)
                // Full reload at end of a DriveSync round, gated on totalCount > 0
                // (a no-op reconnect catch-up adds nothing to the local index).
                // Do NOT gate on result == Success: DriveSync writes each batch
                // before the next starts, so Stopped(Aborted, totalCount > 0)
                // still means real rows landed — and on PermissionDenied there
                // is no next round, so waiting for a Success would hide them.
                is BackendEvent.DriveEvent.Stopped ->
                    if (event.driveId == driveId && event.totalCount > 0) loadAll()
                // Full reload: outbox confirmed, DB has authoritative state
                is BackendEvent.OutboxEvent.ItemCompleted ->
                    if (event.driveId == driveId) loadAll()
                is BackendEvent.OutboxEvent.ItemFailed ->
                    if (event.driveId == driveId) loadAll()
                else -> {}
            }
        }
    }

    // Optimistic mutations — called by ViewModel after service enqueue succeeds
    fun insertOptimistic(item: FooItem) { _items.update { it + item } }
    fun updateOptimistic(item: FooItem) { /* replace by uniqueId */ }
    fun remove(uniqueId: Uuid) { _items.update { it.filter { i -> i.uniqueId != uniqueId } } }
}
```

**Key design decisions:**

- **Incremental on BatchReceived, full reload on outbox events.** Batch events
  carry the actual `HomebaseFile` objects so you can merge them in-memory. Outbox
  completion/failure events don't carry data — reload from DB to get confirmed state.
- **Stream owns no business logic.** It only holds data and provides mutation methods.
  The ViewModel decides *when* to call them.
- **CoroutineScope comes from Koin.** `ApiModule` registers a
  `single<CoroutineScope>` with `SupervisorJob() + Dispatchers.Default`. Use
  `singleOf(::FooStream)` — Koin auto-resolves the scope. Don't create a separate one.

### FooService — metadata CRUD

Handles all non-file mutations. No encryption, no file I/O.

```kotlin
class FooService(
    private val outboxSync: OutboxSync,
    private val optimisticWriter: OptimisticWriter,
) {
    suspend fun createItem(id: Uuid, content: FooContent, keyHeader: KeyHeader): Boolean {
        val metadata = buildMetadata(id, content)
        val enqueued = outboxSync.tryEnqueue(UploadFileRequest(...))
        if (enqueued) {
            optimisticWriter.writeNewFile(driveId, keyHeader, metadata, 0, FileSystemType.Standard)
        }
        return enqueued
    }

    suspend fun deleteItem(uniqueId: Uuid, fileId: Uuid): Boolean { /* DeleteLocalFilesByFileIdRequest */ }
    suspend fun updateMetadata(...): Boolean { /* UpdateFileByUniqueIdRequest */ }
}
```

### FooUploaderService — file operations

Only needed if your add-on handles file uploads (images, documents, etc.). Depends
on `FooService` for metadata updates that accompany payload changes (e.g., append
pages updates the file's metadata + adds new payloads in one request).

### ViewModel — combine streams into UI state

The ViewModel combines Stream flows via `combine().stateIn()`. It never holds
duplicate state — the Stream is the single source of truth for data.

```kotlin
class FooViewModel(
    private val fooStream: FooStream,
    private val fooService: FooService,
    private val fooUploaderService: FooUploaderService,
    // ... other deps
) : ViewModel() {

    private val _overlayState = MutableStateFlow<FooOverlay?>(null)

    val uiState: StateFlow<FooUiState> = combine(
        fooStream.items,
        fooStream.isLoaded,
        _overlayState,
    ) { items, isLoaded, overlay ->
        FooUiState(items = items, isLoading = !isLoaded, overlay = overlay)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FooUiState())

    fun onAction(action: FooUiAction) { /* dispatch to service layer */ }
}
```

### Two layers of optimistic updates

There are two independent mechanisms for making the UI feel instant:

| Layer | Where | Speed | Survives loadAll()? |
|-------|-------|-------|---------------------|
| **OptimisticWriter** (Layer 1) | Writes to local SQLite DB | Visible on next `loadAll()` (outbox completion) | Yes — it IS the DB |
| **Stream mutations** (Layer 2) | Updates in-memory StateFlow | Instant — UI recomposes immediately | No — `loadAll()` overwrites with DB state |

**Layer 1** happens automatically inside `FooService.enqueueFileContentUpdate()`.
**Layer 2** must be explicitly triggered by the ViewModel after a successful enqueue.

Use both layers for operations where the user expects instant feedback:

```kotlin
// In ViewModel — after service enqueue succeeds, update the stream
private fun handleRename(item: FooItem, newName: String) {
    viewModelScope.launch {
        val success = fooService.rename(item, newName)
        if (success) {
            fooStream.updateOptimistic(item.copy(name = newName))
        } else {
            _events.tryEmit(FooUiEvent.Error(FooError.RenameFailed))
        }
    }
}
```

For operations with placeholder data (e.g., appending pages where the real
payload descriptors aren't available yet), insert placeholders into the Stream
and revert on failure:

```kotlin
private fun handleAppend(item: FooItem, newFiles: List<PlatformFile>) {
    viewModelScope.launch {
        // Optimistic: add placeholders so count updates immediately
        val placeholders = buildPlaceholders(item, newFiles)
        val optimistic = item.copy(pages = item.pages + placeholders)
        fooStream.updateOptimistic(optimistic)

        val success = fooUploaderService.append(item, newFiles)
        if (!success) {
            fooStream.updateOptimistic(item) // revert
            _events.tryEmit(FooUiEvent.Error(FooError.AppendFailed))
        }
        // On success: outbox completion fires loadAll(), replacing placeholders
        // with real data from the DB
    }
}
```

### Model files

Define your domain models in a `model/` sub-package. Each model has:
- An `@Immutable data class` with UI-relevant fields
- A `HomebaseFile.toFooItem()` extension mapper
- A `@Serializable` content class matching your `appData.content` JSON schema

```kotlin
// model/FooEntry.kt
@Immutable
data class FooEntry(
    val fileId: Uuid,
    val uniqueId: Uuid,
    val name: String,
    // ... fields the UI needs
)

fun HomebaseFile.toFooEntry(): FooEntry? {
    val content = /* deserialize appData.content */ ?: return null
    // Check isPendingSendTag for upload status detection
    return FooEntry(...)
}

// model/FooFileContent.kt
@Serializable
data class FooFileContent(val name: String, val label: String? = null)
const val FOO_FILE_TYPE = 5574  // reserve with the team
```

### DI registration

```kotlin
// AppModule.kt
singleOf(::FooStream)           // CoroutineScope auto-resolved from ApiModule
singleOf(::FooService)
singleOf(::FooUploaderService)  // only if file-backed

viewModel {
    FooViewModel(
        fooStream = get(),
        fooService = get(),
        fooUploaderService = get(),
        // ... other deps
    )
}
```

### File size guidelines

Aim for **under 300 lines per file**. When a file grows past that, look for
extraction opportunities:

- Screen coordinator > 400 lines → extract `FooContent.kt` (list body),
  `auth/FooBiometricGate.kt` (biometric logic)
- Gallery overlay > 300 lines → split into `gallery/FooGalleryScreen.kt` (scaffold),
  `gallery/FooGalleryDetailSheet.kt` (editing), `gallery/FooZoomableImage.kt` (gestures)
- Dialogs, bottom sheets, FABs → `components/` sub-package

The ViewModel is the natural exception — it holds all action dispatch logic and
tends toward 400-500 lines. This is consistent with the chat module
(`ConversationListViewModel` is 3,478 lines).

---

## Step 7 — Settings entry + sub-page

Reference: `SettingsScreen.kt`, `VaultSettingsScreen.kt`, `VaultSettingsViewModel.kt`.

### In `SettingsScreen.kt`

`SettingsScreen` has a single **Apps** row; per-app rows live on `AppsSettingsScreen`
(`screens/settings/AppsSettingsScreen.kt`), which `Route.AppsSettings` opens. Add your
row there, with a `SettingsRow` and a tag in `AppsSettingsRowTags`, and a new
`onFooSettings` callback on `AppsSettingsActions`:

```kotlin
SettingsRow(
    modifier = Modifier.testTag("fooSettingsButton"),
    icon = Icons.Outlined.<FooIcon>,
    title = stringResource(MR.string.foo_settings_section),
    containerColor = rowColor,
    action = SettingsRowAction.Navigate(actions.onFooSettings),
)
```

On desktop and web the same screen is the root of the **Apps** category in
`SettingsPaneHost.kt`. Add an `AppsPage.Foo` entry (`SettingsPaneCategory.kt`), call
`onSelectAppsPage(AppsPage.Foo)` from the row, and render `FooSettingsScreen` in the
`page` branch. `SettingsPaneRequest.open(SettingsCategory.Apps, AppsPage.Foo)` then
deep-links to it. Update `AppsSettingsScreenTest` for the new row.

### `FooSettingsScreen`

Three rows:

| Row | Control | Action |
| --- | --- | --- |
| `foo_settings_open` | — (tap the row) | `onOpenFoo()` |
| `foo_settings_show_icon` | `Switch` bound to `uiState.iconVisible` | `SetIconVisible(it)` |
| `foo_settings_biometrics` | `Switch` bound to `uiState.biometricsEnabled` | `SetBiometricsEnabled(it)` |

`FooSettingsViewModel` simply forwards the switch actions to
`fooPreferences.setIconVisible` / `setBiometricsEnabled` and mirrors their
`StateFlow`s into its `UiState`.

The *Show Foo icon* switch is the one the user has to find if they previously
dismissed onboarding — but the Home screen shortcut (Step 7b) always remains
visible as a secondary entry point.

---

## Step 7b — Home screen shortcut

Reference: `HomeScreen.kt`, `AppNavHost.kt`.

The bottom-bar icon can be hidden by the user (via *Dismiss* / settings toggle),
so add a permanent shortcut on the launcher screen behind the **Apps** tab
(`Route.Home`, `HomeScreen.kt`; the tab is `TopLevelRoute.Apps`). This ensures the feature is
always discoverable regardless of the icon-visibility preference.

### In `HomeScreen.kt`

Add an `onNavigateToFoo: () -> Unit` parameter and render a tappable tile above
the log buttons:

```kotlin
Surface(
    onClick = onNavigateToFoo,
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    tonalElevation = 1.dp,
    modifier = Modifier.size(96.dp),
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.<FooIcon>,
            contentDescription = stringResource(MR.string.foo_label),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(40.dp),
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(MR.string.foo_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
```

### In `AppNavHost.kt`

Wire the callback in the `composable<Route.Home>` block:

```kotlin
HomeScreen(
    viewModel = koinViewModel(),
    onNavigateToFoo = openFoo,
    onNavigateToExamples = { navController.navigate(Route.Examples) },
)
```

---

## Step 8 — Bottom-bar integration (the dynamic part)

Reference: `AppNavHost.kt`.

### 8a — Extend the `TopLevelRoute` sealed class

```kotlin
sealed class TopLevelRoute(
    val route: Route, val label: String, val icon: ImageVector
) {
    data object Chat : TopLevelRoute(Route.ChatList, MR.string.nav_chats, BootstrapChat, BootstrapChatOutlined)
    data object Foo  : TopLevelRoute(Route.Foo, MR.string.foo_label, Icons.Filled.<FooIcon>, Icons.Outlined.<FooIcon>)
    data object Apps : TopLevelRoute(Route.Home, MR.string.nav_apps, HomebaseIcons.Apps, HomebaseIcons.AppsOutlined)
}
```

### 8b — Build the bar reactively from the visibility flag

```kotlin
val fooPreferences = koinInject<FooPreferences>()
val fooIconVisible by fooPreferences.iconVisible.collectAsStateWithLifecycle()
val fooViewModel: FooViewModel = koinViewModel()

val topLevelRoutes = remember(fooIconVisible, /* the other apps' flags */) {
    topLevelRoutesFor(fooVisible = fooIconVisible, everyApp = isDesktopOrWeb(), /* … */)
}
```

Add the app to `topLevelRoutesFor` (in `AppNavHost.kt`) at its `AppsPage` position, through `shown(...)`, so
desktop and web show it whatever the switch (`everyApp`), and to the narrow-window `bottomBarRoutes` filter.
`remember(fooIconVisible)` rebuilds the list whenever the Settings switch flips.

### 8c — `openFoo` helper that branches on activation

```kotlin
val openFoo: () -> Unit = {
    // Activation = drive mounted, read from the VM (NOT a preference). By tap time the
    // login pre-mount has populated driveStatuses, so this is reliable for a tap handler.
    if (fooViewModel.isActivated.value) {
        navController.navigate(Route.Foo) {
            popUpTo(Route.ChatList) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    } else {
        navController.navigate(Route.FooOnboarding)
    }
}
```

### 8d — Dispatch nav-bar clicks through `openFoo`

In the `NavigationBarItem.onClick` (and the matching `NavigationRailItem.onClick`
for wide-screen layouts):

```kotlin
onClick = {
    if (topLevelRoute is TopLevelRoute.Foo) openFoo()
    else navController.navigate(topLevelRoute.route) {
        popUpTo(Route.ChatList) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
```

### 8e — Register the three routes

Inside the existing `NavHost { … }`:

```kotlin
composable<Route.FooOnboarding> {
    if (isAuthenticated) {
        FooOnboardingScreen(
            viewModel = fooViewModel,
            onNavigateBack = { navController.popBackStack() },
        )
    }
}
composable<Route.Foo> {
    if (isAuthenticated) FooScreen(onNavigateBack = { navController.popBackStack() })
}
composable<Route.FooSettings> {
    if (isAuthenticated) {
        FooSettingsScreen(
            viewModel = koinViewModel(),
            onBackClick = { navController.popBackStack() },
            onOpenFoo = openFoo,
        )
    }
}
```

### 8f — Collect onboarding events and translate to navigation

```kotlin
LaunchedEffect(Unit) {
    fooViewModel.events.collect { event ->
        when (event) {
            FooUiEvent.Activated -> {
                navController.popBackStack(Route.FooOnboarding, inclusive = true)
                navController.navigate(Route.Foo) {
                    popUpTo(Route.ChatList) { saveState = true }
                    launchSingleTop = true
                }
            }
            FooUiEvent.CloseOnboarding -> navController.popBackStack()
        }
    }
}
```

### 8g — Keep the bottom bar visible on the feature screen even when hidden

`AppNavHost.kt` uses a static helper so the nav bar still shows when you're *on* the
Foo screen even though the user has hidden the icon. Extend it:

```kotlin
private fun NavDestination?.isTopLevelRoute(): Boolean =
    this?.hasRoute(Route.ChatList::class) == true ||
    this?.hasRoute(Route.Home::class) == true ||   // the Apps tab
    this?.hasRoute(Route.Foo::class) == true    // add your route here
```

### 8h — Settings screen callback

Wire the new callback you added in Step 7 inside the `composable<Route.AppsSettings>`
block, in the `AppsSettingsActions(...)`:

```kotlin
onFooSettings = { navController.navigate(Route.FooSettings) },
```

---

## Step 9 — Extend-permissions wiring

This is what the "Extend" button in the permission dialog actually does at runtime.

### 9a — `AppConfig.kt`

Declare the feature's `LabeledDrive` (get the alias/type UUIDs from the server team):

```kotlin
val fooLabeledDrive = LabeledDrive(
    drive = TargetDrive(
        alias = Uuid.parse("<server-provided-alias>"),
        type  = Uuid.parse("<server-provided-type>"),
    ),
    label = "Foo",
)
```

### 9b — Activation wiring (`FooViewModel.kt`)

When the user taps *Extend* in the permission dialog, call `optionalDriveActivation.activate(fooLabeledDrive)`
(register + mount). There is no local `activated` flag to set — `isActivated` flips true on
its own when the mount lands in `driveStatuses`:

```kotlin
FooUiAction.PermissionExtendClicked -> viewModelScope.launch {
    optionalDriveActivation.activate(fooLabeledDrive)
    _uiState.update { it.copy(showPermissionDialog = false) }
    _events.tryEmit(FooUiEvent.Activated)
}
```

Inject `OptionalDriveActivation` into `FooViewModel` and register it in `AppModule.kt`.

> **Activation is hot and idempotent.** `activate()` (→ `mountDrive()`) coalesces bursts into a
> single WS reconnect, and a redundant call when already mounted is a no-op (skips the
> reconnect) — so an already-activated/returning user pays nothing. For the symmetric removal
> path use `authConnectionCoordinator.unmountDrive(driveId)`.
>
> **Never re-mount at login.** A registered drive is auto-mounted by `AuthConnectionCoordinator`'s
> login pre-mount loop. If a ViewModel also mounts it at startup (e.g. gated on a local flag), it
> races that pre-mount and triggers a redundant WS reconnect → a second `syncAll` → the
> post-login "0 records" sync-screen regression. Only the user-enable path calls `activate()`.

---

## Step 10 — DI registration

Reference: `AppModule.kt`.

```kotlin
single { FooPreferences(get()) }

// OptionalDriveActivation is already registered (single) and wired to DriveRegistry +
// DriveSyncManager + AuthConnectionCoordinator — no per-add-on changes needed there.
// optionalDriveActivation.activate(fooLabeledDrive) at first-enable is the only registration step.

// ViewModels — inject OptionalDriveActivation (every add-on's onboarding needs it to
// activate the drive and to expose isActivated).
viewModelOf(::FooViewModel)       // constructor: FooPreferences, OptionalDriveActivation
viewModelOf(::FooSettingsViewModel)
```

### Logout/login cleanup — `onPostAuthenticated`

Koin singletons (`FooPreferences`, `FooStream`, `FooService`) live for the
entire app process. On logout the DB is wiped (`DROP TABLE`), but the
singleton's in-memory `StateFlow`s still hold the previous user's data. Without
an explicit reset, a second login shows stale data from the wrong identity.

Add cleanup to the existing `onPostAuthenticated` block in `AppModule.kt`:

```kotlin
onPostAuthenticated = {
    // ... existing ConversationStream / ContactService wiring ...

    get<FooPreferences>().reset()
    get<FooStream>().apply { reset(); start() }
}
```

`reset()` zeroes every `StateFlow` and clears session-scoped tracking sets
(deletion IDs, pending-operation maps). `start()` then reloads from the
now-fresh DB for the new identity. Order matters: **reset before start**.

---

## Step 11 — Platform dependencies (only if biometric-gated)

- `gradle/libs.versions.toml` — `androidx-biometric = "1.1.0"` is already present.
- `homebase-common/build.gradle.kts` — `implementation(libs.androidx.biometric)` is
  already in the `androidMain.dependencies` block.
- iOS uses `platform.LocalAuthentication.*` — no new Gradle dep.
- JVM/desktop needs nothing; the actual returns `Unavailable`.

If you skip biometrics, don't add `FooBiometricAuth*` files, drop Step 6's gate,
and omit the biometrics switch from Settings.

---

## PR checklist

Copy this into your PR description and tick off each wiring point:

**Shell (navigation, preferences, UI chrome):**

- [ ] `FooPreferences` with fresh stable UUIDs (new `0a0Nxx` namespace)
- [ ] Strings under `foo_*` prefix in `strings.xml`
- [ ] Three `Route.Foo*` entries in `Routes.kt`
- [ ] `FooOnboardingScreen`, `FooScreen`, `FooSettingsScreen`
- [ ] `FooViewModel` + `FooUiState` + `FooSettingsViewModel` + `FooSettingsUiState`
- [ ] `TopLevelRoute.Foo`, reactive `topLevelRoutes`, `openFoo()` helper in
      `AppNavHost`
- [ ] Three `composable<Route.Foo…>` entries + event-collecting `LaunchedEffect`
- [ ] `isTopLevelRoute()` updated to include `Route.Foo`
- [ ] Row on `AppsSettingsScreen` (tag in `AppsSettingsRowTags`, `AppsSettingsActions.onFooSettings`) wired in both `AppNavHost` and `SettingsPaneHost`, plus an `AppsPage.Foo` for the desktop/web pane
- [ ] Apps launcher (`HomeScreen`) shortcut tile wired via `onNavigateToFoo` (always visible)
- [ ] (Optional) `FooBiometricAuth` expect + three actuals
- [ ] (Optional) `auth/FooBiometricGate.kt` extracted from screen

**Data layer (three-service pattern):**

- [ ] `FooStream` — EventBus observation, incremental StateFlows, optimistic mutations
- [ ] `FooService` — metadata CRUD via `OutboxSync` + `OptimisticWriter`
- [ ] `FooUploaderService` — file operations (only if file-backed)
- [ ] `model/FooEntry.kt` — domain model + `HomebaseFile.toFooEntry()` mapper
- [ ] `model/FooFileContent.kt` — `@Serializable` content schemas + file type constants
- [ ] ViewModel uses `combine(stream.items, stream.isLoaded, ...).stateIn()`
- [ ] Optimistic Stream updates for user-visible mutations (create, rename, append)
- [ ] Optimistic revert on failure for placeholder-based operations (append pages)

**Drive + DI:**

- [ ] `fooLabeledDrive` constant in `AppConfig.kt` (do NOT add to
      `mandatorySyncDrives` — optional drives live in `DriveRegistry`)
- [ ] `AppModule`: `singleOf(::FooStream)`, `singleOf(::FooService)`,
      `singleOf(::FooUploaderService)`, `viewModel { FooViewModel(...) }`,
      `viewModelOf(::FooSettingsViewModel)`
- [ ] `onPostAuthenticated`: `FooPreferences.reset()` + `FooStream.reset(); start()`
      (clears stale in-memory state across logout/login)
- [ ] Drive sync: `optionalDriveActivation.activate()` called once on first-enable (never
      re-mounted at login); `isActivated` derived via `optionalDriveActivation.isActivatedFlow()`;
      `driveRegistry.hasDrive()` checked before creating defaults (prevents AES key mismatch on re-login)

**Quality:**

- [ ] `CLAUDE.md` UI checklist: Material 3 only, `stringResource`,
      `Icons.AutoMirrored.*` for directional icons, `collectAsStateWithLifecycle`,
      `start`/`end` padding, `contentDescription` on icons
- [ ] Pending files: `isPendingSendTag` checked in file-to-UI mapper; local file
      paths stored in `LocalAttachmentContextStore` for instant preview during upload
- [ ] Typed error events: sealed `FooError` class, resolved to `stringResource()`
      in the screen composable (never hardcoded strings)
- [ ] No file exceeds 300 lines (ViewModel is the natural exception at 400-500)

---

## Known gotchas

- **`ExtendPermissionDialog` auto-prompts unless gated.** If your onboarding
  flow uses the shared `ExtendPermissionDialog` / `ExtendPermissionViewModel`
  pair (rather than an inline dialog), `ExtendPermissionViewModel.init` runs
  `checkPermissions()` eagerly. As soon as `FooViewModel` is constructed —
  which `AppNavHost` does at the top of composition via `koinViewModel()` —
  the qualified permission VM checks the server, sees the new drive isn't
  granted, and flips its state to `ShowDialog`. The dialog then appears the
  moment the user lands on the onboarding screen, before they tap *Set it up*.
  Add a `setupInitiated: Boolean` to `FooUiState`, flip it to `true` only on
  the *Set it up* click (and call `recheckPermissions()` there), and gate
  both the dialog render and the `ON_RESUME` recheck observer behind it.
- **Cancelling the dialog must reset `setupInitiated`.** After the user taps
  Cancel, `ExtendPermissionViewModel` stays at `Dismissed` until the next
  recheck. If `setupInitiated` is still `true`, navigating back to onboarding
  fires the `ON_RESUME` observer → `recheckPermissions()` → `ShowDialog` again,
  re-prompting a user who already said no. In `FooViewModel.init`, observe
  `fooPermissionViewModel.uiState.filter { it is ExtendPermissionUiState.Dismissed }`
  and reset `setupInitiated` to `false`. This catches all three cancel paths:
  the dialog's Cancel button, tap-outside dismissal, and the owner-console
  `PermissionsExtensionCanceled` event. Also reset it on successful
  activation so the flag never lingers.
- **Activation briefly drops the WebSocket.** `optionalDriveActivation.activate()` (→
  `mountDrive()`) debounces by ~500ms and then close+reopens the WS so the new drive joins the
  subscription. The user sees the online indicator blink. Coalescing means two rapid
  activations produce one reconnect, not two, but expect *some* reconnect on first enable.
  A redundant `activate()` on an already-mounted drive is a no-op and causes **no** reconnect.
- **403 unmount is session-only.** If the server returns 403 for a drive, `DriveSyncManager`
  unmounts it automatically, clearing the sync indicator. The drive will be attempted again
  on the next startup. This path deliberately does NOT trigger a WS refresh — reconnecting
  would just re-subscribe and be rejected again. It also does NOT mutate the registry file
  on the Chat drive — propagating a permission-denied condition as a cross-device
  registry deletion would affect the user's other devices incorrectly. To permanently remove
  a drive from the registry (for the whole identity), call
  `authConnectionCoordinator.unmountDrive(driveId)` from a settings action.
- **Cross-device propagation latency.** A change on Device A is visible to Device B only
  after B's next Chat-drive sync cycle pulls the updated registry file. Expect a few seconds
  (or an app re-open) for an activation/deactivation to reflect on other devices. First-boot
  on a new device is similar: optional drives appear after the Chat drive has synced once.
- **Offline writes throw.** `DriveRegistry.addDrive` / `removeDrive` go directly through the
  HTTP upload path, not the outbox. An offline activation surfaces a failure to the caller
  and the user must retry when online. Outbox integration is a planned follow-up.
- **Placeholder drive UUIDs.** Vault currently ships with a stub `f47ac10b-…`.
  Get real alias/type UUIDs from the server team before enabling the drive in
  production — otherwise the WebSocket will subscribe to a non-existent drive.
- **Dismiss is sticky.** Dismissing onboarding only hides the phone's icon
  (`iconVisible = false`) — it never activates the drive. The user must re-enable
  the icon via Settings → Apps → *Show Foo in the navigation bar* to see the onboarding
  flow again. On desktop and web the app stays in the side rail.
- **Koin binds by class name.** `viewModelOf(::FooViewModel)` breaks silently if
  you rename the VM without updating `AppModule.kt`.
- **Fresh UUID namespace per add-on.** Reusing Vault's `0a01xx` range will corrupt
  user preferences across both features.
- **Drive data won't sync without `activate()`.** The add-on drive is NOT in
  `mandatorySyncDrives`. If `optionalDriveActivation.activate(fooLabeledDrive)` is never
  called on first enable, uploads work (outbox pushes directly to the server) but the drive
  is never registered, so it isn't pulled down — and on reinstall or logout+login the data
  disappears from the UI because the registry pre-mount loop has nothing to mount. The fix:
  call `activate()` once on first enable; `DriveRegistry.addDrive()` is idempotent so a repeat
  is safe.
- **Activation is the drive, not a flag — and `isActivated` derives from it.** Because there
  is no device-local `activated` preference, activation can't diverge across devices: a drive
  activated on Device A is in the cross-device `DriveRegistry`, so Device B's login pre-mount
  mounts it and `isActivated` reads true there too — no per-device re-activation. The one place
  to still consult the registry directly is **before creating default content** (sections,
  folders, etc.): re-creating defaults with new AES keys on a drive that already exists makes
  the server reject with "AES key must match." Gate default-creation on
  `driveRegistry.hasDrive(fooDriveId)` (or, like Vault, an `isVaultRegistered()` check) — only
  seed defaults when the drive is genuinely new; otherwise let sync pull the existing data.
- **Optimistic writes make files visible before payloads upload.**
  `OptimisticWriter.writeNewFile()` inserts file metadata into the local DB and emits
  `BatchReceived`. The UI sees the file immediately, but the payload bytes are still
  in the outbox queue. If the UI tries to load the image from the server, it fails.
  Fix: check `isPendingSendTag` in your file-to-UI mapper — files with that tag are
  still uploading. Use `LocalAttachmentContextStore` (keyed by `uniqueId` +
  `payloadKey`) to store the local file path at send time, and render the local file
  via `AsyncImage` in your card/list composable. This matches the chat pattern in
  `MediaItem.kt`.
- **Koin singletons survive logout — you MUST add `reset()`.** The DB is wiped on
  logout (`DROP TABLE`), but `FooStream`, `FooPreferences`, and `FooService` are Koin
  singletons whose `StateFlow`s and tracking sets persist for the lifetime of the app
  process. Without an explicit `reset()` call in `onPostAuthenticated`, logging in as a
  different user shows the previous user's data — a **user data isolation bug**. Every
  singleton that holds user-scoped in-memory state needs a `reset()` method wired into
  `onPostAuthenticated`. This includes resurrection-prevention sets (`deletedIds`),
  pending-operation maps, biometric session timestamps, and any `started` flags that
  gate idempotent `start()` calls.
- **Biometric cancel should show a locked screen, not navigate away.** Calling
  `onNavigateBack()` on `BiometricResult.Failure` silently ejects the user with no
  retry option. Instead, show a locked state UI (lock icon + "Unlock" button) and
  let the user re-trigger biometrics. Guard against rapid taps with an
  `isAuthenticating` flag.
