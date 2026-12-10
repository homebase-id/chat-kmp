package id.homebase.core.ui.screens.filesync

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.util.truncateToCodePoints
import id.homebase.chat.fileshare.FileShareDescriptor
import id.homebase.api.generateUuidString
import id.homebase.api.youauth.PermissionCheckResult
import id.homebase.api.youauth.PermissionExtensionConfig
import id.homebase.api.youauth.PermissionExtensionManager
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.core.config.filesyncAppRegistration
import id.homebase.core.config.filesyncSharingPermissions
import id.homebase.core.config.returnUrl
import id.homebase.core.privatedrive.PrivateDriveOptIn
import io.ktor.client.HttpClient
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What turning sharing on asks of the server. */
internal interface FilesyncSharingSteps {
    suspend fun restore(): Boolean

    /** The page that signs this device in to Filesync; [onDone] hears whether it did. */
    suspend fun signInUrl(onDone: suspend (Boolean) -> Unit): String

    /** Null when it can't be read. */
    suspend fun permission(): FilesyncSharingPermission?
}

/**
 * [ownerPage] builds the owner's page granting Filesync what sharing still needs; null once it needs nothing. Built
 * when it's opened: its return address is live only then.
 */
class FilesyncSharingPermission(val ownerPage: (() -> String)?)

/** Turning sharing on: the sign-in again that brings Filesync's own token ([FilesyncSession]), and the permission its registration may lack. */
class FilesyncSharingSetup(
    private val optIn: PrivateDriveOptIn,
    private val flow: YouAuthFlowManager,
    private val httpClient: HttpClient,
    private val appCredentials: CredentialsManager,
) : FilesyncSharingSteps {
    private var waiting: Job? = null

    private suspend fun identity(): OdinId? = appCredentials.getActiveCredentials()?.domain

    override suspend fun restore(): Boolean = FilesyncSession.session.ready()

    // The sign-in again brings Filesync's token with every other app's; only the latest press waits for its end.
    override suspend fun signInUrl(onDone: suspend (Boolean) -> Unit): String {
        waiting?.cancel()
        val signInId = generateUuidString()
        // On the caller's scope: a screen left behind takes its wait with it.
        val waiter = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
            val finished = flow.signInAgainResults.first { it.signInId == signInId }.signedIn
            onDone(finished && FilesyncSession.session.signedIn)
        }
        waiting = waiter
        return try {
            checkNotNull(optIn.signInAgainUrl(signInId)) { "signed out" }
        } catch (e: Throwable) {
            waiter.cancel()
            throw e
        }
    }

    override suspend fun permission(): FilesyncSharingPermission? = when (val result = check()) {
        PermissionCheckResult.AllGranted -> FilesyncSharingPermission(ownerPage = null)
        is PermissionCheckResult.Missing -> FilesyncSharingPermission(result.details.buildExtendPermissionUrl)
        PermissionCheckResult.Unknown -> null
    }

    private suspend fun check(): PermissionCheckResult {
        val identity = checkNotNull(identity()) { "signed out" }
        val config = PermissionExtensionConfig(
            appId = filesyncAppRegistration.appId,
            appName = filesyncAppRegistration.name,
            // The recipients circle can grant on the drive only what Filesync holds there.
            drives = filesyncAppRegistration.drives,
            permissions = filesyncSharingPermissions,
            returnUrl = ::returnUrl,
            requester = REQUESTER,
        )
        return PermissionExtensionManager(SecurityContextProvider(httpClient, FilesyncSession.session.credentials), identity.domainName).getMissingPermissions(config)
    }

    companion object {
        // Not the install check's "filesync": its answer would reach that check too.
        const val REQUESTER = "filesync-sharing"
    }
}

