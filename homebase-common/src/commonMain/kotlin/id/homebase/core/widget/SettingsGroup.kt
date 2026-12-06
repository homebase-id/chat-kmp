package id.homebase.core.widget

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LocalSettingsRowColor = compositionLocalOf<Color?> { null }

/** What a settings row is drawn on: its [SettingsGroup]'s card, or the screen's surface outside one. */
@Composable
@ReadOnlyComposable
fun settingsRowColor(): Color = LocalSettingsRowColor.current ?: MaterialTheme.colorScheme.surface

/** Settings rows joined into one rounded card, under an optional [title]. */
@Composable
fun SettingsGroup(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth()) {
        title?.let { SettingsSectionHeader(it, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) }
        Column(
            modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            CompositionLocalProvider(LocalSettingsRowColor provides MaterialTheme.colorScheme.surfaceContainer) { content() }
        }
    }
}
