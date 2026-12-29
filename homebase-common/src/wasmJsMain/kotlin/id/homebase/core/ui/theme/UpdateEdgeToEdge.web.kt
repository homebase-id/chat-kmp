package id.homebase.core.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable

@Composable
internal actual fun UpdateEdgeToEdge(darkTheme: Boolean, followsSystemTheme: Boolean, darkIcons: Boolean?) = Unit

@Composable
actual fun isDeviceInDarkTheme(): Boolean = isSystemInDarkTheme()