/** A screen's sharing: turning it on, sharing with a person, who a file is shared with, and what others share. */
internal class FilesyncSharingController(
    private val scope: CoroutineScope,
    private val sharing: FilesyncSharing,
    private val setup: FilesyncSharingSteps,
    private val handles: () -> Map<Uuid, FilesyncHandle>,
    private val listFolders: suspend (List<Uuid>) -> FilesyncNodes,
    /** Tells the people a share reaches about it; the ones it couldn't. */
    private val tell: suspend (List<OdinId>, FileShareDescriptor) -> List<OdinId>,
    /** Outlives the screen: for work that mustn't end half done when Drive is left. */
    private val writeScope: CoroutineScope,
    private val state: () -> FilesyncSharingState,
    private val update: ((FilesyncSharingState) -> FilesyncSharingState) -> Unit,
    private val send: suspend (FilesyncUiEvent) -> Unit,
) {
    private var awaitingOwner = false
    private var awaitingSignIn = false
    private var pageFollowsPress = false
    private var sentOwnerPage: (() -> String)? = null
    // A page that didn't open, kept until it answers: the next press opens it itself.
    private var blockedSignIn: String? = null
    private var blockedOwnerPage: (() -> String)? = null
    private var sharedWithJob: Job? = null
    private var offeredJob: Job? = null
    private var sharedFilesJob: Job? = null
    private val sharedHandles = mutableMapOf<Uuid, FilesyncHandle>()
    private var sharedNodes = emptyList<FilesyncNode>()
    private var shownFolder: Uuid? = null
    private var sharedInJob: Job? = null
    private var sharersJob: Job? = null
    private var recipientsJob: Job? = null
    private var recipientFilesJob: Job? = null
    private val recipientHandles = mutableMapOf<Uuid, FilesyncHandle>()
    private var pendingMove: (suspend () -> Unit)? = null
    // In the order asked: a quick on-then-off must reach the marker in that order.
    private val syncWrites = Mutex()
    private var syncAsked = 0

    fun start() {
        scope.launch {
            if (guarded { setup.restore() } == true) {
                update { it.copy(on = true) }
                // A sheet opened while this ran is waiting for its options too.
                reloadShown()
            }
        }
        loadSharers()
    }

    /** Asks whom to share [nodes]' files with, turning sharing on first when it's off. */
    fun ask(nodes: List<FilesyncNode>) {
        val live = nodes.filter { it.removedMs == null }.takeIf { it.isNotEmpty() } ?: return
        update { it.copy(shareWith = live, offered = null, offerFailed = false, pageFailed = false) }
        if (state().on) loadOffered()
    }

    fun dismiss() {
        offeredJob?.cancel()
        forgetBlockedOwnerPage()
        update { it.copy(shareWith = null) }
    }

    // Never opened, it has no answer to wait for.
    private fun forgetBlockedOwnerPage() {
        if (blockedOwnerPage == null) return
        blockedOwnerPage = null
        awaitingOwner = false
    }

    /**
     * The page for the screen to open inside this press, when it's known already: after a request, a browser may
     * refuse to open one. Otherwise null, and the page arrives as an event.
     */
    fun turnOn(): FilesyncSharingPage? {
        // Pressable again while the browser is out: a sign-in or owner's page left unfinished sends nothing back.
        if (state().turningOn && !awaitingOwner && !awaitingSignIn) return null
        update { it.copy(turningOn = true, pageFailed = false) }
        pageFollowsPress = true
        // Signed in or out meanwhile, the kept page is the wrong one: the press works out the right one.
        if (FilesyncSession.session.signedIn) blockedSignIn = null else forgetBlockedOwnerPage()
        // Handed out once: a page that opened is no longer one that didn't.
        blockedSignIn?.let { url ->
            blockedSignIn = null
            awaitingSignIn = true
            return FilesyncSharingPage(FilesyncSharingPage.Kind.SignIn, url)
        }
        blockedOwnerPage?.let { build ->
            blockedOwnerPage = null
            awaitingOwner = true
            return FilesyncSharingPage(FilesyncSharingPage.Kind.Permission, build())
        }
        scope.launch {
            if (FilesyncSession.session.signedIn) {
                finishTurningOn()
                return@launch
            }
            val url = guarded(onFailure = { failed(FilesyncError.SharingFailed, it) }) {
                setup.signInUrl { ok ->
                    awaitingSignIn = false
                    // Its answer is spent: a blocked one isn't opened again.
                    blockedSignIn = null
                    // The owner's page follows this answer, not a press.
                    pageFollowsPress = false
                    if (ok) finishTurningOn() else failed(FilesyncError.SharingFailed)
                }
            } ?: return@launch
            awaitingSignIn = true
            send(FilesyncUiEvent.OpenSharingPage(FilesyncSharingPage(FilesyncSharingPage.Kind.SignIn, url)))
        }
        return null
    }

    /** [page] didn't open: it stops spinning, and the next press opens it. */
    fun pageBlocked(page: FilesyncSharingPage) {
        when (page.kind) {
            FilesyncSharingPage.Kind.SignIn -> {
                if (!awaitingSignIn) return
                awaitingSignIn = false
                blockedSignIn = page.url
            }
            // Still awaited: the owner may grant it on a page opened another way.
            FilesyncSharingPage.Kind.Permission -> {
                if (!awaitingOwner) return
                blockedOwnerPage = sentOwnerPage
            }
        }
        update { it.copy(turningOn = false, pageFailed = pageFollowsPress) }
    }

    /** Reads again what sharing shows, once a missing permission is granted: a read refused for want of it failed. */
    fun retry() {
        loadSharers()
        if (state().on) reloadShown()
    }

    private fun reloadShown() {
        if (state().shareWith != null) loadOffered()
        loadRecipients()
        loadSharedIn()
        state().sharedWith?.nodeId?.let { loadSharedWith(it) }
    }

    /**
     * Back in the app while the owner's page is out: granted already (its answer lost), it turns on; otherwise it stops
     * spinning, and a late answer still carries on.
     */
    fun resumed() {
        if (!awaitingOwner) return
        scope.launch {
            if (lacksPermission() == false) ownerAnswered(canceled = false)
            else if (awaitingOwner) update { it.copy(turningOn = false) }
        }
    }

    /** The owner's page answered: once granted it turns on; if not, the user turns it on again. */
    fun ownerAnswered(canceled: Boolean) {
        if (!awaitingOwner) return
        awaitingOwner = false
        blockedOwnerPage = null
        update { it.copy(turningOn = !canceled, pageFailed = false) }
        if (!canceled) scope.launch { finishTurningOn(openOwnerPage = false) }
    }

    fun share(audience: FilesyncAudience, access: FilesyncAccess, expiry: FilesyncExpiry, note: String) {
        // Their stop under way would end this share too.
        if (state().stoppingAll == audience.id) return
        share(access, expiry, note) { audience }
    }

    fun shareWithNewGroup(name: String, members: List<OdinId>, access: FilesyncAccess, expiry: FilesyncExpiry, note: String) =
        share(access, expiry, note) { sharing.createGroup(name, members) }

    private fun share(access: FilesyncAccess, expiry: FilesyncExpiry, note: String, audience: suspend () -> FilesyncAudience) {
        val files = state().shareWith ?: return
        update { it.copy(sending = true) }
        scope.launch {
            val expiresAt = expiry.expiresAt(Clock.System.now().toEpochMilliseconds())
            val shared = attempt("sharing ${files.size} nodes") {
                val tree = treeOf(files, handles(), listFolders)
                val to = audience()
                val made = sharing.share(tree.handles.values.toList(), to, access, expiresAt)
                Triple(to, made, describe(files, tree.nodes.values, made.circleId, to, access, expiresAt, note))
            }
            update { if (shared != null) it.copy(sending = false, shareWith = null) else it.copy(sending = false) }
            val (to, made, description) = shared ?: return@launch
            send(if (made.waiting.isEmpty()) FilesyncUiEvent.Notice(FilesyncNotice.Shared) else FilesyncUiEvent.Waiting(made.waiting))
            tell(to.members, description).takeIf { it.isNotEmpty() }?.let { send(FilesyncUiEvent.NotTold(it)) }
            loadRecipients()
            loadSharedIn()
            state().sharedWith?.nodeId?.takeIf { id -> files.any { it.nodeId == id } }?.let { loadSharedWith(it) }
        }
    }

    /**
     * Moves [nodes] into [into] with [move], which says which of them moved, and shares those like their new folder;
     * asks first when someone would lose access. Nothing moves when their sharing can't be read.
     */
    fun move(nodes: List<FilesyncNode>, into: Uuid, move: suspend () -> List<Uuid>) {
        scope.launch {
            val going = nodes.filter { it.parentId != into && it.removedMs == null }
            val plan = if (going.isEmpty()) FilesyncMoveSharing.None else attempt("reading the sharing of ${going.size} nodes moving to $into", FilesyncError.MoveCheckFailed) {
                sharing.planMove(going, into) { node -> withDescendants(listOf(node)) }
            } ?: return@launch
            val go: suspend () -> Unit = {
                val moved = move()
                if (moved.isNotEmpty() && plan !== FilesyncMoveSharing.None) {
                    attempt("sharing ${moved.size} moved nodes like $into", FilesyncError.MoveSharingFailed) { sharing.applyMove(plan, moved) }?.let {
                        loadSharedIn()
                        loadRecipients()
                    }
                }
            }
            if (plan.losingAccess.isEmpty()) {
                go()
            } else {
                pendingMove = go
                update { it.copy(losingAccess = plan.losingAccess) }
            }
        }
    }

    fun confirmLosingAccess() {
        val go = pendingMove ?: return
        pendingMove = null
        update { it.copy(losingAccess = null) }
        scope.launch { go() }
    }

    fun dismissLosingAccess() {
        pendingMove = null
        update { it.copy(losingAccess = null) }
    }

    fun showSharedWith(nodeId: Uuid) {
        // Loaded already; one that failed is asked for again.
        if (state().sharedWith?.takeIf { it.nodeId == nodeId }?.recipients != null) return
        update { it.copy(sharedWith = FilesyncSharedWith(nodeId)) }
        if (state().on) loadSharedWith(nodeId)
    }

    fun unshare(node: FilesyncNode, recipient: FilesyncAudience) {
        scope.launch {
            val stopped = working(node.nodeId to recipient.id, "withdrawing ${node.nodeId} from $recipient", FilesyncError.UnshareFailed) {
                sharing.withdraw(withDescendants(listOf(node)), recipient)
            } ?: return@launch
            loadSharedWith(node.nodeId)
            if (stopped.isNotEmpty()) loadRecipients()
            loadSharedIn()
        }
    }

    private suspend fun <T : Any> working(key: Pair<Uuid, String>, what: String, error: FilesyncError, block: suspend () -> T): T? {
        if (key in state().working) return null
        return whileBusy({ on -> update { it.copy(working = if (on) it.working + key else it.working - key) } }) { attempt(what, error, block) }
    }

    private fun loadSharers() {
        sharersJob?.cancel()
        sharersJob = scope.launch {
            guarded { sharing.sharers() }?.let { sharers ->
                update { s -> s.copy(sharers = sharers.map { it.odinId }, syncedSharers = sharers.filter { it.sync }.mapTo(HashSet()) { it.odinId }) }
            }
        }
    }

    /** Shown at once and undone if it fails; the newest choice is read back once it lands, earlier ones are passed over. */
    fun setSync(sharer: OdinId, sync: Boolean) {
        showSync(sharer, sync)
        val asked = ++syncAsked
        scope.launch {
            val written = syncWrites.withLock {
                attempt("changing whether computers sync $sharer's files", FilesyncError.SyncChoiceFailed) { sharing.setSync(sharer, sync) }
            }
            if (asked != syncAsked) return@launch
            if (written == null) showSync(sharer, !sync)
            loadSharers()
        }
    }

    private fun showSync(sharer: OdinId, sync: Boolean) =
        update { it.copy(syncedSharers = if (sync) it.syncedSharers + sharer else it.syncedSharers - sharer) }

    /** Marks which of [folderId]'s nodes are shared; with sharing off, remembers it for when it's on. */
    fun loadSharedIn(folderId: Uuid? = shownFolder) {
        shownFolder = folderId
        if (!state().on || folderId == null) return
        sharedInJob?.cancel()
        sharedInJob = scope.launch {
            guarded { sharing.sharedIn(folderId) }?.let { ids -> update { it.copy(sharedIds = ids) } }
        }
    }

    fun loadRecipients() {
        if (!state().on) return
        // The newest read wins: an older one may have seen a share that has ended since.
        recipientsJob?.cancel()
        recipientsJob = scope.launch {
            guarded { sharing.audiences() }?.let { recipients -> update { it.copy(recipients = recipients) } }
            guarded { sharing.sharedWithNow() }?.let { now -> update { it.copy(sharedWithNow = now) } }
        }
    }

    fun setGroupMembers(group: FilesyncAudience.Group, members: List<OdinId>) {
        scope.launch {
            val added = attempt("changing ${group.circleId}'s members", FilesyncError.GroupFailed) { sharing.setGroupMembers(group, members) }
            if (!added.isNullOrEmpty()) tellAboutGroup(group, added)
            // Read back, so a change that only partly went through shows as it is.
            val recipients = guarded { sharing.audiences() } ?: return@launch
            update { s ->
                val shown = (s.recipient as? FilesyncAudience.Group)?.takeIf { it.circleId == group.circleId }
                s.copy(
                    recipients = recipients,
                    sharedWithNow = s.sharedWithNow.mapNotNull { listed -> recipients.firstOrNull { it.id == listed.id } },
                    recipient = shown?.let { recipients.firstOrNull { r -> r is FilesyncAudience.Group && r.circleId == group.circleId } ?: it } ?: s.recipient,
                )
            }
        }
    }

    // A new member sees everything shared with the group, so they're told what that is.
    private suspend fun tellAboutGroup(group: FilesyncAudience.Group, added: List<OdinId>) {
        val shared = guarded { sharing.sharedWithAudience(group) }?.takeIf { it.isNotEmpty() } ?: return
        val top = sharedLevel(shared.map { it.node }, parent = null)
        val access = if (shared.all { it.access == FilesyncAccess.Edit }) FilesyncAccess.Edit else FilesyncAccess.View
        val description = describe(top, shared.map { it.node }, group.circleId, group, access, expiresAt = null, note = "")
        tell(added, description).takeIf { it.isNotEmpty() }?.let { send(FilesyncUiEvent.NotTold(it)) }
    }

    /** Opened from a chat message: keeps [sharer] among the sharers, then shows their files. */
    fun openFromChat(sharer: OdinId) {
        openSharer(sharer)
        if (sharer in state().sharers) return
        scope.launch {
            guarded { sharing.keepSharer(sharer) }
            loadSharers()
        }
    }

    /** Opened from this identity's own chat message: shows what the share's circle is given. */
    fun openOwnShare(circleId: Uuid) {
        scope.launch {
            guarded { sharing.audienceOf(circleId) }?.let(::openRecipient)
        }
    }

    /** Shows what [recipient] is given, each file with a way to stop. */
    fun openRecipient(recipient: FilesyncAudience) {
        closeViews()
        update { it.copy(recipient = recipient) }
        recipientFilesJob = scope.launch {
            val listed = guarded { sharing.sharedWithAudience(recipient) }
            if (listed == null) {
                update { it.copy(recipientFilesFailed = true) }
                return@launch
            }
            listed.forEach { recipientHandles[it.node.nodeId] = it.handle }
            val byId = listed.associateBy { it.node.nodeId }
            update { it.copy(recipientFiles = listed.map { f -> f.node }.arranged(FilesyncSort()).mapNotNull { node -> byId[node.nodeId]?.let { FilesyncOutgoingShare(node, it.access, it.expiresAt) } }) }
        }
    }

    fun stopSharing(nodeId: Uuid) {
        val recipient = state().recipient ?: return
        val node = state().recipientFiles?.firstOrNull { it.node.nodeId == nodeId }?.node ?: return
        scope.launch {
            val stopped = working(nodeId to recipient.id, "withdrawing $nodeId from $recipient", FilesyncError.UnshareFailed) {
                sharing.withdraw(withDescendants(listOf(node), recipientHandles, listFolders), recipient)
            } ?: return@launch
            val shown = state().recipient?.id == recipient.id
            if (shown) update { s -> s.copy(recipientFiles = s.recipientFiles?.filter { it.node.nodeId !in stopped }) }
            // Only the last file's stop changes who is shared with; with another view open, which it was isn't known.
            if (!shown || state().recipientFiles.isNullOrEmpty()) loadRecipients()
            loadSharedIn()
        }
    }

    fun stopSharingAll() {
        val recipient = state().recipient ?: return
        if (state().stoppingAll != null || state().sending) return
        scope.launchBusy({ on -> update { it.copy(stoppingAll = recipient.id.takeIf { on }) } }) {
            // In the app's scope: leaving Drive mustn't end it with part still shared.
            val ended = writeScope.async {
                runCatching { sharing.stopSharingWith(recipient) }.onFailure { Logger.w(it, TAG) { "ending everything shared with $recipient failed" } }
            }
            val stopped = attempt("ending everything shared with $recipient", FilesyncError.StopAllFailed) { ended.await().getOrThrow() }
            // By id: a group's members may have been edited meanwhile.
            val shown = state().recipient?.id == recipient.id
            if (stopped != null) {
                if (shown) closeViews()
                send(FilesyncUiEvent.StoppedSharing(recipient))
            } else if (shown) {
                // Stopped part way, the view shows what's left.
                state().recipient?.let(::openRecipient)
            }
            loadRecipients()
            loadSharedIn()
            state().sharedWith?.nodeId?.let { loadSharedWith(it) }
        }
    }

    private suspend fun withDescendants(nodes: List<FilesyncNode>) = withDescendants(nodes, handles(), listFolders)

    /** Shares the file with the shown audience again, for [expiry] from now; the new row replaces the old. */
    fun changeExpiry(nodeId: Uuid, expiry: FilesyncExpiry) {
        val recipient = state().recipient ?: return
        val handle = recipientHandles[nodeId] ?: return
        val shown = state().recipientFiles?.firstOrNull { it.node.nodeId == nodeId } ?: return
        scope.launch {
            val expiresAt = expiry.expiresAt(Clock.System.now().toEpochMilliseconds())
            working(nodeId to recipient.id, "changing $nodeId's expiry for $recipient", FilesyncError.ExpiryFailed) {
                sharing.renew(handle, recipient, shown.access, expiresAt)
            } ?: return@launch
            update { s -> s.copy(recipientFiles = s.recipientFiles?.map { if (it.node.nodeId == nodeId) it.copy(expiresAt = expiresAt) else it }) }
        }
    }

    fun openSharer(sharer: OdinId) {
        closeViews()
        update { it.copy(sharer = sharer) }
        sharedFilesJob = scope.launch {
            val listed = listShared(sharer) ?: return@launch update { it.copy(sharedFilesFailed = true) }
            show(listed, emptyList())
        }
    }

    /** [globalTransitIds] of [owner]'s read again where they're shown: writes of this identity's have landed there. */
    fun refreshLanded(owner: OdinId, globalTransitIds: List<Uuid>) {
        if (state().sharer != owner || state().sharedFiles == null) return
        scope.launch {
            val found = guarded { sharing.sharedByGlobalTransitId(owner, globalTransitIds) } ?: return@launch
            if (state().sharer != owner) return@launch
            found.forEach { (node, handle) -> sharedHandles[node.nodeId] = handle }
            val ids = found.mapTo(HashSet()) { it.first.nodeId }
            sharedNodes = sharedNodes.filterNot { it.nodeId in ids } + found.map { it.first }
            openSharedFolder(state().sharerPath)
        }
    }

    private suspend fun listShared(sharer: OdinId): List<Pair<FilesyncNode, FilesyncHandle>>? = guarded {
        try {
            sharing.sharedBy(sharer)
        } catch (e: FilesyncSharingException.NotReviewedByOwner) {
            send(FilesyncUiEvent.NotReviewedBy(e.owner))
            null
        } catch (e: FilesyncSharingException.NotSealedYet) {
            send(FilesyncUiEvent.NotSealedYet(e.owner))
            null
        }
    }

    private fun show(listed: List<Pair<FilesyncNode, FilesyncHandle>>, path: List<FilesyncCrumb>) {
        sharedHandles.clear()
        listed.forEach { (node, handle) -> sharedHandles[node.nodeId] = handle }
        sharedNodes = listed.map { it.first }
        // The folder shown may have gone meanwhile.
        openSharedFolder(path.takeWhile { it.nodeId in sharedHandles })
    }

    /**
     * Shows a folder of the shown sharer's; at the top, whatever's shared without the folder it's in. Files may be added
     * only to a folder shared with Edit, never at the top, where they'd land loose on the sharer's drive.
     */
    fun openSharedFolder(path: List<FilesyncCrumb>) {
        val shown = sharedLevel(sharedNodes, path.lastOrNull()?.nodeId).arranged(FilesyncSort())
        update {
            it.copy(
                sharerPath = path,
                sharedFiles = shown,
                canAddHere = addableFolder(path.lastOrNull()?.nodeId) != null,
                editableIds = shown.filter { node -> replaceable(node) != null }.mapTo(HashSet()) { node -> node.nodeId },
            )
        }
    }

    /** Where files picked now go: into the shown folder of the sharer's, when it takes them. */
    fun addTarget(): FilesyncPeerTarget.Add? {
        val owner = state().sharer ?: return null
        val folderId = state().sharerPath.lastOrNull()?.nodeId ?: return null
        val folder = addableFolder(folderId) ?: return null
        val taken = FilesyncNames.takenKeys(sharedNodes.filter { it.parentId == folderId })
        return FilesyncPeerTarget.Add(owner, folderId, folder, taken)
    }

    fun replaceTarget(node: FilesyncNode): FilesyncPeerTarget.Replace? {
        val owner = state().sharer ?: return null
        return replaceable(node)?.let { FilesyncPeerTarget.Replace(owner, node, it) }
    }

    private fun addableFolder(folderId: Uuid?): FilesyncHandle? = folderId?.let(sharedHandles::get)?.takeIf { it.editable }

    private fun replaceable(node: FilesyncNode): FilesyncHandle? = sharedHandles[node.nodeId]?.takeIf { it.editable && !node.isFolder }

    fun closeShareView() = closeViews()

    private fun closeViews() {
        sharedFilesJob?.cancel()
        sharedHandles.clear()
        sharedNodes = emptyList()
        recipientFilesJob?.cancel()
        recipientHandles.clear()
        update { it.copy(sharer = null, sharerPath = emptyList(), sharedFiles = null, sharedFilesFailed = false, canAddHere = false, editableIds = emptySet(), recipient = null, recipientFiles = null, recipientFilesFailed = false) }
    }

    /** The shared file's handle, for downloading it from its owner's drive. */
    fun sharedHandle(nodeId: Uuid): FilesyncHandle? = sharedHandles[nodeId]

    private suspend fun finishTurningOn(openOwnerPage: Boolean = true) {
        val permission = try {
            setup.permission()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(e, TAG) { "checking Filesync's permissions failed" }
            return failed(FilesyncError.SharingFailed, e)
        } ?: return failed(FilesyncError.SharingFailed)
        read(permission)
        val build = permission.ownerPage
        if (build != null) {
            // The owner answered, yet the grant is still missing: trying again opens the same page.
            if (!openOwnerPage) return failed(FilesyncError.PermissionStillMissing)
            awaitingOwner = true
            sentOwnerPage = build
            blockedOwnerPage = null
            send(FilesyncUiEvent.OpenSharingPage(FilesyncSharingPage(FilesyncSharingPage.Kind.Permission, build())))
            return
        }
        update { it.copy(on = true, turningOn = false, pageFailed = false) }
        reloadShown()
    }

    private fun loadOffered() {
        offeredJob?.cancel()
        update { it.copy(offered = null, offerFailed = false) }
        offeredJob = scope.launch {
            // Without Filesync's own grant nothing can be offered or widened: offering nothing asks for the owner's page.
            val lacks = lacksPermission()
            val offered = when (lacks) {
                true -> emptyList()
                false -> guarded { sharing.offeredAccess() }?.takeIf { it.isNotEmpty() }
                null -> null
            }
            // Revoked: sharing is off now, and the open sheet asks to turn it on.
            if (!state().on) return@launch
            // Failed: the sheet stays, with what was picked in it, and says so.
            update { if (offered != null) it.copy(offered = offered) else it.copy(offerFailed = true) }
        }
    }

    private fun loadSharedWith(nodeId: Uuid) {
        val fileId = handles()[nodeId]?.fileId
            ?: return update { s -> s.sharedWith?.takeIf { it.nodeId == nodeId }?.let { s.copy(sharedWith = it.copy(failed = true)) } ?: s }
        sharedWithJob?.cancel()
        update { s -> s.sharedWith?.takeIf { it.nodeId == nodeId }?.let { s.copy(sharedWith = FilesyncSharedWith(nodeId)) } ?: s }
        sharedWithJob = scope.launch {
            val recipients = guarded { sharing.sharedWith(fileId) }
            update { s ->
                s.sharedWith?.takeIf { it.nodeId == nodeId }?.let { s.copy(sharedWith = it.copy(recipients = recipients, failed = recipients == null)) } ?: s
            }
        }
    }

    // Null when it couldn't be read.
    private suspend fun lacksPermission(): Boolean? = guarded { setup.permission() }?.let { permission ->
        read(permission)
        permission.ownerPage != null
    }

    // Missing, an open sheet asks for the grant, whatever it showed.
    private fun read(permission: FilesyncSharingPermission) {
        update { if (permission.ownerPage != null) it.copy(needsPermission = true, offered = emptyList(), offerFailed = false) else it.copy(needsPermission = false) }
    }

    private suspend fun failed(error: FilesyncError, cause: Throwable? = null) {
        awaitingOwner = false
        blockedOwnerPage = null
        update { it.copy(turningOn = false) }
        send(cause?.let(error::dueTo) ?: FilesyncUiEvent.Error(error))
    }

    // Null when [block] failed: logged as [what], and the user hears [error], or who isn't ready.
    private suspend fun <T : Any> attempt(what: String, error: FilesyncError = FilesyncError.SharingFailed, block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(e, TAG) { "$what failed" }
            forgetIfRevoked(e)
            send(
                when (e) {
                    is FilesyncSharingException.RecipientNotAdded -> FilesyncUiEvent.NotAdded(e.recipients)
                    is FilesyncSharingException.GroupGone -> FilesyncUiEvent.Error(FilesyncError.GroupGone)
                    else -> error.dueTo(e)
                }
            )
            null
        }

    // Null when [block] failed, which is logged and handed to [onFailure].
    private suspend fun <T> guarded(onFailure: suspend (Exception) -> Unit = {}, block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(e, TAG) { "sharing step failed" }
            forgetIfRevoked(e)
            onFailure(e)
            null
        }

    // The owner revoked Filesync or its token ran out: sharing is off until the user turns it on and signs in again.
    private suspend fun forgetIfRevoked(e: Exception) {
        if (!sharing.signOutIfRefused(e)) return
        blockedSignIn = null
        blockedOwnerPage = null
        awaitingSignIn = false
        awaitingOwner = false
        update { it.copy(on = false, turningOn = false, needsPermission = false, pageFailed = false, offered = null) }
    }

    private companion object {
        const val TAG = "FilesyncSharing"
    }
}

