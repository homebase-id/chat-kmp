package id.homebase.core.ui.navigation

import id.homebase.core.image.HomebaseImageData
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.core.util.failureText
import androidx.lifecycle.viewmodel.compose.viewModel
import id.homebase.core.contacts.ProvidePeopleNames
import id.homebase.core.ui.LocalScreenViewers
import id.homebase.core.ui.ScreenViewers
import id.homebase.core.ui.screens.email.thunderbird.EmailThunderbirdSetupScreen
import id.homebase.core.ui.screens.email.secrets.EmailSecretsScreen
import id.homebase.resources.email_label
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.outlined.MailOutline
import id.homebase.core.ui.screens.email.EmailViewModel
import id.homebase.core.ui.screens.email.EmailScreen
import id.homebase.core.ui.screens.email.setup.EmailSetupViewModel
import id.homebase.core.ui.screens.email.EmailUiAction
import id.homebase.core.ui.screens.email.mode.EmailModeSwitchScreen
import id.homebase.core.email.EmailPreferences
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.navigation.NavGraphBuilder
import id.homebase.chat.conversationlist.chatOwnsWindow
import id.homebase.chat.conversationlist.chatShowsConversationPane
import id.homebase.chat.conversationlist.showsViewOnceViewer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.FloatingWindow
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import co.touchlab.kermit.Logger
import id.homebase.api.common.OdinId
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.DatabaseUpgradeState
import id.homebase.api.youauth.AppClients
import id.homebase.core.filesync.FilesyncProtocol
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.api.youauth.YouAuthState
import id.homebase.auth.login.LoginScreen
import id.homebase.chat.addgroupmembers.AddGroupMembersScreen
import id.homebase.chat.archivedconversations.ArchivedConversationsScreen
import id.homebase.chat.contactcard.ContactCardDescriptor
import id.homebase.chat.conversationlist.ConversationListScreen
import id.homebase.chat.miniapp.MiniAppGateHost
import id.homebase.chat.profilecard.ProfileCardDescriptor
import id.homebase.chat.miniapp.MiniAppGateState
import id.homebase.chat.conversationmedia.ConversationMediaScreen
import id.homebase.chat.conversationlist.ConversationListViewModel
import id.homebase.chat.conversationlist.ConversationLoadTrigger
import id.homebase.chat.conversationsettings.ConversationSettingsScreen
import id.homebase.chat.createconversation.CreateConversationScreen
import id.homebase.chat.createconversationgroup.CreateConversationGroupScreen
import id.homebase.chat.editconversationgroup.EditConversationGroupScreen
import id.homebase.chat.groupsettings.GroupSettingsScreen
import id.homebase.chat.messageinfo.MessageInfoScreen
import id.homebase.chat.selectmembers.SelectMembersScreen
import id.homebase.core.navigation.ActiveConversation
import id.homebase.core.notifications.NotificationNavigationEvent
import id.homebase.core.permissions.PermissionStatus
import id.homebase.core.permissions.PermissionType
import id.homebase.core.permissions.createPermissionsManager
import id.homebase.core.ui.assets.BootstrapChat
import id.homebase.core.ui.assets.BootstrapChatOutlined
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.auth.effectiveOwnerSessionFlow
import id.homebase.core.avatars.OwnerAvatarStatus
import id.homebase.core.ui.assets.Apps
import id.homebase.core.ui.assets.AppsOutlined
import id.homebase.core.ui.assets.RssFeed
import id.homebase.core.ui.assets.RssFeedOutlined
import id.homebase.core.ui.assets.Filesync
import id.homebase.core.ui.assets.FilesyncOutlined
import id.homebase.core.ui.assets.HomebaseIcons
import id.homebase.core.ui.screens.appearance.AppearanceSettingsScreen
import id.homebase.core.ui.screens.defragmenter.DefragmenterScreen
import id.homebase.core.ui.screens.help.HelpScreen
import id.homebase.core.ui.screens.devmenu.DeveloperMenuScreen
import id.homebase.core.settings.DeveloperPreferences
import id.homebase.core.ui.screens.devmenu.scheduledpush.DeveloperScheduledPushTestScreen
import id.homebase.chat.calling.CallLabScreen
import id.homebase.chat.calling.history.CallsTab
import id.homebase.chat.calling.rememberPeerCallStarter
import id.homebase.chat.services.calling.CallService
import androidx.compose.foundation.lazy.rememberLazyListState
import org.koin.compose.getKoin
import id.homebase.core.ui.screens.feed.FeedTimelineScreen
import id.homebase.core.ui.screens.feed.PostComposeDialogWidth
import id.homebase.core.ui.screens.feed.PostComposeScreen
import id.homebase.core.ui.screens.feed.PostDetailScreen
import id.homebase.core.ui.screens.feed.origin
import id.homebase.core.ui.screens.feed.following.FollowingScreen
import id.homebase.core.ui.screens.home.HomeScreen
import id.homebase.core.ui.screens.loading.AppLoadingScreen
import id.homebase.core.ui.screens.keyboard.KeyboardSettingsScreen
import id.homebase.core.ui.screens.media.MediaSettingsScreen
import id.homebase.core.ui.screens.moments.MomentDetailPager
import id.homebase.core.ui.screens.moments.ChatMomentsScreen
import id.homebase.core.ui.screens.moments.ChatMomentsViewModel
import id.homebase.core.location.LocationPreferences
import id.homebase.core.ui.screens.location.EmergencyContactPickerScreen
import id.homebase.core.connections.ConnectRequestAction
import id.homebase.core.connections.ConnectRequestBottomSheet
import id.homebase.core.connections.ConnectRequestViewModel
import id.homebase.core.contactbook.EmergencyContactService
import id.homebase.core.ui.screens.location.LocationEmergencyScreen
import id.homebase.core.ui.screens.location.LocationHistoryOverviewScreen
import id.homebase.core.ui.screens.location.LocationLiveSharingScreen
import id.homebase.core.ui.screens.location.LocationScreen
import id.homebase.core.ui.screens.location.LocationSettingsScreen
import id.homebase.core.ui.screens.location.LocationUiEvent
import id.homebase.core.ui.screens.location.LocationViewModel
import id.homebase.core.ui.screens.location.devices.FindDeviceScreen
import id.homebase.core.ui.screens.location.history.LocationHistoryScreen
import id.homebase.core.ui.screens.location.livelocation.LiveLocationScreen
import id.homebase.core.ui.screens.location.onboarding.LocationOnboardingScreen
import id.homebase.core.ui.screens.location.share.ShareLocationScreen
import id.homebase.core.ui.screens.notifications.NotificationSettingsScreen
import id.homebase.core.haptics.HapticEvent
import id.homebase.core.haptics.rememberHaptics
import id.homebase.core.ui.screens.card.CardTapShareDriver
import id.homebase.core.ui.screens.card.OutlivedCardSends
import id.homebase.core.ui.screens.card.message
import id.homebase.core.ui.screens.card.CardViewerScreen
import id.homebase.core.ui.screens.card.ProfileCardEditorScreen
import id.homebase.core.ui.screens.card.ProfileCardScreen
import id.homebase.core.ui.screens.card.ProfileCardViewModel
import id.homebase.core.ui.screens.card.SentCard
import id.homebase.chat.widget.ExtendPermissionDialog
import id.homebase.core.ui.screens.card.StartCardHostWhenSettled
import id.homebase.core.ui.screens.profile.ProfileAvatarEditScreen
import id.homebase.core.ui.screens.account.AccountSettingsScreen
import id.homebase.core.ui.screens.domain.YourDomainScreen
import id.homebase.core.ui.screens.security.SecurityScreen
import id.homebase.core.ui.screens.settings.SettingsActions
import id.homebase.core.ui.screens.settings.SettingsCategory
import id.homebase.core.ui.screens.settings.AppsPage
import id.homebase.core.ui.screens.settings.AppsPageContent
import id.homebase.core.ui.screens.settings.AppsPageLinks
import id.homebase.core.ui.screens.settings.AppsSettingsActions
import id.homebase.core.ui.screens.settings.appsPage
import id.homebase.core.ui.screens.settings.route
import id.homebase.core.ui.screens.settings.AppsSettingsScreen
import id.homebase.core.ui.screens.settings.PhotoBackupLinks
import id.homebase.core.ui.screens.settings.PhotobaseSetupGate
import id.homebase.core.ui.screens.settings.SettingsPaneRequest
import id.homebase.core.ui.screens.settings.SettingsPaneActions
import id.homebase.core.ui.screens.settings.SettingsPaneHost
import id.homebase.core.ui.screens.settings.SettingsScreen
import androidx.compose.material3.CircularProgressIndicator
import id.homebase.core.ui.screens.vault.VaultScreen
import id.homebase.core.ui.screens.vault.auth.VaultSessionTracker
import id.homebase.core.ui.screens.email.auth.EmailBiometricGate
import id.homebase.core.ui.screens.email.auth.EmailSessionTracker
import id.homebase.core.ui.screens.vault.VaultUiEvent
import id.homebase.core.ui.screens.vault.VaultViewModel
import id.homebase.core.ui.screens.homepage.HomepageScreen
import id.homebase.core.ui.screens.homepage.HomepageViewModel
import id.homebase.core.ui.screens.webdrop.WebDropScreen
import id.homebase.core.ui.screens.webdrop.WebDropUiEvent
import id.homebase.core.ui.screens.webdrop.WebDropViewModel
import id.homebase.core.ui.screens.webdrop.onboarding.WebDropOnboardingScreen
import id.homebase.core.feed.FeedPreferences
import id.homebase.core.filesync.FilesyncPreferences
import id.homebase.core.ui.assets.Photos
import id.homebase.core.ui.assets.PhotosOutlined
import id.homebase.core.photobase.PhotobasePreferences
import id.homebase.photobase.gallery.PhotoGallery
import id.homebase.photobase.ui.MomentAlbumsScreen
import id.homebase.photobase.ui.PhotoLibraryScreen
import id.homebase.photobase.ui.OutlivedSaves
import id.homebase.chat.moments.MomentShareViewModel
import id.homebase.chat.moments.OutlivedMomentShares
import id.homebase.chat.widget.MomentShareHost
import id.homebase.chat.widget.message
import id.homebase.photobase.ui.PhotoGalleryEvent
import id.homebase.photobase.ui.PhotoGalleryScreen
import id.homebase.photobase.ui.showSaveOutcome
import id.homebase.resources.photobase_label
import id.homebase.photobase.backup.BackupPauseReason
import id.homebase.photobase.backup.BackupPhase
import id.homebase.photobase.backup.BackupSettings
import id.homebase.photobase.backup.BackupStatus
import id.homebase.photobase.backup.PhotoBackupController
import id.homebase.photobase.backup.backupPhaseOf
import id.homebase.photobase.ui.BackupIndicatorButton
import id.homebase.photobase.ui.BackupStatusScreen
import id.homebase.photobase.ui.KeepOpenBackupScreen
import id.homebase.core.ui.screens.filesync.FilesyncPlaces
import id.homebase.core.ui.screens.filesync.FilesyncRecentScreen
import id.homebase.core.ui.screens.filesync.FilesyncScreen
import id.homebase.core.ui.screens.openedfile.OpenedFileInbox
import id.homebase.core.ui.screens.openedfile.OpenedFileRequest
import id.homebase.core.ui.screens.openedfile.OpenedFileScreen
import id.homebase.core.ui.screens.openedfile.openedFileStagingRoot
import id.homebase.core.ui.screens.openedfile.sweepStaged
import id.homebase.api.coroutines.ioDispatcher
import id.homebase.api.file.FileOperationsProvider
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import id.homebase.core.ui.screens.filesync.FilesyncTrashScreen
import id.homebase.core.ui.screens.filesync.FilesyncUiAction
import id.homebase.core.ui.screens.filesync.FilesyncViewModel
import id.homebase.core.ui.screens.filesync.onboarding.FilesyncOnboardingScreen
import id.homebase.core.ui.screens.vault.note.VaultNoteEditorScreen
import id.homebase.core.ui.screens.vault.note.VaultNoteEditorViewModel
import id.homebase.core.ui.screens.vault.onboarding.VaultOnboardingScreen
import id.homebase.core.ui.screens.banner.TopBannerHost
import id.homebase.core.ui.screens.storage.StorageFullHost
import id.homebase.core.ui.screens.nudge.AppUpdateCard
import id.homebase.core.ui.screens.nudge.AppUpdateDialogHost
import id.homebase.core.ui.screens.nudge.awaitNoRequiredUpdate
import id.homebase.chat.services.calling.callActiveChanges
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import id.homebase.core.ui.screens.nudge.DataUpgradeCard
import id.homebase.core.ui.screens.nudge.PublicPageNudge
import id.homebase.core.ui.screens.nudge.SecurityCard
import id.homebase.core.ui.screens.syncprompt.DriveSyncPromptHost
import id.homebase.core.ui.screens.storage.StorageSettingsScreen
import id.homebase.core.ui.screens.widget.RichTextExample
import id.homebase.core.vault.VaultPreferences
import id.homebase.core.contactbook.ContactBookPreferences
import id.homebase.core.ui.screens.contactbook.CircleMemberPickerScreen
import id.homebase.core.ui.screens.contactbook.ContactBookScreen
import id.homebase.core.ui.screens.contactbook.add.AddContactScreen
import id.homebase.core.ui.screens.contactbook.ContactBookUiAction
import id.homebase.core.ui.screens.contactbook.ContactBookUiEvent
import id.homebase.core.ui.screens.contactbook.ContactBookViewModel
import id.homebase.core.ui.screens.contactbook.ShareContactPickerScreen
import id.homebase.core.ui.screens.contactbook.components.ContactCardDescriptorSaver
import id.homebase.core.ui.screens.contactbook.components.InviteFriendSheet
import id.homebase.core.ui.screens.contactbook.components.ContactCardSaveHost
import id.homebase.core.ui.screens.contactbook.detail.ContactDetailScreen
import id.homebase.core.ui.screens.contactbook.CallsTabSlot
import id.homebase.core.ui.screens.contactbook.ContactTab
import id.homebase.core.ui.screens.contactbook.contactUniqueId
import id.homebase.core.ui.screens.contactbook.enrollment.EnrollmentCandidatesScreen
import id.homebase.resources.chat_contact_card_saved_body
import id.homebase.resources.chat_contact_card_saved_open
import id.homebase.resources.contactbook_label
import id.homebase.resources.nav_chats
import id.homebase.resources.nav_feed
import id.homebase.resources.nav_apps
import id.homebase.resources.calls_missed_badge_cd
import id.homebase.resources.location_attention_cd
import id.homebase.chat.services.calling.history.CallHistoryService
import id.homebase.chat.services.calling.history.callsBadgeVisible
import kotlinx.coroutines.flow.MutableStateFlow
import id.homebase.resources.location_label
import id.homebase.resources.location_emergency_remove_failed
import id.homebase.resources.location_locate_not_shared_yet
import id.homebase.resources.location_locate_partly_shared
import id.homebase.resources.location_contacts_need_update
import id.homebase.resources.location_names_join
import id.homebase.resources.location_locate_fetch_failed
import id.homebase.resources.vault_label
import id.homebase.resources.filesync_label
import id.homebase.resources.openedfile_open_failed
import id.homebase.resources.feed_open_link_failed
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import id.homebase.core.share.SharePickerDialog
import id.homebase.core.share.ShareRouter
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.MomentShareFlowState
import id.homebase.core.share.isAppShare
import id.homebase.core.share.isMomentShare
import org.koin.compose.koinInject
import id.homebase.core.ui.screens.privatedrive.PhotosSetUpBanner
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import id.homebase.core.ui.ViewerPresence
import id.homebase.core.ui.theme.NavigationIndicatorShape
import id.homebase.core.feed.services.toEmbeddedPostJson
import id.homebase.core.util.OpenUrlFailures
import id.homebase.core.util.showSaveFailed
import id.homebase.core.util.getUriHandler
import id.homebase.core.util.keyboardAsState
import id.homebase.core.util.isDesktopOrWeb
import id.homebase.core.util.usesNavigationRail
import id.homebase.core.util.isWeb
import id.homebase.core.util.isExpandedLayout
import id.homebase.chat.conversationlist.ConversationListUiAction
import id.homebase.resources.chat_archived_chats
import id.homebase.resources.settings
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.io.files.Path
import id.homebase.core.updater.UpdatePrompt
import id.homebase.core.util.isCompactHeight
import id.homebase.core.widget.AttentionMark
import id.homebase.core.widget.UpdateAvailableBanner
import id.homebase.imageeditor.ui.CropScreen
import id.homebase.imageeditor.ui.DrawScreen
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import androidx.compose.material.icons.outlined.Language
import androidx.navigation.toRoute
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import id.homebase.core.di.FilesyncAppQualifier
import id.homebase.core.di.HomepageAppQualifier
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.resources.MR
import id.homebase.resources.filesync_share_waits_for_access
import id.homebase.resources.homepage_label
import id.homebase.resources.homepage_onboarding_body
import id.homebase.resources.homepage_onboarding_title
import id.homebase.resources.login_sign_in_button
import id.homebase.resources.webdrop_label
import org.jetbrains.compose.resources.StringResource
import kotlin.uuid.Uuid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.TextButton
import id.homebase.core.upgrade.PendingUpgradeState
import androidx.compose.ui.window.DialogProperties
import id.homebase.resources.profile_card_nfc_shared
import id.homebase.resources.pending_upgrade_title
import id.homebase.resources.database_upgrade_snackbar
import id.homebase.resources.needs_attention
import id.homebase.resources.pending_upgrade_message
import id.homebase.resources.pending_upgrade_confirm
import id.homebase.resources.upgrade_running_message
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.session.identityViewModel
import id.homebase.core.session.rememberIdentityViewModelStoreOwner
import id.homebase.core.ui.screens.privatedrive.AppSetUp
import id.homebase.core.ui.screens.privatedrive.AppSetUpScreen
import id.homebase.core.config.HOMEPAGE_MINI_APP
import id.homebase.core.config.LOCATION_MINI_APP
import id.homebase.core.config.CONTACTS_MINI_APP
import id.homebase.core.config.FEED_MINI_APP
import id.homebase.core.security.SecurityCheck
import id.homebase.core.security.SecurityHint
import id.homebase.core.security.SecurityPlace
import id.homebase.core.ui.screens.feed.FeedTimelineViewModel
import id.homebase.core.widget.HoverTooltip

