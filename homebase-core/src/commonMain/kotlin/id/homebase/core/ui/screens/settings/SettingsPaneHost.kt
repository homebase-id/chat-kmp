@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import id.homebase.core.security.SecurityCheck
import id.homebase.core.ui.screens.account.AccountSettingsScreen
import id.homebase.core.ui.screens.appearance.AppearanceSettingsScreen
import id.homebase.core.ui.screens.card.ProfileCardEditorScreen
import id.homebase.core.ui.screens.card.ProfileCardScreen
import id.homebase.core.ui.screens.card.ProfileCardViewModel
import id.homebase.chat.widget.ExtendPermissionDialog
import id.homebase.core.ui.screens.card.SentCard
import id.homebase.core.ui.screens.card.StartCardHostWhenSettled
import id.homebase.core.ui.screens.domain.YourDomainScreen
import id.homebase.core.ui.screens.help.HelpScreen
import id.homebase.core.ui.screens.keyboard.KeyboardSettingsScreen
import id.homebase.core.ui.screens.media.MediaSettingsScreen
import id.homebase.core.ui.screens.notifications.NotificationSettingsScreen
import id.homebase.core.ui.screens.profile.ProfileAvatarEditScreen
import id.homebase.core.ui.screens.security.SecurityScreen
import id.homebase.core.ui.screens.storage.StorageSettingsScreen
import id.homebase.core.widget.ProvideSettingsChrome
import id.homebase.core.ui.navigation.LocalPaneFullWindow
import id.homebase.core.ui.navigation.PaneHeader
import id.homebase.core.widget.rememberTabSlideFade
import id.homebase.resources.MR
import id.homebase.resources.settings
import org.jetbrains.compose.resources.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import id.homebase.api.client.mail.MailboxMode
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal data class SettingsPaneActions(
    val appsPageLinks: AppsPageLinks,
    val onNavigateToCropper: (requestId: Uuid, square: Boolean) -> Unit,
    val onNavigateToDeveloperMenu: () -> Unit,
    val onNavigateToDefragmenter: () -> Unit,
)

private enum class ProfilePage { Avatar, Card, CardEditor }