/** [nodes] and, for each folder among them, everything below it now; a shared folder shares what it holds. */
internal suspend fun withDescendants(
    nodes: List<FilesyncNode>,
    handles: Map<Uuid, FilesyncHandle>,
    listFolders: suspend (List<Uuid>) -> FilesyncNodes,
): Map<Uuid, FilesyncHandle> = treeOf(nodes, handles, listFolders).handles

/** [withDescendants], with the nodes too. */
internal suspend fun treeOf(
    nodes: List<FilesyncNode>,
    handles: Map<Uuid, FilesyncHandle>,
    listFolders: suspend (List<Uuid>) -> FilesyncNodes,
): FilesyncNodes {
    val found = nodes.mapNotNull { node -> handles[node.nodeId]?.let { node.nodeId to it } }.toMap(LinkedHashMap())
    val foundNodes = nodes.filter { it.nodeId in found }.associateByTo(LinkedHashMap()) { it.nodeId }
    var folders = nodes.filter { it.isFolder }.map { it.nodeId }
    while (folders.isNotEmpty()) {
        val below = listFolders(folders)
        folders = below.nodes.values.filter { it.isFolder && it.nodeId !in found }.map { it.nodeId }
        below.handles.forEach { (id, handle) -> found.getOrPut(id) { handle } }
        below.nodes.forEach { (id, node) -> foundNodes.getOrPut(id) { node } }
    }
    return FilesyncNodes(foundNodes, found)
}

