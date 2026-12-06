package id.homebase.core.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.homebase.core.widget.SettingsGroup

/** An app's page in Settings → Apps: [first] is the card that opens the app and shows it in the navigation bar. */
@Composable
internal fun AppSettingsPage(
    title: String,
    onBack: () -> Unit,
    first: @Composable ColumnScope.() -> Unit,
    rest: @Composable ColumnScope.() -> Unit = {},
) = SettingsDetailScaffold(title = title, onBack = onBack) {
    Column(
        modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = AppsContentMaxWidth).fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SettingsGroup(content = first)
        rest()
    }
}
