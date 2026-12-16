package id.homebase.core.auth

/**
 * Platform-specific auth flow orchestration for OAuth/authentication flows.
 *
 * This handles callback setup, NOT browser launching. Browser launching is delegated to the UI
 * layer via [id.homebase.core.ui.auth.rememberAuthBrowserLauncher].
 *
 * Platform implementations:
 * - Android: No-op (deep link handles callback)
 * - iOS: ASWebAuthenticationSession (still launches browser here due to API constraints)
 * - Desktop: Local callback server setup
 * - Web: No-op (redirect handles callback)
 */
expect object BrowserLauncher {
    /**
     * Called when auth browser is about to be opened. Platform implementations may need to set up
     * callback handlers.
     *
     * @param url The authorization URL being opened
     * @param onCallbackUrl Callback for url handling. On iOS, desktop and web it can come on any thread, after the
     *   screen that opened the browser is gone; Android returns through MainActivity's deep link and never calls it.
     * @param onClosed The browser closed without a callback, where the app's screen gets no resume of its own: iOS's
     *   sheet, cancelled or failed. Elsewhere the browser is another window, and coming back resumes the screen.
     */
    fun onAuthBrowserOpened(url: String, onCallbackUrl: (String) -> Unit, onClosed: () -> Unit = {})
}
