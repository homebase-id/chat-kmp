package id.homebase.core.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.homebase.core.widget.SettingsGroup
import id.homebase.core.widget.SettingsTopBar

/**
 * An app's page in Settings → Apps, in Photos' shape: a [first] group that opens the app and shows it in the
 * navigation bar, then the app's own [SettingsGroup]s.
 */
@Composable
internal fun AppSettingsPage(
    title: String,
    onBack: () -> Unit,
    first: @Composable ColumnScope.() -> Unit,
    snackbarHost: @Composable () -> Unit = {},
    rest: @Composable ColumnScope.() -> Unit = {},
) {
    Scaffold(
        snackbarHost = snackbarHost,
        topBar = { SettingsTopBar(title = title, onBack = onBack) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.widthIn(max = AppsContentMaxWidth).fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SettingsGroup(content = first)
                rest()
            }
        }
    }
}
