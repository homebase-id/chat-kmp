package id.homebase.core.ui

import androidx.compose.runtime.Composable

@Composable
internal actual fun rememberSystemBarsApplier(): (() -> Boolean) -> Unit = {}
