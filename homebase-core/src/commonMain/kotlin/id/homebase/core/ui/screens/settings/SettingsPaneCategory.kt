package id.homebase.core.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Brightness6
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PermMedia
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Text
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import id.homebase.core.security.SecurityHints
import id.homebase.core.security.SecurityPlace
import id.homebase.core.ui.assets.Apps
import id.homebase.core.ui.assets.HomebaseIcons
import id.homebase.core.ui.screens.card.SentCard
import id.homebase.core.ui.theme.Dimens
import id.homebase.core.ui.theme.NavigationIndicatorShape
import id.homebase.resources.MR
import id.homebase.resources.security_title
import id.homebase.resources.settings_account
import id.homebase.resources.settings_appearance
import id.homebase.resources.settings_category_general
import id.homebase.resources.settings_data_storage
import id.homebase.resources.settings_help
import id.homebase.resources.settings_keyboard
import id.homebase.resources.settings_media
import id.homebase.resources.settings_section_apps
import id.homebase.resources.settings_notifications
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal val SettingsSidebarWidth = 244.dp

internal enum class SettingsCategory(
    val label: StringResource,
    val icon: ImageVector,
) {
    General(MR.string.settings_category_general, Icons.Outlined.Tune),
    Security(MR.string.security_title, Icons.Outlined.Security),
    Apps(MR.string.settings_section_apps, HomebaseIcons.Apps),
    Notifications(MR.string.settings_notifications, Icons.Outlined.Notifications),
    Account(MR.string.settings_account, Icons.Outlined.ManageAccounts),
    Appearance(MR.string.settings_appearance, Icons.Outlined.Brightness6),
    Media(MR.string.settings_media, Icons.Outlined.PermMedia),
    Keyboard(MR.string.settings_keyboard, Icons.Outlined.Keyboard),
    Storage(MR.string.settings_data_storage, Icons.Outlined.Storage),
    Help(MR.string.settings_help, Icons.AutoMirrored.Outlined.HelpOutline),
}

private val SettingsCategory.place: SecurityPlace?
    get() = when (this) {
        SettingsCategory.Security -> SecurityPlace.Security
        SettingsCategory.Account -> SecurityPlace.YourDomain
        else -> null
    }

internal data class SettingsPaneTarget(
    val category: SettingsCategory,
    val appsPage: AppsPage? = null,
    val profileCard: Boolean = false,
    val sentCard: SentCard? = null,
    // Opened over [appsPage]'s own app, whose Open row would only lead back.
    val fromApp: Boolean = false,
    /** Account's own page, Your domain. */
    val yourDomain: Boolean = false,
    /** Security, at the friends' requests. */
    val helpOthers: Boolean = false,
)

/**
 * Where the settings pane opens next, for a link from outside Settings (the storage-full banner's
 * "Fix it" opens Account). Taken once, by the pane as it opens; without one it opens on General.
 */
internal object SettingsPaneRequest {
    private var pending: SettingsPaneTarget? = null

    fun open(category: SettingsCategory, appsPage: AppsPage? = null, fromApp: Boolean = false) {
        pending = SettingsPaneTarget(category, appsPage, fromApp = fromApp)
    }

    fun openYourDomain() {
        pending = SettingsPaneTarget(SettingsCategory.Account, yourDomain = true)
    }

    fun openSecurity(helpOthers: Boolean) {
        pending = SettingsPaneTarget(SettingsCategory.Security, helpOthers = helpOthers)
    }

    fun openProfileCard(sentCard: SentCard? = null) {
        pending = SettingsPaneTarget(SettingsCategory.General, profileCard = true, sentCard = sentCard)
    }

    fun take(): SettingsPaneTarget? = pending.also { pending = null }
}

@Composable
internal fun SettingsSidebar(
    selected: SettingsCategory,
    onSelect: (SettingsCategory) -> Unit,
    modifier: Modifier = Modifier,
    hints: SecurityHints = SecurityHints(),
) {
    val rowBounds = remember { mutableStateMapOf<SettingsCategory, Rect>() }
    val target = rowBounds[selected]
    val pillTop = remember { Animatable(0f) }
    val pillHeight = remember { Animatable(0f) }
    var pillPlaced by remember { mutableStateOf(false) }
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(target) {
        if (target == null) return@LaunchedEffect
        if (pillPlaced) {
            launch { pillTop.animateTo(target.top, spec) }
            launch { pillHeight.animateTo(target.height, spec) }
        } else {
            pillTop.snapTo(target.top)
            pillHeight.snapTo(target.height)
            pillPlaced = true
        }
    }
    val pillColor = MaterialTheme.colorScheme.primaryContainer

    Column(
        modifier = modifier
            .width(SettingsSidebarWidth)
            .fillMaxHeight()
            .verticalScroll(rememberScrollState())
            .padding(vertical = Dimens.Spacing.item)
            .drawBehind {
                val bounds = target
                if (pillPlaced && bounds != null) {
                    val outline = NavigationIndicatorShape.createOutline(
                        Size(bounds.width, pillHeight.value),
                        layoutDirection,
                        this,
                    )
                    translate(bounds.left, pillTop.value) { drawOutline(outline, pillColor) }
                }
            },
    ) {
        SettingsCategory.entries.forEach { category ->
            NavigationDrawerItem(
                label = { Text(stringResource(category.label)) },
                icon = { Icon(category.icon, contentDescription = null) },
                badge = attentionDot(category.place?.let(hints::at) == true),
                selected = category == selected,
                onClick = { onSelect(category) },
                modifier = Modifier
                    .padding(horizontal = Dimens.Spacing.item)
                    .onPlaced { rowBounds[category] = it.boundsInParent() },
                shape = NavigationIndicatorShape,
                colors = NavigationDrawerItemDefaults.colors(
                    selectedContainerColor = Color.Transparent,
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )
        }
    }
}