// Set on the ChatList entry by the rail's Archive action; the list pane owns the archived
// view as state, so it cannot be reached by navigating to a route.
private const val SHOW_ARCHIVED_KEY = "showArchived"

// Material's 80dp rail is tuned for touch; desktop chat clients sit at 64dp.
private val NavigationRailWidth = 64.dp
internal val RailIndicatorSize = 48.dp
private val RailIconSize = 20.dp

// Requesting focus (and so the IME) before the destination's slide-in settles
// resizes the screen mid-transition.
private suspend fun AnimatedContentScope.awaitEnterTransitionSettled() {
    snapshotFlow { transition.isRunning }.first { !it }
}

@Composable
fun AppNavHost(
    viewModel: AppViewModel,
    navController: NavHostController,
    youAuthFlowManager: YouAuthFlowManager,
    topInset: Dp = 0.dp,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val authState by youAuthFlowManager.authState.collectAsStateWithLifecycle()
    // Gated on the identity scope being open as well as the auth state, because the two are
    // observed independently: AuthConnectionCoordinator collects the same authState flow, so
    // this composition can see Authenticated a frame before the scope exists, and every
    // authenticated route in this graph is gated on this flag or on the view models it yields.
    // `closed`, not `!= null`: the emitted reference outlives the scope it names, so the
    // teardown direction reads open for as long as this collector lags. It is only a gate —
    // what keeps the resolutions above it alive across a teardown is IdentityScope (#1373).
    val identityScope by koinInject<IdentitySessionScope>().currentScope.collectAsStateWithLifecycle()
    val isAuthenticated = authState is YouAuthState.Authenticated && identityScope?.closed == false
    val ownerSessions = koinInject<OwnerSessionRepository>()
    val credentials = koinInject<CredentialsManager>()
    val railOwner by remember(ownerSessions, credentials) {
        effectiveOwnerSessionFlow(ownerSessions.user, credentials.credentialsFlow)
    }.collectAsStateWithLifecycle(null)
    val railAvatarState by koinInject<OwnerAvatarStatus>().state.collectAsStateWithLifecycle()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    // A settings pane or the card sheet floats over the screen beneath it, which stays drawn. The rail and
    // bottom bar must keep tracking that screen or they vanish (and reflow it) the moment one opens.
    val backStack by navController.currentBackStack.collectAsStateWithLifecycle()
    val chromeEntry = backStack.lastOrNull {
        it.destination !is FloatingWindow && it.destination !is NavGraph
    }
    val chromeDestination = chromeEntry?.destination
    // Shared by the bar and the tabs, so held above the routes: one set per signed-in identity, none signed out.
    val identityViewModels = rememberIdentityViewModelStoreOwner(identityScope.takeIf { isAuthenticated })
    val vaultPreferences = koinInject<VaultPreferences>()
    val vaultIconVisible by vaultPreferences.iconVisible.collectAsStateWithLifecycle()
    val vaultViewModel = identityViewModels.identityViewModel<VaultViewModel>()
    val filesyncIconVisible by koinInject<FilesyncPreferences>().iconVisible.collectAsStateWithLifecycle()
    val feedIconVisible by koinInject<FeedPreferences>().iconVisible.collectAsStateWithLifecycle()
    val photobaseIconVisible by koinInject<PhotobasePreferences>().iconVisible.collectAsStateWithLifecycle()
    val locationPreferences = koinInject<LocationPreferences>()
    val locationIconVisible by locationPreferences.iconVisible.collectAsStateWithLifecycle()
    val locationViewModel = identityViewModels.identityViewModel<LocationViewModel>()
    val locationAttention by koinInject<EmergencyContactService>().hasStale.collectAsStateWithLifecycle()
    val contactBookPreferences = koinInject<ContactBookPreferences>()
    val contactBookIconVisible by contactBookPreferences.iconVisible.collectAsStateWithLifecycle()
    val contactBookViewModel = identityViewModels.identityViewModel<ContactBookViewModel>()
    val emailPreferences = koinInject<EmailPreferences>()
    val emailIconVisible by emailPreferences.iconVisible.collectAsStateWithLifecycle()
    // Null until this host has answered once: no icon rather than one that leads to "no email
    // here". Hosts that do run mail cache a yes and get the icon on the first frame after that.
    val serverSupportsMail by emailPreferences.serverSupportsMail.collectAsStateWithLifecycle()
    val emailViewModel = identityViewModels.identityViewModel<EmailViewModel>()
    val emailUiState = emailViewModel?.uiState?.collectAsStateWithLifecycle()?.value
    // Its mode is set on Email's own sign-in.
    val emailSignedIn = emailViewModel?.setUp?.signedIn?.collectAsStateWithLifecycle()?.value == true
    val emailNeedsSetUp = emailViewModel?.setUp?.needsSetUp?.collectAsStateWithLifecycle()?.value == true
    val emailMailboxMode = emailUiState?.serverStatus?.takeIf { it.mailboxProvisioned && emailSignedIn }?.mode
    val profileCardEnabled by koinInject<DeveloperPreferences>().profileCardEnabled.collectAsStateWithLifecycle()
    val emailUnreadCount = emailUiState?.mailboxStatus
        ?.takeIf { it.available }
        ?.inboxUnread ?: 0
    val koin = getKoin()
    val callService = remember(koin) { koin.getOrNull<CallService>() }
    val callsAvailable = callService?.available == true
    val callHistory = remember(koin) { koin.getOrNull<CallHistoryService>() }
    val callsMissedCount by remember(callHistory) { callHistory?.missedCount ?: MutableStateFlow(0) }
        .collectAsStateWithLifecycle()
    val callsBadge = callsAvailable && callsBadgeVisible(callsMissedCount)
    // Above the NavHost: the picker pops right after starting, and its permission prompt must outlive it.
    val peerCallStarter = rememberPeerCallStarter()
    val isExpanded = isExpandedLayout()
    val securityCheck = koinInject<SecurityCheck>()
    val securityHints by securityCheck.hints.collectAsStateWithLifecycle()
    val showNavigationRail = usesNavigationRail()
    // Read in tabRoot: a State, so the keyboard's animation frames don't recompose this whole host.
    val keyboardOpen = keyboardAsState()
    val topLevelRoutes = remember(
        vaultIconVisible,
        filesyncIconVisible,
        feedIconVisible,
        photobaseIconVisible,
        locationIconVisible,
        contactBookIconVisible,
        emailIconVisible,
        serverSupportsMail,
    ) {
        topLevelRoutesFor(
            vaultVisible = vaultIconVisible,
            filesyncVisible = filesyncIconVisible,
            feedVisible = feedIconVisible,
            photobaseVisible = photobaseIconVisible,
            locationVisible = locationIconVisible,
            contactBookVisible = contactBookIconVisible,
            emailVisible = emailIconVisible,
            everyApp = isDesktopOrWeb(),
            emailAvailable = serverSupportsMail == true,
        )
    }
    // The app the user is in, also under a pushed screen.
    val selectedTab = backStack.currentTabRoot()?.destination
    val selectedItem = topLevelRoutes.selectedFor(selectedTab)
    // The rail's avatar opens Settings, so it takes the selection for as long as the pane floats over the tab.
    val settingsOpen = currentDestination?.hasRoute(Route.Settings::class) == true
    // Contacts keeps its tab when none is asked for, but doesn't open on Calls, which has its own card.
    // The tab is not a route argument: openApp restores the saved Contacts entry, which keeps its old arguments.
    val openContacts: (ContactTab?) -> Unit = { asked ->
        val tab = asked ?: ContactTab.KNOWN.takeIf { contactBookViewModel?.uiState?.value?.selectedTab == ContactTab.CALLS }
        if (tab != null) contactBookViewModel?.onAction(ContactBookUiAction.TabSelected(tab))
        navController.openApp(Route.ContactBook)
    }
    // The notification collector may have started before sign-in, when there is no contact book yet.
    val currentContactBookViewModel by rememberUpdatedState(contactBookViewModel)
    val currentOpenContacts by rememberUpdatedState(openContacts)
    val openContact: (OdinId) -> Unit = { navController.navigateToIdentity(it.domainName) }
    val openLocation: () -> Unit = { navController.openApp(Route.Location) }
    val openSecurityPlace: (SecurityPlace, Boolean) -> Unit = { place, helpOthers ->
        when {
            place == SecurityPlace.Email -> navController.openApp(Route.Email)
            isDesktopOrWeb() && isExpanded -> {
                if (place == SecurityPlace.YourDomain) SettingsPaneRequest.openYourDomain() else SettingsPaneRequest.openSecurity(helpOthers)
                navController.closePanes()
                navController.navigate(Route.Settings) { launchSingleTop = true }
            }
            place == SecurityPlace.YourDomain -> navController.navigate(Route.YourDomain) { launchSingleTop = true }
            else -> {
                navController.closePanes()
                // Opened anew, so it asks again for what the tapped notification is about.
                if (navController.currentBackStackEntry?.destination?.hasRoute(Route.SecuritySettings::class) == true) navController.popBackStack()
                navController.navigate(Route.SecuritySettings(helpOthers))
            }
        }
    }
    // The notification collector outlives the window size it started with.
    val currentOpenSecurityPlace by rememberUpdatedState(openSecurityPlace)
    val openChats: () -> Unit = { navController.openApp(Route.ChatList) }
    val uriHandler = getUriHandler()
    val snackbarHostState = remember { SnackbarHostState() }

    var hasNotificationPermission by remember { mutableStateOf(false) }
    val permissionManager = createPermissionsManager { type, status, _ ->
        if (type == PermissionType.NOTIFICATION) {
            hasNotificationPermission = status == PermissionStatus.GRANTED
        }
    }

    // This Scaffold's SnackbarHost is anchored to the bottom of the window, where the chat
    // composer is: a notice raised here would sit on top of the input field.
    var isChatComposerOpen by remember { mutableStateOf(false) }

    var sharePickerOpen by remember { mutableStateOf(false) }
    var sharePickerOffersFeed by remember { mutableStateOf(false) }
    val shareRouter = koinInject<ShareRouter>()
    val shareContent = koinInject<ShareContentProcessor>()
    if (sharePickerOpen) {
        val pending = remember { shareContent.readPendingContent() }
        val sharesFiles = pending?.fileNames.orEmpty().isNotEmpty()
        val vaultActivated = vaultViewModel?.isActivated?.collectAsStateWithLifecycle()?.value == true
        SharePickerDialog(
            filesyncAvailable = filesyncIconVisible && sharesFiles,
            vaultAvailable = vaultActivated && pending?.let(::isAppShare) == true,
            offerFeed = sharePickerOffersFeed,
            offerMoment = pending?.let(::isMomentShare) == true,
            onPick = { sharePickerOpen = false; shareRouter.route(it) },
            onDismiss = { sharePickerOpen = false },
        )
    }

    val cardSharedMessage = stringResource(MR.string.profile_card_nfc_shared)
    val haptics = rememberHaptics()
    val cardSharedScope = rememberCoroutineScope()
    CardTapShareDriver {
        haptics.perform(HapticEvent.Confirm)
        if (!isChatComposerOpen) cardSharedScope.launch { snackbarHostState.showSnackbar(cardSharedMessage) }
    }

    // Latched out of the composer gate below so the notice survives being suppressed on a chat
    // screen, and is consumed only once it has actually run its course.
    val dbUpgrade by DatabaseManager.databaseUpgradeState.collectAsStateWithLifecycle()
    var pendingDbUpgradeNotice by remember { mutableStateOf(false) }
    val dbUpgradeSnapshot = dbUpgrade
    if (dbUpgradeSnapshot is DatabaseUpgradeState.JustUpgraded &&
        dbUpgradeSnapshot.fromVersion > 0
    ) {
        LaunchedEffect(dbUpgradeSnapshot) {
            pendingDbUpgradeNotice = true
            DatabaseManager.markUpgradeConsumed()
        }
    }

    val isTopLevelRoute = chromeDestination.isTopLevelRoute()

    val vaultUiState = vaultViewModel?.uiState?.collectAsStateWithLifecycle()?.value
    // The full-screen image editor (newly-picked images) is a state-driven overlay, not a nav
    // destination, so it folds into the same gate the gallery uses.
    val isVaultOverlayOpen = vaultUiState?.fullScreenOverlay != null || vaultUiState?.pendingEditor != null
    val chromeOwnedByScreen =
        chromeEntry != null && entryOwnsWindow(chromeEntry, isExpanded, isVaultOverlayOpen, chromeEntry.takeIf { isTopLevelRoute }?.screenViewers())
    val isOnTopLevelScreen = isAuthenticated && isTopLevelRoute && !chromeOwnedByScreen

    // Safe only because login's top-left is bare in both its layouts: brand artwork on the
    // two-pane, plain surface in portrait — the traffic lights land on nothing either way.
    val paintsUnderTitleBar = chromeDestination?.hasRoute(Route.Login::class) == true
    // The card fills its sheet to the screen's bottom edge; its own chrome pads for the navigation bar.
    // The Vault gallery/editor floor does the same (VaultGalleryScreen pads its sheet content itself).
    val isViewOnceViewerOpen = chromeEntry != null && entryShowsViewOnceViewer(chromeEntry)
    // The Call lab drives the real call screen, which must be edge-to-edge like CallHost to show its insets truthfully.
    val isCallLabOpen = chromeDestination?.hasRoute(Route.DevCallLab::class) == true
    val isMediaViewerOpen by ViewerPresence.open.collectAsStateWithLifecycle()
    val paintsUnderNavigationBar =
        chromeDestination.isCardRoute() || chromeDestination?.hasRoute(Route.ProfileCardViewer::class) == true || isVaultOverlayOpen || isViewOnceViewerOpen || isMediaViewerOpen
    val showBottomNavigationBar = isOnTopLevelScreen && !showNavigationRail
    val railVisible = showNavigationRail && isAuthenticated && !chromeOwnedByScreen &&
        (isTopLevelRoute || (isExpanded && chromeDestination.isSidebarPlace()))
    val contentInsets = navContentInsets(ScaffoldDefaults.contentWindowInsets, paintsUnderNavigationBar, edgeToEdge = isCallLabOpen, mediaViewerOpen = isMediaViewerOpen)
    // Tab roots pad for the bar themselves, so a push or pop never re-measures the screen under it.
    var bottomBarHeightPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val bottomBarPadding = with(density) {
        (bottomBarHeightPx - contentInsets.getBottom(density)).coerceAtLeast(0).toDp()
    }
    val chromeMotion = MaterialTheme.motionScheme
    val pendingUpgradeState = uiState.pendingUpgrade
    val tabRoot: @Composable (NavBackStackEntry, @Composable () -> Unit) -> Unit = { entry, content ->
        val viewers = entry.screenViewers()
        val ownsWindow = entryOwnsWindow(entry, isExpanded, isVaultOverlayOpen, viewers)
        val barPadding = if (showNavigationRail || ownsWindow) 0.dp else bottomBarPadding
        // A viewer on a wide window keeps the rail, not the banners above it.
        val chromeVisible = !ownsWindow && !viewers.open
        val showUpgradeRunning = pendingUpgradeState is PendingUpgradeState.UpgradeRunning && chromeVisible
        // Not under a conversation or the keyboard, where it would push the screen up.
        val nudgePlace = chromeVisible && !entryShowsConversationPane(entry, isExpanded)
        val nudgeRoom = nudgePlace && !keyboardOpen.value
        val updateAsCard = uiState.updatePrompt == UpdatePrompt.Card && nudgePlace && !isCompactHeight()
        // Not back for the keyboard, which only hides the card: the strip would push down the field being tapped.
        val showUpdate = uiState.updateAvailable && chromeVisible && !updateAsCard
        Column(
            modifier = Modifier
                .consumeWindowInsets(PaddingValues(bottom = barPadding))
                .padding(bottom = barPadding),
        ) {
            val showsNudge = entry.destination.hasRoute<Route.Feed>() || entry.destination.hasRoute<Route.Email>()
            Box(modifier = Modifier.weight(1f)) {
                TopBannerHost(
                    visible = showUpdate,
                    banner = { modifier ->
                        UpdateAvailableBanner(
                            modifier = modifier,
                            versionName = uiState.updateAvailableVersion,
                            onUpdateClick = { viewModel.triggerUpdate() },
                        )
                    },
                ) {
                    TopBannerHost(visible = showUpgradeRunning, banner = { modifier -> UpgradeRunningStrip(modifier = modifier) }) {
                        CompositionLocalProvider(LocalScreenViewers provides viewers, content = content)
                    }
                }
            }
            AppUpdateCard(
                visible = updateAsCard && !keyboardOpen.value,
                starting = uiState.startingUpdate,
                onUpdate = viewModel::triggerUpdate,
                onLater = viewModel::putOffUpdate,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            DataUpgradeCard(
                upgradeUrl = (pendingUpgradeState as? PendingUpgradeState.ShowCard)?.upgradeUrl,
                enabled = nudgeRoom && !updateAsCard,
                onLater = viewModel::putOffUpgrade,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            // One card at a time: an update, a data upgrade, security, then the public page.
            val cardRoom = nudgeRoom && !uiState.updateAvailable && pendingUpgradeState is PendingUpgradeState.None
            // Its own tab already shows an email problem.
            val securityCard = securityHints.card?.takeUnless { it.place == SecurityPlace.Email && entry.destination.hasRoute<Route.Email>() }
            SecurityCard(
                hint = securityCard.takeIf { cardRoom },
                onReview = { openSecurityPlace(it.place, it == SecurityHint.FriendWaiting) },
                onLater = securityCheck::later,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            if (showsNudge) {
                PublicPageNudge(
                    identityViewModels = identityViewModels,
                    enabled = cardRoom && securityCard == null,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
        }
    }

    val awaitUpdate: suspend () -> Unit = {
        awaitNoRequiredUpdate(viewModel.uiState.map { it.updatePrompt }, callService?.state?.callActiveChanges() ?: flowOf(false))
    }
    LaunchedEffect(viewModel) { viewModel.openDownloadPage.collect(uriHandler::openUrl) }
    AppUpdateDialogHost(
        prompt = uiState.updatePrompt,
        // Not over a pane, where someone may be typing.
        onTopLevelScreen = isOnTopLevelScreen && currentDestination !is FloatingWindow,
        dataUpgradeDialog = pendingUpgradeState is PendingUpgradeState.ShowDialog,
        callService = callService,
        starting = uiState.startingUpdate,
        onUpdate = viewModel::triggerUpdate,
        onLater = viewModel::putOffUpdate,
    )

    // Get the lifecycle owner of the current composable
    val lifecycleOwner = LocalLifecycleOwner.current

    val filesyncGate = koinInject<MiniAppGate>(FilesyncAppQualifier)
    val miniAppGateOf: (NavBackStackEntry) -> MiniAppGate? = { entry ->
        // Drive's tab shows its gate only when signed in.
        filesyncGate.takeIf { isAuthenticated && entry.destination.hasRoute(Route.Filesync::class) || entry.destination.hasRoute(Route.FilesyncSetup::class) }
    }

    val driveActivation = koinInject<OptionalDriveActivation>()
    if (driveActivation.drivesWait) OpenAppDrives(navController, isAuthenticated, driveActivation::open)

    // Lifecycle: foreground tracking, refresh, badge clear on focus; Photos backup on visibility
    LifecycleResumeEffect(viewModel) {
        viewModel.onResumed()
        onPauseOrDispose { viewModel.onPaused() }
    }
    LifecycleStartEffect(viewModel) {
        viewModel.onVisible()
        onStopOrDispose { viewModel.onHidden() }
    }

    // Keeps the Vault biometric session alive across every Vault sub-screen — owned by
    // the vault feature, not this nav host.
    VaultSessionTracker(navController)
    EmailSessionTracker(navController)

    val chatsInFront = selectedTab?.hasRoute(Route.ChatList::class) == true
    LaunchedEffect(chatsInFront) { ActiveConversation.setChatsInFront(chatsInFront) }

    // Auth guard + notification permission
    LaunchedEffect(authState, currentDestination) {
        // Auth guard - navigate to login when unauthenticated
        if (authState is YouAuthState.Unauthenticated || authState is YouAuthState.Error) {
            if (currentDestination != null && !currentDestination.hasRoute(Route.Login::class) && !currentDestination.hasRoute(
                    Route.AppLoading::class
                ) && !currentDestination.hasRoute(Route.OpenedFile::class)
            ) {
                navController.navigate(Route.Login) {
                    popUpTo(0) { inclusive = true }
                }
            }
        }

        // Notification permission request
        if (currentDestination != null && !currentDestination.hasRoute(Route.Login::class) && !currentDestination.hasRoute(
                Route.AppLoading::class
            )
        ) {
            // Not on web: a browser only shows the permission prompt from a user gesture, so the
            // ask has to come from the offer banner's Enable button instead.
            if (authState is YouAuthState.Authenticated && !hasNotificationPermission && !isWeb()) {
                permissionManager.askPermission(PermissionType.NOTIFICATION)
            }
        }
    }

    // Route Vault events to navigation; its gate switches the screens.
    LaunchedEffect(vaultViewModel) {
        vaultViewModel?.events?.collect { event ->
            when (event) {
                VaultUiEvent.CloseOnboarding -> {
                    navController.popBackStack()
                }

                is VaultUiEvent.OpenNoteEditor,
                is VaultUiEvent.ShareFileReady,
                is VaultUiEvent.SaveFileReady,
                is VaultUiEvent.NavigateToCropper,
                is VaultUiEvent.NavigateToDrawer,
                is VaultUiEvent.OpenWebDrop,
                is VaultUiEvent.OpenOwnerConsole,
                is VaultUiEvent.Error -> { /* handled by VaultScreen */ }
            }
        }
    }

    // Contact Book events → navigation. OpenConversation lands the chat list on
    // the (created-if-needed) 1:1 conversation.
    LaunchedEffect(contactBookViewModel) {
        contactBookViewModel?.events?.collect { event ->
            when (event) {
                is ContactBookUiEvent.OpenConversation -> {
                    navController.selectConversationOnChatList(event.conversationId)
                    openChats()
                }
                is ContactBookUiEvent.OpenDetail ->
                    navController.navigate(Route.ContactBookDetail(event.uniqueId, event.odinId))
                ContactBookUiEvent.OpenAddContact ->
                    navController.navigate(Route.AddContact())
                is ContactBookUiEvent.OpenCircleMemberAdd ->
                    navController.navigate(Route.CircleMemberAdd(event.circleId, event.circleName))

                ContactBookUiEvent.OpenEnrollmentCandidates ->
                    navController.navigate(Route.EnrollmentCandidates)
                else -> { /* Error handled by ContactBookScreen */ }
            }
        }
    }


    val openVault: () -> Unit = { navController.openApp(Route.Vault) }
    val openWebDrop: () -> Unit = { navController.openApp(Route.WebDrop) }
    val openFilesync: () -> Unit = { navController.openApp(Route.Filesync) }
    // Every user builds backup here, so a failure to build it mustn't take down the first screen.
    val photoBackupSupported = remember {
        try {
            koin.get<PhotoBackupController>().isSupported
        } catch (e: Exception) {
            Logger.e(tag = "AppNavHost", throwable = e) { "photo backup could not start" }
            false
        }
    }
    val photoBackupLinks = PhotoBackupLinks(
        onOpenStatus = { navController.navigate(Route.PhotoBackupStatus) },
        onOpenKeepOpen = { navController.navigate(Route.PhotoBackupKeepOpen) { launchSingleTop = true } },
    ).takeIf { photoBackupSupported }
    val appsPageLinks = AppsPageLinks(
        onOpenApp = { page ->
            when (page) {
                AppsPage.Calls -> openContacts(ContactTab.CALLS)
                AppsPage.Contacts -> openContacts(null)
                else -> navController.openApp(page.appRoute)
            }
        },
        onOpenEmailModeSwitch = { navController.navigate(Route.EmailModeSwitch) },
        callsAvailable = callsAvailable,
        photoBackup = photoBackupLinks,
        locationViewModel = locationViewModel,
    )
    // For the Filesync screen's own view model once it's open: a folder "Show" picked, or a share opened from chat.
    var filesyncToDo by remember { mutableStateOf<FilesyncUiAction?>(null) }
    // Sidebar hops between the three Filesync screens stay one deep above the browser.
    val filesyncPlaces = remember(navController) {
        FilesyncPlaces(
            onFiles = { navController.popBackStack(Route.Filesync, inclusive = false) },
            onRecent = { navController.navigate(Route.FilesyncRecent) { popUpTo(Route.Filesync); launchSingleTop = true } },
            onTrash = { navController.navigate(Route.FilesyncTrash) { popUpTo(Route.Filesync); launchSingleTop = true } },
        )
    }

    val openedFileFailedMessage = stringResource(MR.string.openedfile_open_failed)
    LaunchedEffect(Unit) {
        OpenedFileInbox.failures.collect { snackbarHostState.showSnackbar(openedFileFailedMessage) }
    }

    // Only while the app is visible: a share menu opened from the background is refused, and its file deleted.
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            OutlivedSaves.outcomes.collect { outcome ->
                if (outcome is PhotoGalleryEvent.SaveRefused) {
                    uriHandler.offerRefused(outcome.refused) { e -> launch { snackbarHostState.showSaveFailed(e.failureText()) } }
                } else {
                    snackbarHostState.showSaveOutcome(outcome)
                }
            }
        }
    }

    val sharedMoment = koinInject<MomentShareFlowState>()
    identityViewModels.identityViewModel<MomentShareViewModel>()?.let { momentShare ->
        MomentShareHost(momentShare, snackbarHostState, onShared = {})
        LaunchedEffect(momentShare) {
            sharedMoment.pending.filterNotNull().collect {
                awaitUpdate()
                navController.awaitChatList()
                momentShare.openInstead(sharedMoment::takePicks)
            }
        }
    }

    LaunchedEffect(Unit) {
        OutlivedMomentShares.outcomes.collect { snackbarHostState.showSnackbar(it.message()) }
    }

    LaunchedEffect(Unit) {
        OutlivedCardSends.outcomes.collect { snackbarHostState.showSnackbar(it.message()) }
    }

    val openUrlFailedMessage = stringResource(MR.string.feed_open_link_failed)
    LaunchedEffect(Unit) {
        OpenUrlFailures.failures.collect { snackbarHostState.showSnackbar(openUrlFailedMessage) }
    }

    val pendingOpenedFile by OpenedFileInbox.pending.collectAsStateWithLifecycle()
    val fileOperations: FileOperationsProvider = koinInject()
    LaunchedEffect(pendingOpenedFile, isAuthenticated) {
        val pending = pendingOpenedFile ?: return@LaunchedEffect
        if (pending.waitingForSignIn && !isAuthenticated) return@LaunchedEffect
        val request = pending.request
        // Signed out, the file waits on top of Login: it can still be opened elsewhere, and "Sign in to save" brings it back after sign-in.
        val stack = if (isAuthenticated) navController.awaitChatList() else navController.currentBackStack.firstContaining { it.destination.hasRoute(Route.Login::class) }
        val routed = stack.filter { it.destination.hasRoute(Route.OpenedFile::class) }.map { it.toRoute<Route.OpenedFile>().path }
        if (request.path !in routed) navController.navigate(Route.OpenedFile(request.path, request.name, request.mimeType, request.sizeBytes))
        withContext(ioDispatcher) {
            sweepStaged(openedFileStagingRoot(fileOperations.getCacheDirectory()), routed + request.path, Clock.System.now().toEpochMilliseconds())
        }
    }


    // Handle notification tap navigation (needs navController, stays in composable)
    LaunchedEffect(Unit) {
        viewModel.navigationEvents.collect { event ->
            awaitUpdate()
            when (event) {
                is NotificationNavigationEvent.OpenConversation -> {
                    val id = Uuid.parseOrNull(event.conversationId) ?: return@collect
                    val topRoute = navController.currentBackStackEntry?.destination?.route
                    Logger.i(tag = "AppNavHost") {
                        "OpenConversation received: id=$id, source=${event.source}, currentDest=$topRoute"
                    }
                    // Gate on ChatList being *anywhere* in the back stack, not
                    // just on top. Top-of-stack gating hangs forever when the
                    // user is warm on Detail/Settings/etc. For notification
                    // taps, conversation resolution lives in
                    // ConversationListViewModel via the PendingNotificationTap
                    // singleton (TTL-retried until drive sync lands the
                    // conversation) — here we only manage the back stack.
                    val stack = navController.awaitChatList()
                    Logger.i(tag = "AppNavHost") {
                        "ChatList present in stack (size=${stack.size}), popping to it"
                    }
                    openChats()
                    // Share intents carry no messageId, so PendingNotificationTap
                    // cannot resolve them. Drop the conversation id directly into
                    // ChatList's savedStateHandle — the LaunchedEffect on the
                    // ChatList composable picks it up and calls
                    // ConversationListViewModel.selectConversation, which in turn
                    // runs processPendingSharedContent so the shared file lands
                    // in the correct conversation.
                    if (event.source == NotificationNavigationEvent.OpenConversation.Source.ShareIntent) {
                        // Tag this as a share-caused navigation so processPendingSharedContent
                        // actually sends the pending descriptor (and only this path does).
                        navController.selectConversationOnChatList(id, fromShareIntent = true)
                    }
                }

                is NotificationNavigationEvent.OpenUrl -> uriHandler.openUrl(event.url)

                is NotificationNavigationEvent.OpenContact -> {
                    Logger.i(tag = "AppNavHost") { "OpenContact received: ${event.odinId}" }
                    // Cold-start safety: a tap can land while the host is
                    // still on Route.AppLoading, whose ChatList navigation pops (inclusive) —
                    // anything pushed before that would go with it. Gate on ChatList being in the
                    // stack (immediate when warm).
                    navController.awaitChatList()
                    // Push the contact book first so back-press from the contact lands on the
                    // contacts tab rather than dropping straight out to chat.
                    currentOpenContacts(null)
                    navController.navigateToIdentity(event.odinId)
                }

                is NotificationNavigationEvent.OpenNewContacts -> {
                    Logger.i(tag = "AppNavHost") { "OpenNewContacts received" }
                    // First: a restored stack holds the chat list before sign-in is back, and loses it if that fails.
                    val contactBook = snapshotFlow { currentContactBookViewModel }.filterNotNull().first()
                    navController.awaitChatList()
                    // An old search or an open circle would hide who the notification is about.
                    contactBook.onAction(ContactBookUiAction.SearchChanged(""))
                    contactBook.onAction(ContactBookUiAction.CircleMembersDismiss)
                    currentOpenContacts(ContactTab.NEW)
                }

                is NotificationNavigationEvent.OpenSecurity -> {
                    Logger.i(tag = "AppNavHost") { "OpenSecurity received: helpOthers=${event.helpOthers}" }
                    navController.awaitChatList()
                    currentOpenSecurityPlace(SecurityPlace.Security, event.helpOthers)
                }

                is NotificationNavigationEvent.OpenWebDropCompose -> {
                    Logger.i(tag = "AppNavHost") { "OpenWebDropCompose received" }
                    // The share flow seeded WebDropShareFlowState before launching us;
                    // WebDropViewModel takes it once the screen starts and opens the compose sheet.
                    // The share picker only offers "New WebDrop" when the drive is
                    // activated, so no extra gate here - and if it ever fires without
                    // activation, the WebDrop screen itself shows onboarding.
                    navController.awaitChatList()
                    openWebDrop()
                }

                is NotificationNavigationEvent.OpenPostCompose -> {
                    navController.awaitChatList()
                    navController.openComposer(Route.Feed, Route.PostCompose(fromShare = true), event.overCurrent)
                }

                is NotificationNavigationEvent.OpenFilesyncShare -> {
                    Logger.i(tag = "AppNavHost") { "OpenFilesyncShare received" }
                    navController.awaitChatList()
                    openFilesync()
                }

                is NotificationNavigationEvent.OpenVaultAdd -> {
                    Logger.i(tag = "AppNavHost") { "OpenVaultAdd received" }
                    navController.awaitChatList()
                    openVault()
                }

                is NotificationNavigationEvent.OpenSharePicker -> {
                    sharePickerOffersFeed = shareRouter.feedCanTakePendingShare()
                    sharePickerOpen = true
                }

                is NotificationNavigationEvent.OpenFeedPost -> {
                    Logger.i(tag = "AppNavHost") { "OpenFeedPost received: ${event.postId}" }
                    navController.awaitChatList()
                    // Feed first, so Back from the post lands on the timeline.
                    navController.openApp(Route.Feed)
                    navController.navigate(Route.PostDetail(event.postId))
                }

                is NotificationNavigationEvent.OpenApp -> {
                    Logger.i(tag = "AppNavHost") { "OpenApp received: ${event.route}" }
                    navController.awaitChatList()
                    if (event.route == Route.Settings) {
                        // Settings isn't an app: a web #settings link opens it over the one the user is in, in place of an open pane.
                        navController.closePanes()
                        navController.navigate(Route.Settings) { launchSingleTop = true }
                    } else {
                        navController.openApp(event.route)
                    }
                }
            }
        }
    }

    // Translate Location onboarding one-shot events into nav-stack changes.
    val locateFetchFailedMsg = stringResource(MR.string.location_locate_fetch_failed)
    LaunchedEffect(locationViewModel) {
        locationViewModel?.events?.collect { event ->
            when (event) {
                LocationUiEvent.CloseOnboarding -> navController.popBackStack()

                is LocationUiEvent.OpenPeerHistory -> navController.navigate(
                    Route.LocationPeerHistory(
                        peerDomain = event.peerDomain,
                        peerName = event.peerName,
                    )
                )

                LocationUiEvent.LocateFetchFailed -> snackbarHostState.showSnackbar(
                    message = locateFetchFailedMsg,
                    duration = SnackbarDuration.Long,
                )

                is LocationUiEvent.EmergencyContactRemoveFailed -> snackbarHostState.showSnackbar(
                    message = getString(MR.string.location_emergency_remove_failed, event.name),
                    duration = SnackbarDuration.Long,
                )

                is LocationUiEvent.ContactsNeedUpdate -> snackbarHostState.showSnackbar(
                    message = getString(
                        MR.string.location_contacts_need_update,
                        event.names.reduce { list, name -> getString(MR.string.location_names_join, list, name) },
                    ),
                    duration = SnackbarDuration.Long,
                )

                is LocationUiEvent.LocatePartlyShared -> snackbarHostState.showSnackbar(
                    message = getString(MR.string.location_locate_partly_shared, event.name),
                    duration = SnackbarDuration.Long,
                )

                is LocationUiEvent.LocateNotSharedYet -> snackbarHostState.showSnackbar(
                    message = getString(MR.string.location_locate_not_shared_yet, event.name),
                    duration = SnackbarDuration.Long,
                )

                // The Location screen opens these: its sign-in banner keeps a window the browser blocked.
                is LocationUiEvent.OpenOwnerConsole, is LocationUiEvent.OpenSignIn -> Unit
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // Leave the top inset to each screen: consuming it here pads everything
        // below the status bar, so no screen's TopAppBar can extend behind it.
        contentWindowInsets = contentInsets,
        bottomBar = {
            AnimatedVisibility(
                visible = showBottomNavigationBar,
                enter = slideInVertically(chromeMotion.defaultSpatialSpec()) { it } +
                    fadeIn(chromeMotion.defaultEffectsSpec()),
                exit = slideOutVertically(chromeMotion.defaultSpatialSpec()) { it } +
                    fadeOut(chromeMotion.fastEffectsSpec()),
            ) {
                ShortNavigationBar(modifier = Modifier.onSizeChanged { bottomBarHeightPx = it.height }) {
                    topLevelRoutes.forEach { topLevelRoute ->
                        val isSelected = selectedItem == topLevelRoute
                        ShortNavigationBarItem(
                            icon = {
                                TopLevelNavIcon(
                                    topLevelRoute = topLevelRoute,
                                    selected = isSelected,
                                    showCallsBadge = callsBadge,
                                    showEmailBadge = emailUnreadCount > 0,
                                    emailNeedsAttention = securityHints.at(SecurityPlace.Email),
                                    showLocationBadge = locationAttention,
                                )
                            },
                            label = {
                                Text(
                                    stringResource(topLevelRoute.labelRes),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                )
                            },
                            selected = isSelected,
                            onClick = { navController.openApp(topLevelRoute.route) },
                        )
                    }
                }
            }
        }) { _ ->
        // Laid out under the bar, not above it: tabRoot pads the tab screens instead.
        Box(modifier = Modifier.fillMaxSize().windowInsetsPadding(contentInsets)) {
            Row(modifier = Modifier.fillMaxSize()) {
                AnimatedVisibility(
                    visible = railVisible,
                    enter = expandHorizontally(chromeMotion.defaultSpatialSpec()) +
                        fadeIn(chromeMotion.defaultEffectsSpec()),
                    exit = shrinkHorizontally(chromeMotion.defaultSpatialSpec()) +
                        fadeOut(chromeMotion.fastEffectsSpec()),
                ) {
                    Row {
                        NavigationRail(
                            modifier = Modifier.width(NavigationRailWidth),
                            header = {
                                Spacer(modifier = Modifier.height(8.dp + topInset))
                                RailOwnerAvatar(
                                    session = railOwner,
                                    state = railAvatarState,
                                    onNavigate = { navController.navigate(it) },
                                    selected = settingsOpen,
                                )
                            },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            // Every app can outgrow a short window: the apps scroll, the actions below stay.
                            Column(
                                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                // NavigationRail's own spacing between items.
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                            topLevelRoutes.forEach { topLevelRoute ->
                                RailItem(
                                    topLevelRoute = topLevelRoute,
                                    selected = !settingsOpen && selectedItem == topLevelRoute,
                                    showCallsBadge = callsBadge,
                                    showEmailBadge = emailUnreadCount > 0,
                                    emailNeedsAttention = securityHints.at(SecurityPlace.Email),
                                    showLocationBadge = locationAttention,
                                    onClick = { navController.openApp(topLevelRoute.route) })
                            }
                            }

                            if (isDesktopOrWeb()) {
                                RailActionItem(
                                    icon = Icons.Default.Archive,
                                    contentDescription = stringResource(MR.string.chat_archived_chats),
                                    onClick = {
                                        openChats()
                                        runCatching { navController.getBackStackEntry<Route.ChatList>() }
                                            .getOrNull()
                                            ?.savedStateHandle?.set(SHOW_ARCHIVED_KEY, true)
                                    },
                                )
                                RailActionItem(
                                    icon = Icons.Outlined.Settings,
                                    contentDescription = stringResource(MR.string.settings),
                                    needsAttention = securityHints.inSettings,
                                    onClick = {
                                        val page = AppsPage.of(selectedTab)
                                        when {
                                            page == null -> navController.navigate(Route.Settings)
                                            // Only the settings pane takes the request; a narrow window has no pane.
                                            isExpanded -> {
                                                SettingsPaneRequest.open(SettingsCategory.Apps, page, fromApp = true)
                                                navController.navigate(Route.Settings)
                                            }
                                            else -> navController.navigate(page.route)
                                        }
                                    },
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                            }
                        }
                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }

                Column(
                    modifier = Modifier.padding(top = if (railVisible || paintsUnderTitleBar) 0.dp else topInset),
                ) {
                    if (isOnTopLevelScreen) {
                        // Shown once per process after DatabaseManager wipes the local DB on a
                        // schema-version bump. Tells the user why their conversations / vault /
                        // feed appear empty while DriveSync repopulates from the server.
                        if (pendingDbUpgradeNotice && !isChatComposerOpen) {
                            val dbUpgradeMsg = stringResource(MR.string.database_upgrade_snackbar)
                            LaunchedEffect(Unit) {
                                snackbarHostState.showSnackbar(
                                    message = dbUpgradeMsg,
                                    duration = SnackbarDuration.Long,
                                )
                                pendingDbUpgradeNotice = false
                            }
                        }

                        if (pendingUpgradeState is PendingUpgradeState.ShowDialog && uiState.updatePrompt != UpdatePrompt.Required) {
                            AlertDialog(
                                onDismissRequest = {},
                                properties = DialogProperties(
                                    dismissOnBackPress = false,
                                    dismissOnClickOutside = false,
                                ),
                                title = { Text(stringResource(MR.string.pending_upgrade_title)) },
                                text = { Text(stringResource(MR.string.pending_upgrade_message)) },
                                confirmButton = {
                                    TextButton(onClick = { uriHandler.openUrl(pendingUpgradeState.upgradeUrl) }) {
                                        Text(stringResource(MR.string.pending_upgrade_confirm))
                                    }
                                },
                            )
                        }
                    }

                    val ownOdinId = railOwner?.odinId?.domainName
                    var openedCardPicture by remember { mutableStateOf<HomebaseImageData?>(null) }
                    val openProfileCard: (String, ProfileCardDescriptor, HomebaseImageData?) -> Unit = remember(navController, ownOdinId, profileCardEnabled) {
                        { odinId, sent, picture ->
                            // Your own card is read from your own drive, which the owner's card screen does; others see what their access allows.
                            when {
                                odinId != ownOdinId || !profileCardEnabled -> {
                                    openedCardPicture = picture
                                    navController.navigate(Route.ProfileCardViewer(odinId, sent.circleId, sent.cardId, picture?.fileId?.toString())) { launchSingleTop = true }
                                }
                                isDesktopOrWeb() -> {
                                    SettingsPaneRequest.openProfileCard(SentCard(sent.circleId))
                                    navController.navigate(Route.Settings)
                                }
                                else -> navController.navigate(Route.ProfileCard(sentCard = true, sentCircleId = sent.circleId))
                            }
                        }
                    }
                    SharedTransitionHost(navController, modifier = Modifier.weight(1f), gateOf = miniAppGateOf, openProfileCard = openProfileCard) {
                        NavHost(
                            navController = navController,
                            startDestination = Route.AppLoading,
                            modifier = Modifier.fillMaxSize(),
                            enterTransition = { navEnter(chromeMotion, isExpanded) },
                            exitTransition = { navExit(chromeMotion, isExpanded) },
                            popEnterTransition = { navPopEnter(chromeMotion, isExpanded) },
                            popExitTransition = { navPopExit(chromeMotion, isExpanded) },
                        ) {
                            composable<Route.AppLoading> {
                                AppLoadingScreen(
                                    viewModel = koinViewModel(),
                                    onNavigateToMainScreen = {
                                        navController.navigate(Route.ChatList) {
                                            popUpTo(Route.AppLoading) { inclusive = true }
                                        }
                                    },
                                    onNavigateToLogin = {
                                        navController.navigate(Route.Login) {
                                            popUpTo(Route.AppLoading) { inclusive = true }
                                        }
                                    },
                                )
                            }

                            composable<Route.Login> {
                                LoginScreen(
                                    viewModel = koinViewModel(),
                                    onNavigateHome = {
                                        navController.navigate(Route.ChatList) {
                                            popUpTo(Route.Login) { inclusive = true }
                                        }
                                    },
                                )
                            }

                            tab<Route.Home>(tabRoot) {
                                if (isAuthenticated) {
                                    HomeScreen(
                                        viewModel = koinViewModel(),
                                        onOpenApp = appsPageLinks.onOpenApp,
                                        callsAvailable = callsAvailable,
                                        onNavigateToExamples = { navController.navigate(Route.Examples) },
                                    )
                                }
                            }

                            tab<Route.Feed>(tabRoot) {
                                if (isAuthenticated) {
                                    val feedViewModel: FeedTimelineViewModel = koinViewModel()
                                    val feedSignIn = rememberSignInAgainLauncher(feedViewModel.setUp)
                                    MiniAppGateHost(
                                        gate = feedViewModel.gate,
                                        appLabel = FEED_MINI_APP.label,
                                        browser = feedSignIn,
                                        setUp = { AppSetUpScreen(FEED_MINI_APP, TopLevelRoute.Feed.outlinedIcon, feedViewModel.setUp, feedSignIn, feedViewModel.gate) },
                                    ) {
                                        FeedTimelineScreen(
                                            viewModel = feedViewModel,
                                            onNavigateToDetail = {
                                                navController.navigate(Route.PostDetail(it.toString()))
                                            },
                                            onOpenQuoted = { navController.navigate(it) },
                                            onNavigateToFollowing = {
                                                navController.navigate(Route.Following)
                                            },
                                            onNavigateToComposer = {
                                                navController.navigate(Route.PostCompose())
                                            },
                                            onRepost = { post ->
                                                val json = post.toEmbeddedPostJson()
                                                navController.navigate(Route.PostCompose(embeddedPostJson = json))
                                            },
                                            onAuthorClick = {
                                                navController.navigateToIdentity(it.domainName)
                                            },
                                        )
                                    }
                                }
                            }

                            paneDestination<Route.PostCompose>(
                                onDismiss = { navController.popBackStack() },
                                confirmsClose = true,
                                dialogWidth = PostComposeDialogWidth,
                                paneContent = {
                                    if (isAuthenticated) {
                                        PostComposeScreen(onClose = LocalPaneClose.current, dialog = true)
                                    }
                                },
                                enterTransition = { slideInVertically(initialOffsetY = { it }) },
                                popExitTransition = { slideOutVertically(targetOffsetY = { it }) },
                            ) {
                                if (isAuthenticated) {
                                    PostComposeScreen(
                                        viewModel = koinViewModel(),
                                        onClose = LocalPaneClose.current,
                                    )
                                }
                            }

                            composable<Route.PostDetail> { entry ->
                                if (isAuthenticated) {
                                    val r = entry.toRoute<Route.PostDetail>()
                                    PostDetailScreen(
                                        viewModel = koinViewModel(key = "post-detail-" + r.postId) {
                                            val origin = r.origin()
                                            if (origin != null) parametersOf(Uuid.parse(r.postId), origin) else parametersOf(Uuid.parse(r.postId))
                                        },
                                        onBack = { navController.popBackStack() },
                                        onAuthorClick = {
                                            navController.navigateToIdentity(it.domainName)
                                        },
                                        onOpenQuoted = { navController.navigate(it) },
                                    )
                                }
                            }

                            composable<Route.Following> {
                                if (isAuthenticated) {
                                    FollowingScreen(
                                        viewModel = koinViewModel(),
                                        onBack = { navController.popBackStack() },
                                        onIdentityClick = { navController.navigateToIdentity(it) },
                                    )
                                }
                            }

                            tab<Route.ContactBook>(tabRoot) {
                                if (contactBookViewModel != null) {
                                    val callsListState = rememberLazyListState()
                                    val contactsSignIn = rememberSignInAgainLauncher(contactBookViewModel.setUp)
                                    ContactBookScreen(
                                        viewModel = contactBookViewModel,
                                        contactsGate = { tabContent ->
                                            MiniAppGateHost(
                                                gate = contactBookViewModel.gate,
                                                appLabel = CONTACTS_MINI_APP.label,
                                                browser = contactsSignIn,
                                                setUp = {
                                                    AppSetUpScreen(CONTACTS_MINI_APP, TopLevelRoute.ContactBook.outlinedIcon, contactBookViewModel.setUp, contactsSignIn, contactBookViewModel.gate, titled = false)
                                                },
                                            ) { tabContent() }
                                        },
                                        connectRequestViewModel = koinViewModel(),
                                        onOpenContact = openContact,
                                        calls = if (callsAvailable) {
                                            CallsTabSlot(
                                                missedCount = callsMissedCount,
                                                content = { callsSnackbarHostState ->
                                                    CallsTab(
                                                        viewModel = koinViewModel(),
                                                        snackbarHostState = callsSnackbarHostState,
                                                        onStartCall = { peer, video -> peerCallStarter?.start(peer.domainName, video) },
                                                        onOpenConversation = { conversationId, messageId ->
                                                            navController.selectConversationOnChatList(conversationId, messageId = messageId)
                                                            openChats()
                                                        },
                                                        onOpenContact = { peer -> navController.navigateToIdentity(peer.domainName) },
                                                        onFindContact = {
                                                            contactBookViewModel.onAction(ContactBookUiAction.TabSelected(ContactTab.KNOWN))
                                                        },
                                                        listState = callsListState,
                                                    )
                                                },
                                            )
                                        } else {
                                            null
                                        },
                                        onProfileClick = {
                                            navController.navigate(Route.Settings)
                                        },
                                        onOpenConversation = { conversationId ->
                                            navController.selectConversationOnChatList(conversationId)
                                            openChats()
                                        },
                                        onShareCard = {
                                            // Desktop and web show the card in the Settings pane, inside the window's layout.
                                            if (isDesktopOrWeb()) {
                                                SettingsPaneRequest.openProfileCard()
                                                navController.navigate(Route.Settings)
                                            } else {
                                                navController.navigate(Route.ProfileCard())
                                            }
                                        }.takeIf { profileCardEnabled },
                                    )
                                }
                            }

                            composable<Route.CircleMemberAdd> { backStackEntry ->
                                if (isAuthenticated) {
                                    val route = backStackEntry.toRoute<Route.CircleMemberAdd>()
                                    CircleMemberPickerScreen(
                                        viewModel = koinViewModel(
                                            key = route.circleId,
                                            parameters = {
                                                org.koin.core.parameter.parametersOf(
                                                    Uuid.parseHex(route.circleId),
                                                    route.circleName,
                                                )
                                            },
                                        ),
                                        onNavigateBack = { navController.popBackStack() },
                                    )
                                }
                            }

                            composable<Route.EnrollmentCandidates> {
                                if (isAuthenticated) {
                                    EnrollmentCandidatesScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = { navController.popBackStack() },
                                    )
                                }
                            }

                            composable<Route.AddContact> { backStackEntry ->
                                if (isAuthenticated) {
                                    val route = backStackEntry.toRoute<Route.AddContact>()
                                    AddContactScreen(
                                        viewModel = koinViewModel(),
                                        connectRequestViewModel = koinViewModel(),
                                        onOpenContact = openContact,
                                        identityOnly = route.identityOnly,
                                        onBack = { navController.popBackStack() },
                                        onOpenConversation = { conversationId ->
                                            navController.selectConversationOnChatList(conversationId)
                                            openChats()
                                        },
                                    )
                                }
                            }

                            paneDestination<Route.ContactBookDetail>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    val close = LocalPaneClose.current
                                    ContactDetailScreen(
                                        viewModel = koinViewModel(),
                                        connectRequestViewModel = koinViewModel(),
                                        onBack = close,
                                        onDeleted = {
                                            // The deleted contact may have been the search's only
                                            // match — clear the query so the contact book shows the
                                            // full list instead of a stale empty "no results" (#876).
                                            contactBookViewModel?.onAction(
                                                ContactBookUiAction.SearchChanged("")
                                            )
                                            close()
                                        },
                                        onOpenConversation = { conversationId ->
                                            navController.selectConversationOnChatList(conversationId)
                                            openChats()
                                        },
                                        onSeeAllMedia = { conversationId ->
                                            navController.navigate(Route.ConversationMedia(conversationId))
                                        },
                                        onStartCall = if (callsAvailable) { odinId, video -> peerCallStarter?.start(odinId, video) } else null,
                                        onOpenContact = { uniqueId, odinId ->
                                            navController.navigate(
                                                Route.ContactBookDetail(uniqueId, odinId)
                                            ) {
                                                if (isDesktopOrWeb()) {
                                                    popUpTo<Route.ContactBookDetail> {
                                                        inclusive = true
                                                    }
                                                }
                                            }
                                        },
                                    )
                                }
                            }

                            tab<Route.ChatList>(tabRoot) { backStackEntry ->
                                if (isAuthenticated) {
                                    val conversationListViewModel: ConversationListViewModel =
                                        koinViewModel()
                                    val pendingConversationId by backStackEntry.savedStateHandle.getStateFlow<String?>(
                                        "pendingConversationId", null
                                    ).collectAsStateWithLifecycle()
                                    val pendingScrollToBottom by backStackEntry.savedStateHandle.getStateFlow(
                                        "pendingScrollToBottom", false
                                    ).collectAsStateWithLifecycle()
                                    val pendingScrollToMessageId by backStackEntry.savedStateHandle.getStateFlow<String?>(
                                        "pendingScrollToMessageId", null
                                    ).collectAsStateWithLifecycle()
                                    val pendingFromShareIntent by backStackEntry.savedStateHandle.getStateFlow(
                                        "pendingFromShareIntent", false
                                    ).collectAsStateWithLifecycle()
                                    LaunchedEffect(pendingConversationId) {
                                        pendingConversationId?.let { idStr ->
                                            Uuid.parseOrNull(idStr)?.let {
                                                Logger.i(tag = "AppNavHost") {
                                                    "ChatList observed pendingConversationId=$idStr, calling selectConversation"
                                                }
                                                conversationListViewModel.selectConversation(
                                                    it,
                                                    messageId = pendingScrollToMessageId?.let { m -> Uuid.parseOrNull(m) },
                                                    scrollToBottom = pendingScrollToBottom,
                                                    // Only a share-intent navigation may auto-send the
                                                    // pending share descriptor (processPendingSharedContent).
                                                    trigger = if (pendingFromShareIntent) {
                                                        ConversationLoadTrigger.ShareIntent
                                                    } else {
                                                        ConversationLoadTrigger.Navigation
                                                    },
                                                )
                                                backStackEntry.savedStateHandle["pendingConversationId"] =
                                                    null
                                                backStackEntry.savedStateHandle["pendingScrollToBottom"] =
                                                    false
                                                backStackEntry.savedStateHandle["pendingScrollToMessageId"] =
                                                    null
                                                backStackEntry.savedStateHandle["pendingFromShareIntent"] =
                                                    false
                                            }
                                        }
                                    }
                                    val showArchivedRequested by backStackEntry.savedStateHandle
                                        .getStateFlow(SHOW_ARCHIVED_KEY, false)
                                        .collectAsStateWithLifecycle()
                                    LaunchedEffect(showArchivedRequested) {
                                        if (showArchivedRequested) {
                                            conversationListViewModel.onAction(
                                                ConversationListUiAction.ShowArchivedMessagesClicked
                                            )
                                            backStackEntry.savedStateHandle[SHOW_ARCHIVED_KEY] = false
                                        }
                                    }
                                    val sendFilePath by backStackEntry.savedStateHandle
                                        .getStateFlow<String?>(SEND_FILE_PATH_KEY, null)
                                        .collectAsStateWithLifecycle()
                                    LaunchedEffect(sendFilePath) {
                                        val path = sendFilePath ?: return@LaunchedEffect
                                        val name = backStackEntry.savedStateHandle.get<String>(SEND_FILE_NAME_KEY).orEmpty()
                                        conversationListViewModel.onAction(ConversationListUiAction.ChooseChatForFile(path, name))
                                        backStackEntry.savedStateHandle[SEND_FILE_PATH_KEY] = null
                                    }
                                    var pendingContactCard by rememberSaveable(
                                        stateSaver = ContactCardDescriptorSaver,
                                    ) { mutableStateOf<ContactCardDescriptor?>(null) }
                                    var pendingContactCardSaved by rememberSaveable {
                                        mutableStateOf(false)
                                    }
                                    var savedContact by remember {
                                        mutableStateOf<Pair<String, Uuid?>?>(null)
                                    }
                                    savedContact?.let { (savedName, savedId) ->
                                        val message = stringResource(
                                            MR.string.chat_contact_card_saved_body,
                                            savedName,
                                        )
                                        val open = stringResource(MR.string.chat_contact_card_saved_open)
                                        LaunchedEffect(savedContact) {
                                            val result = snackbarHostState.showSnackbar(
                                                message = message,
                                                actionLabel = if (savedId != null) open else null,
                                                duration = SnackbarDuration.Short,
                                            )
                                            if (result == SnackbarResult.ActionPerformed && savedId != null) {
                                                navController.navigate(
                                                    Route.ContactBookDetail(savedId.toString(), null)
                                                )
                                            }
                                            savedContact = null
                                        }
                                    }
                                    ContactCardSaveHost(
                                        descriptor = pendingContactCard,
                                        alreadySaved = pendingContactCardSaved,
                                        onDismiss = { pendingContactCard = null },
                                        onOpenContact = { uniqueId, odinId ->
                                            navController.navigate(
                                                Route.ContactBookDetail(uniqueId.toString(), odinId)
                                            )
                                        },
                                        onSaved = { name, uniqueId -> savedContact = name to uniqueId },
                                    )
                                    val connectRequestViewModel: ConnectRequestViewModel = koinViewModel()
                                    // Where Settings shows as a pane, the banner opens it on Account; elsewhere the Account page
                                    // The list and the open conversation share this route, so one banner covers both
                                    // Read here: a width the NavHost builder captures rebuilds the graph, and the back stack, on a resize.
                                    val settingsIsPane = isDesktopOrWeb() && isExpandedLayout()
                                    StorageFullHost(onOpenAccount = {
                                        if (settingsIsPane) {
                                            SettingsPaneRequest.open(SettingsCategory.Account)
                                            navController.navigate(Route.Settings)
                                        } else {
                                            navController.navigate(Route.AccountSettings)
                                        }
                                    }) {
                                        var inviteFrom by rememberSaveable { mutableStateOf<String?>(null) }
                                        inviteFrom?.let { InviteFriendSheet(identity = it, onDismiss = { inviteFrom = null }) }
                                        DriveSyncPromptHost {
                                            ConversationListScreen(
                                                viewModel = conversationListViewModel,
                                                archivedConversationsViewModel = koinViewModel(),
                                                extendPermissionViewModel = koinViewModel(),
                                                onOpenConnectRequest = {
                                                    connectRequestViewModel.onAction(
                                                        ConnectRequestAction.OpenDialogWithRecipient(it)
                                                    )
                                                },
                                                connectRequestSheet = { snackbar ->
                                                    ConnectRequestBottomSheet(connectRequestViewModel, snackbar, onOpenContact = openContact)
                                                },
                                                onNavigateBack = { navController.popBackStack() },
                                                onNavigateToSettingsScreen = {
                                                    navController.navigate(Route.Settings)
                                                },
                                                onNavigateToNewConversation = {
                                                    navController.navigate(Route.CreateConversation)
                                                },
                                                onNavigateToLiveLocationMap = {
                                                    navController.navigate(Route.LocationLive)
                                                },
                                                // Reuse the same entry the Location nav icon uses: onboarding when
                                                // the add-on isn't activated, else the dashboard (which requests
                                                // permission) — covers both "not set up" gate-fail cases.
                                                onNavigateToLocationSetup = openLocation,
                                                onNavigateToShareLocation = { conversationId ->
                                                    navController.navigate(Route.LocationShare(conversationId))
                                                },
                                                onNavigateToShareContact = { conversationId ->
                                                    navController.navigate(Route.ShareContact(conversationId))
                                                },
                                                onNavigateToContactInfo = { navController.navigateToIdentity(it) },
                                                onNavigateToConversationSettings = {
                                                    navController.navigate(Route.ConversationSettings(it))
                                                },
                                                onNavigateToGroupSettings = {
                                                    navController.navigate(Route.GroupSettings(it))
                                                },
                                                onNavigateToMessageInfo = { conversationId, messageId, fileId ->
                                                    navController.navigate(
                                                        Route.MessageInfo(
                                                            conversationId = conversationId.toString(),
                                                            messageId = messageId.toString(),
                                                            fileId = fileId.toString()
                                                        )
                                                    )
                                                },
                                                onNavigateToCropper = { requestId ->
                                                    navController.navigate(Route.Crop(requestId.toString()))
                                                },
                                                onNavigateToDrawer = { requestId ->
                                                    navController.navigate(Route.Draw(requestId.toString()))
                                                },
                                                onComposerVisibilityChanged = {
                                                    @Suppress("AssignedValueIsNeverRead")
                                                    isChatComposerOpen = it
                                                },
                                                onSaveContactCard = { card, alreadySaved ->
                                                    pendingContactCard = card
                                                    pendingContactCardSaved = alreadySaved
                                                },
                                                onOpenFileShare = { sharer, circleId ->
                                                    filesyncToDo = FilesyncUiAction.OpenFromChat(sharer, circleId)
                                                    openFilesync()
                                                },
                                                onOpenMoments = { conversationId, momentIds ->
                                                    navController.navigate(
                                                        Route.ChatMoments(conversationId.toString(), momentIds.map(Uuid::toString))
                                                    )
                                                },
                                                onInviteFriend = { inviteFrom = it },
                                                onAddContact = { navController.navigate(Route.AddContact(identityOnly = true)) },
                                                newConversationPane = { onDismiss, onConversationOpened ->
                                                    NewConversationPaneHost(
                                                        onDismiss = onDismiss,
                                                        onShowConversation = onConversationOpened,
                                                        onCreateGroup = { ids ->
                                                            // Closed before the hand-off: naming the group is
                                                            // a destination, so returning from it lands on the
                                                            // list, not a half-finished picker behind it.
                                                            onDismiss()
                                                            navController.navigate(
                                                                Route.CreateConversationGroup(ids)
                                                            )
                                                        },
                                                        onAddContact = {
                                                            navController.navigate(
                                                                Route.AddContact(identityOnly = true)
                                                            )
                                                        },
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            }

                            composable<Route.CreateConversation> {
                                if (isAuthenticated) {
                                    CreateConversationScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = { navController.popBackStack() },
                                        onShowConversation = { conversationId ->
                                            navController.selectConversationOnChatList(
                                                conversationId
                                            )
                                            navController.popBackStack(
                                                Route.CreateConversation, inclusive = true
                                            )
                                        },
                                        onShowCreateGroup = {
                                            navController.navigate(Route.CreateConversationSelectMembers)
                                        },
                                        onAddContact = {
                                            // From a chat flow: a contact is only useful with a
                                            // Homebase ID, so hide manual entry.
                                            navController.navigate(Route.AddContact(identityOnly = true))
                                        },
                                        awaitEnterTransition = { awaitEnterTransitionSettled() },
                                    )
                                }
                            }

                            composable<Route.CreateConversationSelectMembers> {
                                if (isAuthenticated) {
                                    SelectMembersScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = { navController.popBackStack() },
                                        onMembersSelected = { ids ->
                                            navController.navigate(Route.CreateConversationGroup(ids))
                                        },
                                        awaitEnterTransition = { awaitEnterTransitionSettled() },
                                    )
                                }
                            }

                            paneDestination<Route.CreateConversationGroup>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    CreateConversationGroupScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = LocalPaneClose.current,
                                        onShowConversation = { conversationId ->
                                            navController.selectConversationOnChatList(
                                                conversationId
                                            )
                                            navController.popBackStack(
                                                Route.ChatList, inclusive = false
                                            )
                                        },
                                    )
                                }
                            }

                            composable<Route.ArchivedConversations> {
                                if (isAuthenticated) {
                                    ArchivedConversationsScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = { navController.popBackStack() },
                                        onShowConversation = { conversationId ->
                                            navController.selectConversationOnChatList(
                                                conversationId
                                            )
                                            navController.popBackStack(
                                                Route.ArchivedConversations, inclusive = true
                                            )
                                        },
                                        onNavigateToConversationSettings = { conversationId ->
                                            navController.navigate(
                                                Route.ConversationSettings(
                                                    conversationId
                                                )
                                            )
                                        },
                                        onNavigateToGroupSettings = { conversationId ->
                                            navController.navigate(
                                                Route.GroupSettings(
                                                    conversationId
                                                )
                                            )
                                        },
                                    )
                                }
                            }

                            composable<Route.MessageInfo> {
                                if (isAuthenticated) {
                                    MessageInfoScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = { navController.popBackStack() },
                                    )
                                }
                            }

                            paneDestination<Route.Crop>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    CropScreen(
                                        viewModel = koinViewModel(),
                                        onEvent = { _ ->
                                            // The result bus delivers cropped bytes to the
                                            // caller; the screen just pops on any event.
                                            navController.popBackStack()
                                        },
                                    )
                                }
                            }

                            composable<Route.Draw> {
                                if (isAuthenticated) {
                                    DrawScreen(
                                        viewModel = koinViewModel(),
                                        onEvent = { _ ->
                                            navController.popBackStack()
                                        },
                                    )
                                }
                            }

                            paneDestination<Route.ConversationSettings>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    ConversationSettingsScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = LocalPaneClose.current,
                                        onSeeAllMedia = { conversationId ->
                                            navController.navigate(Route.ConversationMedia(conversationId))
                                        },
                                        onOpenConversation = { conversationId ->
                                            navController.selectConversationOnChatList(conversationId)
                                            openChats()
                                        },
                                        onNavigateToLiveLocationMap = {
                                            navController.navigate(Route.LocationLive)
                                        },
                                    )
                                }
                            }

                            composable<Route.ConversationMedia> { backStackEntry ->
                                if (isAuthenticated) {
                                    val route = backStackEntry.toRoute<Route.ConversationMedia>()
                                    ConversationMediaScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = { navController.popBackStack() },
                                        onNavigateToMessage = { messageId ->
                                            Uuid.parseOrNull(route.conversationId)?.let { convId ->
                                                navController.selectConversationOnChatList(
                                                    convId, messageId = messageId
                                                )
                                                navController.popBackStack(
                                                    Route.ChatList, inclusive = false
                                                )
                                            }
                                        },
                                    )
                                }
                            }

                            paneDestination<Route.GroupSettings>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    val connectRequestViewModel: ConnectRequestViewModel = koinViewModel()
                                    GroupSettingsScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = LocalPaneClose.current,
                                        onShowContactInfo = { navController.navigateToIdentity(it) },
                                        onAddMembers = {
                                            navController.navigate(Route.GroupAddMembers(it))
                                        },
                                        onEditGroup = {
                                            navController.navigate(Route.GroupEdit(it))
                                        },
                                        // Same destination the 1:1 settings screen uses —
                                        // ConversationMedia is keyed by conversationId only,
                                        // so it needs no group-specific handling (#1157).
                                        onSeeAllMedia = { conversationId ->
                                            navController.navigate(Route.ConversationMedia(conversationId))
                                        },
                                        onOpenConnectRequest = {
                                            connectRequestViewModel.onAction(ConnectRequestAction.OpenDialogWithRecipient(it))
                                        },
                                        connectRequestSheet = { snackbar ->
                                            ConnectRequestBottomSheet(
                                                connectRequestViewModel,
                                                snackbar,
                                                onOpenContact = openContact,
                                                onNavigateToConversation = { conversationId ->
                                                    navController.selectConversationOnChatList(conversationId)
                                                    openChats()
                                                },
                                            )
                                        },
                                    )
                                }
                            }

                            composable<Route.GroupAddMembers> {
                                if (isAuthenticated) {
                                    AddGroupMembersScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = { navController.popBackStack() },
                                    )
                                }
                            }

                            composable<Route.GroupEdit> {
                                if (isAuthenticated) {
                                    EditConversationGroupScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = { navController.popBackStack() },
                                    )
                                }
                            }

                            composable<Route.Examples> {
                                if (isAuthenticated) {
                                    RichTextExample()
                                }
                            }

                            paneDestination<Route.Settings>(
                                onDismiss = { navController.popBackStack() },
                                paneContent = {
                                    if (isAuthenticated) {
                                        SettingsPaneHost(
                                            onDismiss = LocalPaneClose.current,
                                            actions = SettingsPaneActions(
                                                appsPageLinks = appsPageLinks,
                                                onNavigateToCropper = { requestId, square ->
                                                    navController.navigate(
                                                        Route.Crop(
                                                            requestId.toString(),
                                                            lockedAspect = "square".takeIf { square },
                                                        )
                                                    )
                                                },
                                                onNavigateToDeveloperMenu = {
                                                    navController.navigate(Route.DeveloperMenu)
                                                },
                                                onNavigateToDefragmenter = {
                                                    navController.navigate(Route.Defragmenter)
                                                },
                                            ),
                                            profileCardEnabled = profileCardEnabled,
                                            emailMailboxMode = emailMailboxMode,
                                        )
                                    }
                                },
                            ) {
                                if (isAuthenticated) {
                                    // Pre-warms the card page; its host lives as long as this entry.
                                    if (profileCardEnabled) {
                                        val cardViewModel: ProfileCardViewModel = koinViewModel()
                                        StartCardHostWhenSettled(cardViewModel)
                                        // The card's write runs on after the editor closed: a refusal asks here.
                                        cardViewModel.permission?.let { ExtendPermissionDialog(viewModel = it) }
                                    }
                                    SettingsScreen(
                                        viewModel = koinViewModel(),
                                        actions = SettingsActions(
                                            onBack = LocalPaneClose.current,
                                            onSecurity = {
                                                navController.navigate(Route.SecuritySettings())
                                            },
                                            onApps = {
                                                navController.navigate(Route.AppsSettings)
                                            },
                                            onNotifications = {
                                                navController.navigate(Route.NotificationSettings)
                                            },
                                            onAppearance = {
                                                navController.navigate(Route.AppearanceSettings)
                                            },
                                            onMedia = {
                                                navController.navigate(Route.MediaSettings)
                                            },
                                            onKeyboard = {
                                                navController.navigate(Route.KeyboardSettings)
                                            },
                                            onStorage = {
                                                navController.navigate(Route.StorageSettings)
                                            },
                                            onAccount = {
                                                navController.navigate(Route.AccountSettings)
                                            },
                                            onHelp = {
                                                navController.navigate(Route.Help)
                                            },
                                            onProfileEdit = {
                                                navController.navigate(Route.ProfileCardEditor())
                                            },
                                            onProfileAvatarEdit = {
                                                navController.navigate(Route.ProfileAvatarEdit)
                                            },
                                            onProfileCard = {
                                                navController.navigate(Route.ProfileCard())
                                            }.takeIf { profileCardEnabled },
                                        ),
                                    )
                                }
                            }

                            paneDestination<Route.ProfileCard>(onDismiss = { navController.popBackStack() }) { entry ->
                                if (isAuthenticated) {
                                    ProfileCardScreen(
                                        viewModel = koinViewModel(
                                            viewModelStoreOwner = rememberCardHostOwner(navController, entry),
                                        ),
                                        onBack = { navController.popBackStack() },
                                        onEdit = { navController.navigate(Route.ProfileCardEditor()) },
                                        onChangeDesign = { navController.navigate(Route.ProfileCardEditor(design = true)) },
                                        sentCard = entry.toRoute<Route.ProfileCard>().let { r -> SentCard(r.sentCircleId).takeIf { r.sentCard } },
                                    )
                                }
                            }

                            scoped<Route.ProfileCardViewer> { entry ->
                                if (isAuthenticated) {
                                    val route = entry.toRoute<Route.ProfileCardViewer>()
                                    CardViewerScreen(
                                        viewModel = koinViewModel { parametersOf(route.odinId, SentCard(route.sentCircleId, route.sentCardId?.let(Uuid::parseOrNull))) },
                                        // Gone after process death; the card then opens without it.
                                        picture = openedCardPicture?.takeIf { it.fileId.toString() == route.pictureFileId },
                                        onBack = { if (navController.currentBackStackEntry == entry) navController.popBackStack() },
                                        onOpenConversation = { conversationId ->
                                            navController.selectConversationOnChatList(conversationId)
                                            openChats()
                                        },
                                    )
                                }
                            }

                            paneDestination<Route.ProfileCardEditor>(onDismiss = { navController.popBackStack() }) { entry ->
                                if (isAuthenticated) {
                                    val route = entry.toRoute<Route.ProfileCardEditor>()
                                    ProfileCardEditorScreen(
                                        viewModel = koinViewModel(
                                            viewModelStoreOwner = rememberCardHostOwner(navController, entry),
                                        ),
                                        avatarViewModel = koinViewModel(),
                                        onBack = { navController.popBackStack() },
                                        onNavigateToCropper = { requestId, square ->
                                            navController.navigate(Route.Crop(requestId.toString(), lockedAspect = "square".takeIf { square }))
                                        },
                                        cardsEnabled = profileCardEnabled,
                                        openDesign = route.design,
                                    )
                                }
                            }

                            paneDestination<Route.ProfileAvatarEdit>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    ProfileAvatarEditScreen(
                                        viewModel = koinViewModel(),
                                        onBack = { navController.popBackStack() },
                                        onNavigateToCropper = { requestId ->
                                            navController.navigate(
                                                Route.Crop(requestId.toString(), lockedAspect = "square")
                                            )
                                        },
                                    )
                                }
                            }

                            scoped<Route.ChatMoments> { entry ->
                                if (isAuthenticated) {
                                    val route = entry.toRoute<Route.ChatMoments>()
                                    ChatMomentsHost(navController, route.conversationId, entry) { chatMoments ->
                                        ChatMomentsScreen(
                                            viewModel = chatMoments,
                                            initialMomentIds = route.momentIds.mapNotNull(Uuid::parseOrNull),
                                            // Only while on top: a second Back during the fade would pop past the chat.
                                            onNavigateBack = { if (navController.currentBackStackEntry == entry) navController.popBackStack() },
                                            onOpenMoment = { id, payloadKey ->
                                                if (navController.currentBackStackEntry == entry) {
                                                    navController.navigate(Route.ChatMomentDetail(route.conversationId, id, payloadKey))
                                                }
                                            },
                                        )
                                    }
                                }
                            }

                            scoped<Route.ChatMomentDetail> { entry ->
                                if (isAuthenticated) {
                                    val route = entry.toRoute<Route.ChatMomentDetail>()
                                    // The list below shares its feed.
                                    val feedEntry = remember(entry) {
                                        navController.currentBackStack.value.lastOrNull { it.destination.hasRoute(Route.ChatMoments::class) } ?: entry
                                    }
                                    // Only while on top: a second Back during the pop would fall through past the list.
                                    val back = { if (navController.currentBackStackEntry == entry) navController.popBackStack() }
                                    ChatMomentsHost(navController, route.conversationId, feedEntry) { chatMoments ->
                                        MomentDetailPager(
                                            initialMomentId = Uuid.parse(route.momentId),
                                            initialPayloadKey = route.initialPayloadKey,
                                            momentsSource = chatMoments.source,
                                            onNavigateBack = { back() },
                                        )
                                    }
                                }
                            }

                            tab<Route.Location>(tabRoot) {
                                if (locationViewModel != null) {
                                    val locationSignIn = rememberSignInAgainLauncher(locationViewModel.setUp)
                                    MiniAppGateHost(
                                        gate = locationViewModel.gate,
                                        appLabel = LOCATION_MINI_APP.label,
                                        browser = locationSignIn,
                                        setUp = {
                                            LocationOnboardingScreen(
                                                viewModel = locationViewModel,
                                                signIn = locationSignIn,
                                                onNavigateBack = { navController.popBackStack() },
                                            )
                                        },
                                    ) {
                                        LocationScreen(
                                            viewModel = locationViewModel,
                                            onOpenEmergency = { navController.navigate(Route.LocationEmergency) },
                                            onOpenHistoryOverview = {
                                                navController.navigate(Route.LocationHistoryOverview)
                                            },
                                            onOpenLiveSharing = { navController.navigate(Route.LocationLiveSharing) },
                                            onOpenSettings = { navController.navigate(Route.LocationSettings) },
                                        )
                                    }
                                }
                            }

                            // The four detail screens share the home's LocationViewModel instance: a
                            // koinViewModel() here would build a second VM with its own verify loop.
                            composable<Route.LocationEmergency> {
                                if (locationViewModel != null) {
                                    LocationEmergencyScreen(
                                        viewModel = locationViewModel,
                                        onNavigateBack = { navController.popBackStack() },
                                        onManageEmergencyAccess = {
                                            navController.navigate(Route.LocationEmergencyContactAdd)
                                        },
                                    )
                                }
                            }

                            scoped<Route.LocationHistoryOverview> {
                                if (locationViewModel != null) {
                                    LocationHistoryOverviewScreen(
                                        viewModel = locationViewModel,
                                        onNavigateBack = { navController.popBackStack() },
                                        onOpenHistory = { navController.navigate(Route.LocationHistory) },
                                        onOpenDevice = { deviceId ->
                                            navController.navigate(
                                                Route.LocationFindDevice(deviceId.toString())
                                            )
                                        },
                                        onOpenSettings = { navController.navigate(Route.LocationSettings) },
                                    )
                                }
                            }

                            composable<Route.LocationLiveSharing> {
                                if (locationViewModel != null) {
                                    LocationLiveSharingScreen(
                                        viewModel = locationViewModel,
                                        onNavigateBack = { navController.popBackStack() },
                                        onOpenLiveMap = { navController.navigate(Route.LocationLive) },
                                        onOpenChats = { navController.openApp(Route.ChatList) },
                                    )
                                }
                            }

                            composable<Route.LocationSettings> {
                                if (locationViewModel != null) {
                                    LocationSettingsScreen(
                                        viewModel = locationViewModel,
                                        onNavigateBack = { navController.popBackStack() },
                                    )
                                }
                            }

                            composable<Route.LocationEmergencyContactAdd> {
                                if (isAuthenticated) {
                                    EmergencyContactPickerScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = { navController.popBackStack() },
                                    )
                                }
                            }

                            composable<Route.LocationHistory> {
                                if (isAuthenticated) {
                                    LocationHistoryScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = { navController.popBackStack() },
                                        // Empty-day "turn on location tracking" link → the history
                                        // overview, where the tracking toggle lives.
                                        onOpenTrackingToggle = {
                                            navController.navigate(Route.LocationHistoryOverview) {
                                                launchSingleTop = true
                                                popUpTo(Route.LocationHistoryOverview) { inclusive = false }
                                            }
                                        },
                                    )
                                }
                            }

                            composable<Route.LocationPeerHistory> { backStackEntry ->
                                if (isAuthenticated) {
                                    val route = backStackEntry.toRoute<Route.LocationPeerHistory>()
                                    LocationHistoryScreen(
                                        // key: a fresh VM per peer (initial day + traces come from
                                        // that peer's retrieved data, resolved at construction).
                                        viewModel = koinViewModel(
                                            key = route.peerDomain,
                                            parameters = {
                                                org.koin.core.parameter.parametersOf(route.peerDomain)
                                            },
                                        ),
                                        onNavigateBack = { navController.popBackStack() },
                                        subjectName = route.peerName,
                                        allowDelete = false,
                                    )
                                }
                            }

                            composable<Route.LocationLive> {
                                if (isAuthenticated) {
                                    LiveLocationScreen(
                                        viewModel = koinViewModel(),
                                        onNavigateBack = { navController.popBackStack() },
                                        // Maps-off CTA → location/maps setup (Route.Location when
                                        // activated, else onboarding), reusing the shared nav lambda.
                                        onOpenSetup = openLocation,
                                    )
                                }
                            }

                            composable<Route.LocationShare> { backStackEntry ->
                                if (isAuthenticated) {
                                    val route = backStackEntry.toRoute<Route.LocationShare>()
                                    ShareLocationScreen(
                                        viewModel = koinViewModel(
                                            key = route.conversationId,
                                            parameters = {
                                                org.koin.core.parameter.parametersOf(
                                                    Uuid.parse(route.conversationId)
                                                )
                                            },
                                        ),
                                        onNavigateBack = { navController.popBackStack() },
                                        // Maps-off / enable-location CTA → location setup (dashboard or
                                        // onboarding), reusing the shared nav lambda.
                                        onOpenSetup = openLocation,
                                    )
                                }
                            }

                            composable<Route.ShareContact> { backStackEntry ->
                                if (isAuthenticated) {
                                    val route = backStackEntry.toRoute<Route.ShareContact>()
                                    ShareContactPickerScreen(
                                        viewModel = koinViewModel(
                                            key = route.conversationId,
                                            parameters = {
                                                org.koin.core.parameter.parametersOf(
                                                    Uuid.parse(route.conversationId)
                                                )
                                            },
                                        ),
                                        onNavigateBack = { navController.popBackStack() },
                                    )
                                }
                            }

                            composable<Route.LocationFindDevice> { backStackEntry ->
                                if (isAuthenticated) {
                                    val route = backStackEntry.toRoute<Route.LocationFindDevice>()
                                    FindDeviceScreen(
                                        viewModel = koinViewModel(
                                            key = route.deviceId ?: "picker",
                                            parameters = {
                                                org.koin.core.parameter.parametersOf(
                                                    route.deviceId?.let { Uuid.parse(it) }
                                                )
                                            },
                                        ),
                                        onNavigateBack = { navController.popBackStack() },
                                        onOpenDevice = { deviceId ->
                                            navController.navigate(
                                                Route.LocationFindDevice(deviceId.toString())
                                            )
                                        },
                                    )
                                }
                            }

                            paneDestination<Route.NotificationSettings>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    NotificationSettingsScreen(
                                        viewModel = koinViewModel(),
                                        onBackClick = { navController.popBackStack() })
                                }
                            }

                            paneDestination<Route.AppearanceSettings>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    AppearanceSettingsScreen(
                                        viewModel = koinViewModel(),
                                        onBackClick = { navController.popBackStack() })
                                }
                            }

                            tab<Route.Vault>(tabRoot) {
                                if (vaultViewModel != null) {
                                    MiniAppGateHost(
                                        gate = vaultViewModel.gate,
                                        appLabel = MR.string.vault_label,
                                        browser = rememberSignInAgainLauncher(vaultViewModel.setUp),
                                        setUp = { VaultOnboardingScreen(viewModel = vaultViewModel) },
                                    ) {
                                        VaultScreen(
                                            viewModel = vaultViewModel,
                                            onNavigateToSettings = { navController.navigate(AppsPage.Vault.route) },
                                            onNavigateToChats = openChats,
                                            onNavigateToNoteEditor = { sectionId, entryId ->
                                                navController.navigate(Route.VaultNoteEditor(sectionId, entryId))
                                            },
                                            onNavigateToWebDrop = openWebDrop,
                                            onNavigateToCropper = { requestId ->
                                                navController.navigate(Route.Crop(requestId.toString()))
                                            },
                                            onNavigateToDrawer = { requestId ->
                                                navController.navigate(Route.Draw(requestId.toString()))
                                            },
                                        )
                                    }
                                }
                            }

                            tab<Route.WebDrop>(tabRoot) {
                                if (isAuthenticated) {
                                    val webDropViewModel: WebDropViewModel = koinViewModel()
                                    val webDropLifecycle = LocalLifecycleOwner.current
                                    LaunchedEffect(webDropViewModel, webDropLifecycle) {
                                        webDropLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                                            webDropViewModel.receiveSharedFiles()
                                        }
                                    }
                                    MiniAppGateHost(
                                        gate = webDropViewModel.gate,
                                        appLabel = MR.string.webdrop_label,
                                        browser = rememberSignInAgainLauncher(webDropViewModel.setUp),
                                        setUp = {
                                            WebDropOnboardingScreen(viewModel = webDropViewModel)
                                            LaunchedEffect(Unit) {
                                                webDropViewModel.events.collect { event ->
                                                    if (event is WebDropUiEvent.CloseOnboarding) navController.popBackStack()
                                                }
                                            }
                                        },
                                    ) {
                                        WebDropScreen(viewModel = webDropViewModel)
                                    }
                                }
                            }

                            tab<Route.Homepage>(tabRoot) {
                                if (isAuthenticated) {
                                    val homepageGate: MiniAppGate = koinInject(HomepageAppQualifier)
                                    val homepageSetUp: AppSetUp = koinInject(HomepageAppQualifier)
                                    val owner = koinInject<OwnerSessionRepository>().user.collectAsStateWithLifecycle().value
                                    val homepageSignIn = rememberSignInAgainLauncher(homepageSetUp)
                                    MiniAppGateHost(
                                        gate = homepageGate,
                                        appLabel = MR.string.homepage_label,
                                        browser = homepageSignIn,
                                        setUp = {
                                            AppSetUpScreen(
                                                HOMEPAGE_MINI_APP, Icons.Outlined.Language, homepageSetUp, homepageSignIn, homepageGate,
                                                title = stringResource(MR.string.homepage_onboarding_title),
                                                body = stringResource(MR.string.homepage_onboarding_body),
                                                button = MR.string.login_sign_in_button,
                                                onDismiss = { navController.popBackStack() },
                                            )
                                        },
                                    ) { access ->
                                        val homepageViewModel = identityViewModels.identityViewModel<HomepageViewModel>() ?: return@MiniAppGateHost
                                        LaunchedEffect(homepageViewModel, access.granted) { homepageViewModel.open() }
                                        HomepageScreen(
                                            viewModel = homepageViewModel,
                                            // Without view=site the site sends its signed-in owner to the console
                                            onOpenSite = { owner?.let { uriHandler.openUrl("https://${it.odinId.domainName}/?view=site") } },
                                            onLeave = { navController.popBackStack() },
                                        )
                                    }
                                }
                            }

                            tab<Route.Photobase>(tabRoot) {
                                if (isAuthenticated) {
                                    PhotobaseSetupGate(onDismiss = { navController.popBackStack() }) {
                                        PhotoGalleryScreen(
                                            viewModel = koinViewModel(),
                                            onOpenSettings = { navController.navigate(AppsPage.Photobase.route) },
                                            backupIndicator = { PhotobaseBackupIndicator { navController.navigate(Route.PhotoBackupStatus) } },
                                            onOpenLibrary = { navController.navigate(Route.PhotoLibrary) },
                                            drops = koinInject(),
                                            folderImport = koinInject(),
                                            backupPausedForPermissions = photoBackupPausedForPermissions(),
                                            momentShare = koinViewModel(),
                                        )
                                    }
                                }
                            }

                            tab<Route.Filesync>(tabRoot) {
                                if (isAuthenticated) {
                                    FilesyncSetupGate(onDismiss = { navController.popBackStack() }) { filesyncViewModel, _ ->
                                        LaunchedEffect(filesyncToDo) {
                                            filesyncToDo?.let(filesyncViewModel::onAction)
                                            filesyncToDo = null
                                        }
                                        ProvidePeopleNames {
                                            FilesyncScreen(
                                                viewModel = filesyncViewModel,
                                                places = filesyncPlaces,
                                                onOpenWebDrop = openWebDrop,
                                                onSendToChat = { path, name ->
                                                    if (navController.sendFileOnChatList(path, name)) openChats()
                                                },
                                            )
                                        }
                                    }
                                }
                            }

                            scoped<Route.FilesyncSetup> {
                                FilesyncSetupGate(onDismiss = { navController.popBackStack() }, onBack = { navController.popBackStack() }) { filesyncViewModel, gate ->
                                    // Asked from a file: its Set up stays until the grant it needs is there.
                                    if (gate.granted) {
                                        LaunchedEffect(Unit) { navController.popBackStack<Route.FilesyncSetup>(inclusive = true) }
                                    } else {
                                        FilesyncOnboardingScreen(filesyncViewModel, onDismiss = { navController.popBackStack() })
                                    }
                                }
                            }

                            scoped<Route.OpenedFile> { entry ->
                                val route = entry.toRoute<Route.OpenedFile>()
                                ProvidePeopleNames { OpenedFileScreen(
                                    viewModel = koinViewModel(
                                        key = route.path,
                                        parameters = { parametersOf(OpenedFileRequest(route.path, route.name, route.mimeType, route.sizeBytes)) },
                                    ),
                                    onBack = { navController.popBackStack() },
                                    onSignIn = { navController.navigate(Route.Login) { popUpTo(0) { inclusive = true } } },
                                    onSetUpFilesync = { navController.navigate(Route.FilesyncSetup) { launchSingleTop = true } },
                                    onShowInFilesync = { path ->
                                        filesyncToDo = FilesyncUiAction.OpenFolder(path)
                                        openFilesync()
                                    },
                                ) }
                            }

                            scoped<Route.FilesyncTrash> {
                                if (isAuthenticated) DriveSignedIn(onNeedsSetUp = { navController.popBackStack() }) {
                                    ProvidePeopleNames {
                                        FilesyncTrashScreen(viewModel = koinViewModel(), places = filesyncPlaces, onBack = { navController.popBackStack() })
                                    }
                                }
                            }

                            scoped<Route.FilesyncRecent> {
                                if (isAuthenticated) DriveSignedIn(onNeedsSetUp = { navController.popBackStack() }) {
                                    ProvidePeopleNames {
                                        FilesyncRecentScreen(
                                            viewModel = koinViewModel(),
                                            places = filesyncPlaces,
                                            onBack = { navController.popBackStack() },
                                            onOpenWebDrop = openWebDrop,
                                            onSendToChat = { path, name -> if (navController.sendFileOnChatList(path, name)) openChats() },
                                        )
                                    }
                                }
                            }

                            tab<Route.Email>(tabRoot) {
                                if (emailViewModel != null) {
                                    val emailSetupViewModel: EmailSetupViewModel = koinViewModel()
                                    val email: @Composable (Boolean) -> Unit = { installed ->
                                        EmailScreen(
                                            viewModel = emailViewModel,
                                            setupViewModel = emailSetupViewModel,
                                            installed = installed,
                                            onNavigateBack = { navController.popBackStack() },
                                            onNavigateToSecrets = { navController.navigate(Route.EmailSecrets) },
                                            onNavigateToThunderbirdSetup = { navController.navigate(Route.EmailThunderbirdSetup) },
                                        )
                                    }
                                    MiniAppGateHost(
                                        gate = emailViewModel.gate,
                                        appLabel = MR.string.email_label,
                                        browser = rememberSignInAgainLauncher(emailViewModel.setUp),
                                        setUp = { email(false) },
                                    ) { email(true) }
                                }
                            }

                            composable<Route.EmailThunderbirdSetup> {
                                // Its calls go out on Email's own sign-in: with none, back to Email's screen and its Set up; one
                                // still being read shows nothing yet.
                                if (isAuthenticated && emailNeedsSetUp) LaunchedEffect(Unit) { navController.popBackStack() }
                                if (isAuthenticated && emailSignedIn) {
                                    EmailBiometricGate {
                                        EmailThunderbirdSetupScreen(
                                            viewModel = koinViewModel(),
                                            onBackClick = { navController.popBackStack() },
                                        )
                                    }
                                }
                            }

                            composable<Route.EmailSecrets> {
                                // Its calls go out on Email's own sign-in: with none, back to Email's screen and its Set up; one
                                // still being read shows nothing yet.
                                if (isAuthenticated && emailNeedsSetUp) LaunchedEffect(Unit) { navController.popBackStack() }
                                if (isAuthenticated && emailSignedIn) {
                                    EmailBiometricGate {
                                        EmailSecretsScreen(
                                            viewModel = koinViewModel(),
                                            onBackClick = { navController.popBackStack() },
                                        )
                                    }
                                }
                            }

                            paneDestination<Route.EmailModeSwitch>(onDismiss = { navController.popBackStack() }) {
                                // As the secrets screen: the mode is set on Email's own sign-in.
                                if (emailNeedsSetUp) LaunchedEffect(Unit) { navController.popBackStack() }
                                if (emailViewModel != null && emailSignedIn) {
                                    EmailModeSwitchScreen(
                                        viewModel = koinViewModel(),
                                        status = emailUiState?.serverStatus,
                                        onBackClick = { navController.popBackStack() },
                                        onSwitched = {
                                            emailViewModel.onAction(EmailUiAction.RefreshStatusClicked)
                                            navController.popBackStack()
                                        },
                                    )
                                }
                            }

                            composable<Route.PhotoBackupKeepOpen> {
                                if (isAuthenticated) {
                                    KeepOpenBackupScreen(viewModel = koinViewModel(), onDone = { navController.popBackStack() })
                                }
                            }

                            composable<Route.PhotoBackupStatus> {
                                if (isAuthenticated) {
                                    BackupStatusScreen(
                                        viewModel = koinViewModel(),
                                        onBack = { navController.popBackStack() },
                                        onOpenKeepOpen = { navController.navigate(Route.PhotoBackupKeepOpen) { launchSingleTop = true } },
                                        banner = { PhotosSetUpBanner() },
                                    )
                                }
                            }

                            composable<Route.PhotoLibrary> {
                                if (isAuthenticated) {
                                    PhotoLibraryScreen(
                                        viewModel = koinViewModel(),
                                        onOpen = { navController.navigate(Route.PhotoGalleryView(it.key)) },
                                        onOpenMoments = { navController.navigate(Route.PhotoMomentAlbums) },
                                        onBack = { navController.popBackStack() },
                                    )
                                }
                            }

                            composable<Route.PhotoMomentAlbums> {
                                if (isAuthenticated) {
                                    MomentAlbumsScreen(
                                        viewModel = koinViewModel(),
                                        onOpen = { navController.navigate(Route.PhotoGalleryView(it.key)) },
                                        onBack = { navController.popBackStack() },
                                    )
                                }
                            }

                            composable<Route.PhotoGalleryView> { backStackEntry ->
                                val gallery = PhotoGallery.ofKey(backStackEntry.toRoute<Route.PhotoGalleryView>().key)
                                // A key no gallery has, from older saved navigation: nothing to show, so leave.
                                if (gallery == null) LaunchedEffect(Unit) { navController.popBackStack() }
                                if (isAuthenticated && gallery != null) {
                                    PhotoGalleryScreen(
                                        viewModel = koinViewModel(parameters = { parametersOf(gallery) }),
                                        onOpenSettings = null,
                                        backupIndicator = {},
                                        onBack = { navController.popBackStack() },
                                        momentShare = koinViewModel(),
                                    )
                                }
                            }

                            composable<Route.VaultEntryDetail> { _ ->
                                if (isAuthenticated) {
                                    LaunchedEffect(Unit) { navController.popBackStack() }
                                }
                            }

                            composable<Route.VaultNoteEditor> { backStackEntry ->
                                if (isAuthenticated) {
                                    val route = backStackEntry.toRoute<Route.VaultNoteEditor>()
                                    val sectionUuid = route.sectionId?.let { Uuid.parse(it) }
                                    val entryUuid = route.entryId?.let { Uuid.parse(it) }
                                    val noteViewModel: VaultNoteEditorViewModel = koinViewModel {
                                        parametersOf(sectionUuid, entryUuid)
                                    }
                                    VaultNoteEditorScreen(
                                        viewModel = noteViewModel,
                                        onBackClick = { navController.popBackStack() },
                                        onShareFile = { filePath ->
                                            uriHandler.shareFile(Path(filePath))
                                        },
                                    )
                                }
                            }

                            paneDestination<Route.Help>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    HelpScreen(
                                        viewModel = koinViewModel(),
                                        onBackClick = { navController.popBackStack() },
                                        onNavigateToDeveloperMenu = {
                                            navController.navigate(Route.DeveloperMenu)
                                        },
                                    )
                                }
                            }

                            paneDestination<Route.DeveloperMenu>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    DeveloperMenuScreen(
                                        viewModel = koinViewModel(),
                                        onBackClick = { navController.popBackStack() },
                                        onNavigateToScheduledPushTest = {
                                            navController.navigate(Route.DevScheduledPushTest)
                                        },
                                        onNavigateToCallLab = { navController.navigate(Route.DevCallLab) },
                                    )
                                }
                            }

                            paneDestination<Route.DevCallLab>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    CallLabScreen(onBackClick = { navController.popBackStack() })
                                }
                            }

                            paneDestination<Route.DevScheduledPushTest>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    DeveloperScheduledPushTestScreen(
                                        viewModel = koinViewModel(),
                                        onBackClick = { navController.popBackStack() })
                                }
                            }

                            paneDestination<Route.MediaSettings>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    MediaSettingsScreen(
                                        viewModel = koinViewModel(),
                                        onBackClick = { navController.popBackStack() })
                                }
                            }

                            paneDestination<Route.KeyboardSettings>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    KeyboardSettingsScreen(
                                        viewModel = koinViewModel(),
                                        onBackClick = { navController.popBackStack() })
                                }
                            }

                            paneDestination<Route.StorageSettings>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    StorageSettingsScreen(
                                        viewModel = koinViewModel(),
                                        onBackClick = { navController.popBackStack() },
                                        onNavigateToDefragmenter = {
                                            navController.navigate(Route.Defragmenter)
                                        },
                                        onOpenAccount = {
                                            navController.navigate(Route.AccountSettings)
                                        },
                                    )
                                }
                            }

                            paneDestination<Route.AppsSettings>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    AppsSettingsScreen(
                                        actions = AppsSettingsActions(
                                            onBack = { navController.popBackStack() },
                                            onOpenPage = { navController.navigate(it.route) },
                                        ),
                                    )
                                }
                            }

                            paneDestination<Route.AppSettings>(onDismiss = { navController.popBackStack() }) { entry ->
                                if (isAuthenticated) {
                                    val page = entry.toRoute<Route.AppSettings>().appsPage
                                    val from = navController.previousBackStackEntry?.destination
                                    AppsPageContent(
                                        page = page,
                                        onBack = { navController.popBackStack() },
                                        links = appsPageLinks,
                                        emailMailboxMode = emailMailboxMode,
                                        openedFromApp = AppsPage.of(from) == page,
                                        settingsOwner = rememberSettingsOwner(navController, entry),
                                    )
                                }
                            }

                            paneDestination<Route.SecuritySettings>(onDismiss = { navController.popBackStack() }) { entry ->
                                if (isAuthenticated) {
                                    SecurityScreen(
                                        viewModel = koinViewModel(),
                                        onBackClick = { navController.popBackStack() },
                                        helpOthers = entry.toRoute<Route.SecuritySettings>().helpOthers,
                                    )
                                }
                            }

                            paneDestination<Route.AccountSettings>(onDismiss = { navController.popBackStack() }) { entry ->
                                if (isAuthenticated) {
                                    AccountSettingsScreen(
                                        viewModel = koinViewModel(),
                                        // The hub's, when Settings is under this page, for log out and delete account
                                        settingsViewModel = koinViewModel(
                                            viewModelStoreOwner = rememberSettingsOwner(navController, entry),
                                        ),
                                        onOpenDomain = { navController.navigate(Route.YourDomain) },
                                        onBackClick = { navController.popBackStack() },
                                    )
                                }
                            }

                            paneDestination<Route.YourDomain>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    YourDomainScreen(
                                        viewModel = koinViewModel(),
                                        onBackClick = { navController.popBackStack() },
                                    )
                                }
                            }

                            paneDestination<Route.Defragmenter>(onDismiss = { navController.popBackStack() }) {
                                if (isAuthenticated) {
                                    DefragmenterScreen(
                                        viewModel = koinViewModel(),
                                        onClose = { navController.popBackStack() },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}


// Contacts are keyed by md5(odinId). An author who isn't in the contact book still lands on a usable screen —
// ContactDetailViewModel.syntheticEntry builds an entry from the route odinId.
private fun NavHostController.navigateToIdentity(odinId: String) {
    navigate(
        Route.ContactBookDetail(
            uniqueId = contactUniqueId(odinId),
            odinId = odinId,
        )
    )
}

// The Settings entry when it is on the back stack, so a page under it shares the hub's view models.
@Composable
private fun rememberSettingsOwner(navController: NavHostController, entry: NavBackStackEntry): ViewModelStoreOwner =
    remember(entry) {
        navController.currentBackStack.value.lastOrNull { it.destination.hasRoute(Route.Settings::class) } ?: entry
    }

// The card host lives with the Settings entry, so it is warm before the card opens; otherwise with the screen the card
// opened from, so the card and its editor share one view model.
@Composable
private fun rememberCardHostOwner(navController: NavHostController, entry: NavBackStackEntry): ViewModelStoreOwner =
    remember(entry) {
        val backStack = navController.currentBackStack.value
        backStack.lastOrNull { it.destination.hasRoute(Route.Settings::class) }
            ?: backStack.lastOrNull { it != entry && !it.destination.isCardRoute() }
            ?: entry
    }

private fun NavHostController.selectConversationOnChatList(
    conversationId: Uuid, scrollToBottom: Boolean = false, messageId: Uuid? = null,
    fromShareIntent: Boolean = false,
): Boolean {
    val entry = runCatching { getBackStackEntry<Route.ChatList>() }.getOrNull()
    if (entry == null) {
        Logger.w(tag = "AppNavHost") {
            "ChatList missing from stack — dropping pending conversation $conversationId"
        }
        return false
    }
    entry.savedStateHandle["pendingConversationId"] = conversationId.toString()
    entry.savedStateHandle["pendingScrollToBottom"] = scrollToBottom
    entry.savedStateHandle["pendingScrollToMessageId"] = messageId?.toString()
    entry.savedStateHandle["pendingFromShareIntent"] = fromShareIntent
    return true
}

// One chat's moments for its feed and detail, held by [owner] (the feed's entry). The conversation is still open
// under the viewer: "Show in chat" goes back to it, at the message.
@Composable
private fun ChatMomentsHost(
    navController: NavHostController,
    conversationId: String,
    owner: ViewModelStoreOwner,
    content: @Composable (ChatMomentsViewModel) -> Unit,
) {
    val id = Uuid.parse(conversationId)
    // "Show in chat" from a moment opened off the list pops the list's entry with its own, and keeps drawing while it fades out.
    var held by remember(owner) { mutableStateOf<ChatMomentsViewModel?>(null) }
    val ownerGone = (owner as? LifecycleOwner)?.lifecycle?.currentState == Lifecycle.State.DESTROYED
    val chatMoments: ChatMomentsViewModel = held?.takeIf { ownerGone }
        ?: koinViewModel<ChatMomentsViewModel>(viewModelStoreOwner = owner) { parametersOf(id) }.also { held = it }
    LaunchedEffect(chatMoments) {
        chatMoments.source.shownInChat.collect { messageId ->
            if (navController.selectConversationOnChatList(id, messageId = messageId)) {
                navController.popBackStack(Route.ChatList, inclusive = false)
            }
        }
    }
    content(chatMoments)
}

// The name goes first: ChatList reads it when the path arrives.
private fun NavHostController.sendFileOnChatList(path: String, name: String): Boolean {
    val entry = runCatching { getBackStackEntry<Route.ChatList>() }.getOrNull()
    if (entry == null) {
        Logger.w(tag = "AppNavHost") { "ChatList missing from stack — dropping file $name for a chat" }
        return false
    }
    entry.savedStateHandle[SEND_FILE_NAME_KEY] = name
    entry.savedStateHandle[SEND_FILE_PATH_KEY] = path
    return true
}

private const val SEND_FILE_PATH_KEY = "sendFilePath"
private const val SEND_FILE_NAME_KEY = "sendFileName"


internal fun navContentInsets(base: WindowInsets, paintsUnderNavigationBar: Boolean, edgeToEdge: Boolean, mediaViewerOpen: Boolean): WindowInsets = when {
    edgeToEdge || mediaViewerOpen -> WindowInsets(0)
    paintsUnderNavigationBar -> base.only(WindowInsetsSides.Horizontal)
    else -> base.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
}

// Not saved: the entry's own, so a restored tab starts with no viewer open.
@Composable
private fun NavBackStackEntry.screenViewers(): ScreenViewers = viewModel(viewModelStoreOwner = this) { ScreenViewers() }

// A screen whose own full-screen state (open conversation, media viewer) needs the whole window. On a phone
// an open viewer takes it, whose size the system bars don't change; a wide window keeps its rail.
@Composable
private fun entryOwnsWindow(
    entry: NavBackStackEntry,
    isExpanded: Boolean,
    isVaultOverlayOpen: Boolean,
    viewers: ScreenViewers?,
): Boolean {
    val destination = entry.destination
    val ownState = when {
        destination.hasRoute(Route.ChatList::class) -> {
            val chat: ConversationListViewModel = koinViewModel(viewModelStoreOwner = entry)
            val ui by chat.uiState.collectAsStateWithLifecycle()
            val messages by chat.messagesUiState.collectAsStateWithLifecycle()
            val owns by remember(chat, isExpanded) {
                derivedStateOf { chatOwnsWindow(ui, messages, isExpanded) }
            }
            owns
        }

        destination.hasRoute(Route.Vault::class) -> isVaultOverlayOpen
        else -> false
    }
    return ownState || (!isExpanded && viewers?.open == true)
}

@Composable
private fun entryShowsConversationPane(entry: NavBackStackEntry, isExpanded: Boolean): Boolean {
    if (!entry.destination.hasRoute(Route.ChatList::class)) return false
    val chat: ConversationListViewModel = koinViewModel(viewModelStoreOwner = entry)
    val ui = chat.uiState.collectAsStateWithLifecycle()
    val shows by remember(chat, isExpanded) { derivedStateOf { chatShowsConversationPane(ui.value, isExpanded) } }
    return shows
}

@Composable
private fun entryShowsViewOnceViewer(entry: NavBackStackEntry): Boolean {
    if (!entry.destination.hasRoute(Route.ChatList::class)) return false
    val chat: ConversationListViewModel = koinViewModel(viewModelStoreOwner = entry)
    val messages = chat.messagesUiState.collectAsStateWithLifecycle()
    val shows by remember(chat) { derivedStateOf { showsViewOnceViewer(messages.value) } }
    return shows
}

// Its calls go out on Drive's own sign-in: with none, back to Drive's screen and its Set up; one still being read shows nothing yet.
@Composable
private fun DriveSignedIn(onNeedsSetUp: () -> Unit, content: @Composable () -> Unit) {
    val session = koinInject<AppClients>().of(FilesyncProtocol.App.slug).session
    val signIn by session.signIn.collectAsStateWithLifecycle()
    // Once only: a stored one that still won't read (keychain locked) is Drive's screen's to set up too, as AppSetUp does.
    LaunchedEffect(session) {
        if (session.ready()) session.needsSetUp.first { it }
        onNeedsSetUp()
    }
    if (signIn != null) content()
}

@Composable
private fun FilesyncSetupGate(onDismiss: () -> Unit, onBack: (() -> Unit)? = null, installed: @Composable (FilesyncViewModel, MiniAppGateState) -> Unit) {
    val filesyncViewModel: FilesyncViewModel = koinViewModel()
    val shareWaits by filesyncViewModel.shareWaits.collectAsStateWithLifecycle()
    MiniAppGateHost(
        gate = filesyncViewModel.gate,
        appLabel = MR.string.filesync_label,
        browser = rememberSignInAgainLauncher(filesyncViewModel.setUp),
        setUp = { FilesyncOnboardingScreen(filesyncViewModel, onDismiss) },
        onBack = onBack,
        declinedBody = MR.string.filesync_share_waits_for_access.takeIf { shareWaits },
    ) { installed(filesyncViewModel, it) }
}

// One Boolean, not the status: the status changes every second of a run, and this sits above the whole gallery.
private val PERMISSION_PAUSES = setOf(BackupPauseReason.NoLibraryAccess, BackupPauseReason.LocationsWithheld)

private fun pausedForPermissions(status: BackupStatus, settings: BackupSettings) =
    (backupPhaseOf(status, settings.enabled) as? BackupPhase.Paused)?.reason in PERMISSION_PAUSES

@Composable
private fun photoBackupPausedForPermissions(): Boolean {
    val photoBackup = koinInject<PhotoBackupController>()
    val status = photoBackup.status ?: return false
    val paused = remember(photoBackup) { status.combine(photoBackup.settings, ::pausedForPermissions).distinctUntilChanged() }
    // Starts at the current answer: a false first frame would tell the gallery the pause had ended.
    return paused.collectAsStateWithLifecycle(pausedForPermissions(status.value, photoBackup.settings.value)).value
}

@Composable
private fun PhotobaseBackupIndicator(onClick: () -> Unit) {
    val photoBackup = koinInject<PhotoBackupController>()
    val status = photoBackup.status?.collectAsStateWithLifecycle()?.value ?: return
    val settings by photoBackup.settings.collectAsStateWithLifecycle()
    BackupIndicatorButton(status, settings.enabled, onClick)
}

private inline fun <reified T : Any> NavGraphBuilder.tab(
    noinline root: @Composable (NavBackStackEntry, @Composable () -> Unit) -> Unit,
    noinline content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) {
    scoped<T> { entry -> root(entry) { content(entry) } }
}

private inline fun <reified T : Any> NavGraphBuilder.scoped(noinline content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit) {
    composable<T> { entry -> CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) { content(entry) } }
}

@Composable
private fun UpgradeRunningStrip(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
            )
            Text(
                text = stringResource(MR.string.upgrade_running_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

private fun NavDestination?.isCardRoute(): Boolean =
    this?.hasRoute(Route.ProfileCard::class) == true || this?.hasRoute(Route.ProfileCardEditor::class) == true

internal fun topLevelRoutesFor(
    vaultVisible: Boolean,
    locationVisible: Boolean,
    contactBookVisible: Boolean,
    emailVisible: Boolean,
    filesyncVisible: Boolean,
    photobaseVisible: Boolean,
    feedVisible: Boolean,
    // Desktop and web show every available app; a phone's switches choose.
    everyApp: Boolean,
    emailAvailable: Boolean,
): List<TopLevelRoute> = buildList {
    fun shown(iconVisible: Boolean) = everyApp || iconVisible
    // The order of Settings → Apps (AppsPage), then Apps.
    add(TopLevelRoute.Chat)
    if (shown(photobaseVisible)) add(TopLevelRoute.Photobase)
    if (shown(feedVisible)) add(TopLevelRoute.Feed)
    if (shown(vaultVisible)) add(TopLevelRoute.Vault)
    if (shown(filesyncVisible)) add(TopLevelRoute.Filesync)
    if (shown(locationVisible)) add(TopLevelRoute.Location)
    if (emailAvailable && shown(emailVisible)) add(TopLevelRoute.Email)
    if (shown(contactBookVisible)) add(TopLevelRoute.ContactBook)
    add(TopLevelRoute.Apps)
}

sealed class TopLevelRoute(
    val route: Route,
    val labelRes: StringResource,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val outlinedIcon: androidx.compose.ui.graphics.vector.ImageVector,
) {
    data object Chat : TopLevelRoute(Route.ChatList, MR.string.nav_chats, BootstrapChat, BootstrapChatOutlined)
    data object Feed : TopLevelRoute(Route.Feed, MR.string.nav_feed, HomebaseIcons.RssFeed, HomebaseIcons.RssFeedOutlined)
    data object Apps : TopLevelRoute(Route.Home, MR.string.nav_apps, HomebaseIcons.Apps, HomebaseIcons.AppsOutlined)
    data object Vault : TopLevelRoute(Route.Vault, MR.string.vault_label, Icons.Filled.Lock, Icons.Outlined.Lock)
    data object Filesync : TopLevelRoute(Route.Filesync, MR.string.filesync_label, HomebaseIcons.Filesync, HomebaseIcons.FilesyncOutlined)
    data object Photobase : TopLevelRoute(Route.Photobase, MR.string.photobase_label, HomebaseIcons.Photos, HomebaseIcons.PhotosOutlined)
    data object Email : TopLevelRoute(Route.Email, MR.string.email_label, Icons.Filled.Mail, Icons.Outlined.MailOutline)
    data object Location : TopLevelRoute(Route.Location, MR.string.location_label, Icons.Filled.LocationOn, Icons.Outlined.LocationOn)
    data object ContactBook : TopLevelRoute(Route.ContactBook, MR.string.contactbook_label, Icons.Filled.People, Icons.Outlined.People)
}

@Composable
internal fun RailItem(
    topLevelRoute: TopLevelRoute,
    selected: Boolean,
    showCallsBadge: Boolean,
    showEmailBadge: Boolean,
    showLocationBadge: Boolean,
    onClick: () -> Unit,
    emailNeedsAttention: Boolean = false,
) {
    val indicatorColor by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        MaterialTheme.motionScheme.defaultEffectsSpec(),
    )
    HoverTooltip(stringResource(topLevelRoute.labelRes)) {
        Box(
            modifier = Modifier.size(RailIndicatorSize).clip(NavigationIndicatorShape).background(
                indicatorColor
            ).selectable(selected = selected, role = Role.Tab, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            TopLevelNavIcon(
                topLevelRoute = topLevelRoute,
                selected = selected,
                showCallsBadge = showCallsBadge,
                showEmailBadge = showEmailBadge,
                showLocationBadge = showLocationBadge,
                emailNeedsAttention = emailNeedsAttention,
                size = RailIconSize,
                tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// Role.Button, not the Role.Tab the five destination items use: neither target is a tab,
// and while Settings is open the owner avatar carries the selection, not this button.
@Composable
private fun RailActionItem(
    icon: ImageVector,
    contentDescription: String,
    needsAttention: Boolean = false,
    onClick: () -> Unit,
) = HoverTooltip(contentDescription) {
    Box(
        modifier = Modifier.size(RailIndicatorSize).clip(NavigationIndicatorShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        BadgedBox(badge = { if (needsAttention) AttentionMark(Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape), size = 14.dp) }) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(RailIconSize),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun TopLevelNavIcon(
    topLevelRoute: TopLevelRoute,
    selected: Boolean = false,
    showCallsBadge: Boolean = false,
    showEmailBadge: Boolean = false,
    showLocationBadge: Boolean = false,
    emailNeedsAttention: Boolean = false,
    size: Dp = 24.dp,
    tint: Color = LocalContentColor.current,
) {
    val icon: @Composable () -> Unit = {
        Icon(
            if (selected) topLevelRoute.icon else topLevelRoute.outlinedIcon,
            contentDescription = stringResource(topLevelRoute.labelRes),
            modifier = Modifier.size(size),
            tint = tint,
        )
    }
    val badged = (topLevelRoute is TopLevelRoute.ContactBook && showCallsBadge) ||
        // Count-less: the dot says "there is mail", and the number itself lives on
        // the Email setup screen where there is room to say what it means.
        (topLevelRoute is TopLevelRoute.Email && (showEmailBadge || emailNeedsAttention)) ||
        // A person I can locate has gone quiet for over 2 days (EmergencyContactService.hasStale).
        (topLevelRoute is TopLevelRoute.Location && showLocationBadge)

    if (badged) {
        val badgeDescription = when (topLevelRoute) {
            is TopLevelRoute.Location -> stringResource(MR.string.location_attention_cd)
            is TopLevelRoute.ContactBook -> stringResource(MR.string.calls_missed_badge_cd)
            is TopLevelRoute.Email -> if (emailNeedsAttention) stringResource(MR.string.needs_attention) else null
        }
        BadgedBox(
            badge = {
                Badge(
                    modifier = if (badgeDescription != null) {
                        Modifier.semantics { contentDescription = badgeDescription }
                    } else Modifier,
                )
            },
        ) { icon() }
    } else {
        icon()
    }
}

