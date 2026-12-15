package id.homebase.chat.conversationlist

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest

/**
 * Whether an app on its own sign-in is installed, null until its grant is checked. With no sign-in nothing is asked
 * and the last verdict, the old sign-in's, is forgotten: [onNeedsSetUp] when one is needed, [onUnsigned] while the
 * stored one is still unread or the whole app signed out.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun ExtendPermissionViewModel.installedOnOwnSignIn(
    needsSetUp: Flow<Boolean>,
    signedIn: Flow<Boolean>,
    onNeedsSetUp: suspend () -> Unit,
    onUnsigned: () -> Unit,
): Flow<Boolean?> = combine(needsSetUp, signedIn, ::Pair).flatMapLatest<_, Boolean?> { (needs, signed) ->
    if (!signed) forgetVerdict()
    when {
        // A sign-in wins: needsSetUp follows signedIn a moment later.
        signed -> {
            recheckPermissions()
            combine(permissionsChecked, permissionsGranted) { checked, granted -> if (granted) true else if (checked) false else null }
        }
        needs -> {
            onNeedsSetUp()
            emptyFlow()
        }
        else -> {
            onUnsigned()
            emptyFlow()
        }
    }
}

/** [ExtendPermissionViewModel.checkFailed], counted only while signed in: without a sign-in a check can only fail. */
fun ExtendPermissionViewModel.checkFailedOnOwnSignIn(needsSetUp: StateFlow<Boolean>, signedIn: StateFlow<Boolean>): Flow<Boolean> =
    checkFailed.filter { !needsSetUp.value && signedIn.value }

/** The app's own check on each sign-in it gets; with none, its old verdict and dialog go. */
suspend fun ExtendPermissionViewModel.checkOnEachSignIn(signIn: StateFlow<String?>): Nothing = signIn.collect { token ->
    if (token != null) {
        recheckPermissions()
    } else {
        forgetVerdict()
        dismissDialog()
    }
}