@Composable
internal fun SettingsPaneHost(
    onDismiss: () -> Unit,
    actions: SettingsPaneActions,
    profileCardEnabled: Boolean,
    emailMailboxMode: MailboxMode?,
) {
    // Plain remember, not rememberSaveable: the pane exists only on desktop/web, which have no
    // configuration change or process death to restore across.
    val requested = remember { SettingsPaneRequest.take() }
    var category by remember { mutableStateOf(requested?.category ?: SettingsCategory.General) }
    var appsPage by remember { mutableStateOf(requested?.appsPage) }
    var yourDomain by remember { mutableStateOf(requested?.yourDomain == true) }
    // Until another category is picked: coming back to Security starts at its top.
    var helpOthers by remember { mutableStateOf(requested?.helpOthers == true) }
    val hints by koinInject<SecurityCheck>().hints.collectAsStateWithLifecycle()
    val openedOverApp = requested?.appsPage?.takeIf { requested.fromApp }
    // Saveable: the cropper is a route of its own, so it takes this dialog out of composition while it runs.
    var profilePage by rememberSaveable { mutableStateOf(if (requested?.profileCard == true) ProfilePage.Card else null) }
    var editorOpenedFromCard by rememberSaveable { mutableStateOf(false) }
    var editorOpensDesign by rememberSaveable { mutableStateOf(false) }
    val openEditor = { fromCard: Boolean, design: Boolean ->
        editorOpenedFromCard = fromCard
        editorOpensDesign = design
        profilePage = ProfilePage.CardEditor
    }
    // Pre-warms the card page; its host lives as long as the Settings entry.
    val cardViewModel = if (profileCardEnabled) koinViewModel<ProfileCardViewModel>() else null
    cardViewModel?.let { StartCardHostWhenSettled(it) }
    // The card and its editor show the dialog themselves while open.
    if (profilePage == null) cardViewModel?.permission?.let { ExtendPermissionDialog(viewModel = it) }

    // A viewed card takes the whole dialog and its expand button the window; the editors always take the window.
    val viewerOpen = profilePage == ProfilePage.Card
    var cardExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(viewerOpen) { if (!viewerOpen) cardExpanded = false }
    val paneFullWindow = LocalPaneFullWindow.current
    DisposableEffect(paneFullWindow) {
        paneFullWindow?.value = {
            when (profilePage) {
                ProfilePage.CardEditor, ProfilePage.Avatar -> true
                ProfilePage.Card -> cardExpanded
                null -> false
            }
        }
        onDispose { paneFullWindow?.value = { false } }
    }

    val cardOpen = profilePage != null
    Column(modifier = Modifier.fillMaxSize()) {
        if (!cardOpen) PaneHeader(stringResource(MR.string.settings), onDismiss)

        Row(modifier = Modifier.fillMaxWidth().weight(1f)) {
            if (!cardOpen) {
                SettingsSidebar(
                    selected = category,
                    onSelect = {
                        category = it
                        profilePage = null
                        appsPage = null
                        yourDomain = false
                        helpOthers = false
                    },
                    hints = hints,
                )
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            val enterFade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
            val exitFade = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
            val tabSlideFade = rememberTabSlideFade()
            AnimatedContent(
                targetState = PanePage(category, profilePage, appsPage, yourDomain),
                modifier = Modifier.weight(1f).fillMaxHeight(),
                transitionSpec = {
                    val from = initialState.profile
                    val to = targetState.profile
                    when {
                        // The card pages host a native view that neither fades nor can run twice at once.
                        from.isCard() || to.isCard() -> EnterTransition.None togetherWith ExitTransition.None
                        from == to && initialState.isDrillDown != targetState.isDrillDown ->
                            tabSlideFade.transform(targetState.isDrillDown)
                        from == to -> fadeIn(enterFade) togetherWith fadeOut(exitFade)
                        else -> tabSlideFade.transform((to?.ordinal ?: -1) > (from?.ordinal ?: -1))
                    }
                },
            ) { (shownCategory, profile, shownAppsPage, shownDomain) ->
                if (profile == null) {
                    // An app's page is a drill-down like the profile pages, so it keeps its back arrow.
                    ProvideSettingsChrome(embedded = shownAppsPage == null && !shownDomain) {
                        CategoryPage(
                            category = shownCategory,
                            appsPage = shownAppsPage,
                            yourDomain = shownDomain,
                            helpOthers = helpOthers,
                            openedOverApp = openedOverApp,
                            onDismiss = onDismiss,
                            onSelectCategory = { category = it },
                            onSelectAppsPage = { appsPage = it },
                            onShowDomain = { yourDomain = it },
                            onProfileEdit = { openEditor(false, false) },
                            onProfileAvatarEdit = { profilePage = ProfilePage.Avatar },
                            onProfileCard = { profilePage = ProfilePage.Card }.takeIf { cardViewModel != null },
                            actions = actions,
                            emailMailboxMode = emailMailboxMode,
                        )
                    }
                } else {
                    // The profile pages are a drill-down inside the detail column, so their own
                    // back arrow is correct here and returns to the category rather than closing.
                    ProvideSettingsChrome(embedded = false) {
                        when (profile) {
                            ProfilePage.Avatar -> ProfileAvatarEditScreen(
                                viewModel = koinViewModel(),
                                onBack = { profilePage = null },
                                onNavigateToCropper = { actions.onNavigateToCropper(it, true) },
                            )

                            ProfilePage.Card -> cardViewModel?.let {
                                ProfileCardScreen(
                                    viewModel = it,
                                    onBack = if (requested?.sentCard != null) onDismiss else ({ profilePage = null }),
                                    onEdit = { openEditor(true, false) },
                                    onChangeDesign = { openEditor(true, true) },
                                    fullWindow = cardExpanded,
                                    onToggleFullWindow = { cardExpanded = !cardExpanded }.takeIf { paneFullWindow != null },
                                    sentCard = requested?.sentCard,
                                )
                            }

                            // Without the card flag this is still Edit profile, so its view model is made here when needed.
                            ProfilePage.CardEditor -> ProfileCardEditorScreen(
                                viewModel = cardViewModel ?: koinViewModel(),
                                avatarViewModel = koinViewModel(),
                                onBack = { profilePage = if (editorOpenedFromCard) ProfilePage.Card else null },
                                onNavigateToCropper = actions.onNavigateToCropper,
                                cardsEnabled = profileCardEnabled,
                                openDesign = editorOpensDesign,
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class PanePage(val category: SettingsCategory, val profile: ProfilePage?, val appsPage: AppsPage?, val yourDomain: Boolean) {
    val isDrillDown get() = appsPage != null || yourDomain
}

private fun ProfilePage?.isCard() = this == ProfilePage.Card || this == ProfilePage.CardEditor

@Composable
private fun CategoryPage(
    category: SettingsCategory,
    appsPage: AppsPage?,
    yourDomain: Boolean,
    helpOthers: Boolean,
    openedOverApp: AppsPage?,
    onDismiss: () -> Unit,
    onSelectCategory: (SettingsCategory) -> Unit,
    onSelectAppsPage: (AppsPage?) -> Unit,
    onShowDomain: (Boolean) -> Unit,
    onProfileEdit: () -> Unit,
    onProfileAvatarEdit: () -> Unit,
    onProfileCard: (() -> Unit)?,
    actions: SettingsPaneActions,
    emailMailboxMode: MailboxMode?,
) {
    when (category) {
        SettingsCategory.General -> SettingsScreen(
            viewModel = koinViewModel(),
            actions = SettingsActions(
                onBack = onDismiss,
                onSecurity = { onSelectCategory(SettingsCategory.Security) },
                onApps = { onSelectCategory(SettingsCategory.Apps) },
                onNotifications = { onSelectCategory(SettingsCategory.Notifications) },
                onAppearance = { onSelectCategory(SettingsCategory.Appearance) },
                onMedia = { onSelectCategory(SettingsCategory.Media) },
                onKeyboard = { onSelectCategory(SettingsCategory.Keyboard) },
                onStorage = { onSelectCategory(SettingsCategory.Storage) },
                onAccount = { onSelectCategory(SettingsCategory.Account) },
                onHelp = { onSelectCategory(SettingsCategory.Help) },
                onProfileEdit = onProfileEdit,
                onProfileAvatarEdit = onProfileAvatarEdit,
                onProfileCard = onProfileCard,
            ),
        )

        SettingsCategory.Security -> SecurityScreen(
            viewModel = koinViewModel(),
            onBackClick = onDismiss,
            helpOthers = helpOthers,
        )

        SettingsCategory.Notifications -> NotificationSettingsScreen(
            viewModel = koinViewModel(),
            onBackClick = onDismiss,
        )

        SettingsCategory.Appearance -> AppearanceSettingsScreen(
            viewModel = koinViewModel(),
            onBackClick = onDismiss,
        )

        SettingsCategory.Media -> MediaSettingsScreen(
            viewModel = koinViewModel(),
            onBackClick = onDismiss,
        )

        SettingsCategory.Keyboard -> KeyboardSettingsScreen(
            viewModel = koinViewModel(),
            onBackClick = onDismiss,
        )

        SettingsCategory.Apps -> AppsCategoryPage(
            appsPage = appsPage,
            root = {
                AppsSettingsScreen(
                    actions = AppsSettingsActions(
                        onBack = onDismiss,
                        onOpenPage = onSelectAppsPage,
                    ),
                )
            },
            page = { shown ->
                AppsPageContent(
                    page = shown,
                    onBack = { onSelectAppsPage(null) },
                    links = actions.appsPageLinks,
                    emailMailboxMode = emailMailboxMode,
                    openedFromApp = shown == openedOverApp,
                )
            },
        )

        SettingsCategory.Storage -> StorageSettingsScreen(
            viewModel = koinViewModel(),
            onBackClick = onDismiss,
            onNavigateToDefragmenter = actions.onNavigateToDefragmenter,
            onOpenAccount = { onSelectCategory(SettingsCategory.Account) },
        )

        // The hub (General) and this page share the pane's SettingsViewModel, for log out and delete account
        SettingsCategory.Account -> if (yourDomain) YourDomainScreen(
            viewModel = koinViewModel(),
            onBackClick = { onShowDomain(false) },
        ) else AccountSettingsScreen(
            viewModel = koinViewModel(),
            settingsViewModel = koinViewModel(),
            onOpenDomain = { onShowDomain(true) },
            onBackClick = onDismiss,
        )

        SettingsCategory.Help -> HelpScreen(
            viewModel = koinViewModel(),
            onBackClick = onDismiss,
            onNavigateToDeveloperMenu = actions.onNavigateToDeveloperMenu,
        )
    }
}

@Composable
internal fun AppsCategoryPage(
    appsPage: AppsPage?,
    root: @Composable () -> Unit,
    page: @Composable (AppsPage) -> Unit,
) {
    if (appsPage == null) root() else page(appsPage)
}
