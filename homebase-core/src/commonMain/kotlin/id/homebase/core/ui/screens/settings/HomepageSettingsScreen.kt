package id.homebase.core.ui.screens.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Language
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.resources.MR
import id.homebase.resources.homepage_label
import id.homebase.resources.homepage_settings_open
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun HomepageSettingsUi(onBack: () -> Unit, onOpenHomepage: (() -> Unit)?) {
    AppSettingsPage(
        title = stringResource(MR.string.homepage_label),
        onBack = onBack,
        first = {
            onOpenHomepage?.let { open ->
                SettingsRow(
                    modifier = Modifier.testTag("homepageOpenButton"),
                    icon = Icons.Outlined.Language,
                    title = stringResource(MR.string.homepage_settings_open),
                    action = SettingsRowAction.Navigate(open),
                )
            }
        },
    )
}
