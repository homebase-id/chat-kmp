package id.homebase.core.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable

@Composable
internal actual fun PlatformHideSystemBars(hidden: Boolean, onRevealed: () -> Unit) {}

@Composable
actual fun stableSystemBarsPadding(): PaddingValues = WindowInsets.systemBars.asPaddingValues()
