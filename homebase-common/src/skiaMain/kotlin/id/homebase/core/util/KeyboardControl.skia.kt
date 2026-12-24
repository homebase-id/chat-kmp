package id.homebase.core.util

import androidx.compose.runtime.Composable

private val noWait: suspend () -> Unit = {}

@Composable
actual fun rememberAwaitKeyboardControl(): suspend () -> Unit = noWait