/** What [parent] holds of [shared]; at the top (null), whatever's shared without the folder it's in. */
internal fun sharedLevel(shared: List<FilesyncNode>, parent: Uuid?): List<FilesyncNode> {
    val folders = shared.filter { it.isFolder }.mapTo(HashSet()) { it.nodeId }
    return shared.filter { if (parent == null) it.parentId !in folders else it.parentId == parent }
}

/** What a share's chat message says: its top folder, or first file, and how much it holds outside Recently deleted. */
internal fun describe(
    top: List<FilesyncNode>,
    tree: Collection<FilesyncNode>,
    circleId: Uuid,
    audience: FilesyncAudience,
    access: FilesyncAccess,
    expiresAt: Long?,
    note: String,
): FileShareDescriptor {
    // As the browser lists them: folders first, then by name.
    val first = top.arranged(FilesyncSort()).first()
    val live = tree.filter { it.removedMs == null }.totals()
    return FileShareDescriptor(
        circleId = circleId.toString(),
        title = first.name.truncateToCodePoints(FileShareDescriptor.MAX_TITLE_CODEPOINTS),
        titleIsFolder = first.isFolder,
        files = live.files,
        bytes = live.bytes,
        access = if (access == FilesyncAccess.Edit) FileShareDescriptor.ACCESS_EDIT else FileShareDescriptor.ACCESS_VIEW,
        group = (audience as? FilesyncAudience.Group)?.name?.truncateToCodePoints(FileShareDescriptor.MAX_GROUP_CODEPOINTS),
        note = note.trim().ifEmpty { null }?.truncateToCodePoints(FileShareDescriptor.MAX_NOTE_CODEPOINTS),
        expiresAt = expiresAt,
    )
}
