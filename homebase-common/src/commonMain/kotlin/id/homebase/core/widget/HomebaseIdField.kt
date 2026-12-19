package id.homebase.core.widget

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldLabelScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import id.homebase.api.util.cleanDomain
import kotlinx.coroutines.flow.dropWhile

// No theme token lands on 6dp (small is 8, extraSmall is 4) and the radius was picked by hand.
val HomebaseFieldShape = RoundedCornerShape(6.dp)

/**
 * Shared input for a Homebase id (domain) over [state]; read the id with [TextFieldState.dottedHomebaseId]. A space
 * shows as a dot, so a typed space works as a dot and mobile IMEs behave predictably (no auto-period after
 * double-space, etc.).
 */
@Composable
fun HomebaseIdField(
    state: TextFieldState,
    modifier: Modifier = Modifier,
    label: @Composable (TextFieldLabelScope.() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    textStyle: TextStyle = LocalTextStyle.current,
    isError: Boolean = false,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    focusRequester: FocusRequester? = null,
    imeAction: ImeAction = ImeAction.Done,
    onImeAction: ((homebaseId: String) -> Unit)? = null,
) {
    val baseModifier = modifier
        .fillMaxWidth()
        // Declare this as a username field so password managers (Bitwarden, etc.) recognise
        // it and offer the inline keyboard suggestion. Compose Multiplatform 1.8 reworked
        // autofill to require an explicit ContentType — before that the field was matched by
        // the framework's heuristics, which is why the suggestion silently stopped appearing
        // after a Compose bump.
        .semantics { contentType = ContentType.Username }
    val fieldModifier = if (focusRequester != null) {
        baseModifier.focusRequester(focusRequester)
    } else {
        baseModifier
    }

    // Owned here, not a parameter, so every call site gets the focus treatment unchanged.
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()

    OutlinedTextField(
        state = state,
        modifier = fieldModifier,
        textStyle = textStyle,
        label = label,
        placeholder = placeholder,
        supportingText = supportingText,
        trailingIcon = trailingIcon,
        lineLimits = TextFieldLineLimits.SingleLine,
        isError = isError,
        enabled = enabled,
        readOnly = readOnly,
        interactionSource = interactionSource,
        shape = HomebaseFieldShape,
        colors = homebaseFieldColors(enabled, isError, focused),
        inputTransformation = CleanHomebaseIdInput,
        outputTransformation = SpacesAsDots,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Uri,
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = imeAction,
        ),
        // Always a handler, so an IME action never falls through to the default (Next moving focus, Done
        // hiding the keyboard).
        onKeyboardAction = { onImeAction?.invoke(state.dottedHomebaseId()) },
    )
}

/**
 * [HomebaseIdField] that keeps its own text, seeded once from [initialHomebaseId], and reports the dotted id after
 * each edit that changes it.
 */
@Composable
fun HomebaseIdField(
    initialHomebaseId: String,
    onHomebaseIdChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: @Composable (TextFieldLabelScope.() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    textStyle: TextStyle = LocalTextStyle.current,
    isError: Boolean = false,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    focusRequester: FocusRequester? = null,
    imeAction: ImeAction = ImeAction.Done,
    onImeAction: ((homebaseId: String) -> Unit)? = null,
) {
    val state = remember { TextFieldState(initialHomebaseId) }
    val reportChange by rememberUpdatedState(onHomebaseIdChange)
    LaunchedEffect(state) {
        val seed = initialHomebaseId.dottedHomebaseId()
        snapshotFlow { state.dottedHomebaseId() }.dropWhile { it == seed }.collect { reportChange(it) }
    }
    HomebaseIdField(
        state = state,
        modifier = modifier,
        label = label,
        placeholder = placeholder,
        supportingText = supportingText,
        trailingIcon = trailingIcon,
        textStyle = textStyle,
        isError = isError,
        enabled = enabled,
        readOnly = readOnly,
        focusRequester = focusRequester,
        imeAction = imeAction,
        onImeAction = onImeAction,
    )
}

/** The tonal fill every Homebase text field uses, from colour roles, animated between enabled, error and focus. */
@Composable
fun homebaseFieldColors(enabled: Boolean, isError: Boolean, focused: Boolean): TextFieldColors {
    val containerTarget = when {
        !enabled -> MaterialTheme.colorScheme.surfaceContainerLow
        // Not solid errorContainer: it is (147,0,6) in the dark scheme, and a 400x56 block of it
        // makes a recoverable typo read as a system failure.
        isError -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
        focused -> MaterialTheme.colorScheme.surfaceContainerHighest
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    // The tonal fill carries the state change; a 1dp-to-2dp outline on its own is near invisible
    // against a pale surface.
    val containerColor by animateColorAsState(
        targetValue = containerTarget,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
    )

    return OutlinedTextFieldDefaults.colors(
        focusedContainerColor = containerColor,
        unfocusedContainerColor = containerColor,
        disabledContainerColor = containerColor,
        errorContainerColor = containerColor,
    )
}

/** The id a Homebase id field's text stands for. */
fun String.dottedHomebaseId() = cleanDomain(preserveTrailingDot = false, preserveTrailingDash = false)

fun TextFieldState.dottedHomebaseId() = text.toString().dottedHomebaseId()

/**
 * What the field stores for [typed], or null to keep it as typed. Clean text is kept: rewriting a typed '.' to ' '
 * made the keyboard drop the next quick key.
 */
internal fun cleanedHomebaseIdInput(typed: String): String? {
    val cleaned = typed.cleanDomain()
    return if (cleaned == typed.replace(' ', '.')) null else cleaned.replace('.', ' ')
}

private val CleanHomebaseIdInput = InputTransformation {
    val cleaned = cleanedHomebaseIdInput(asCharSequence().toString()) ?: return@InputTransformation
    val cursor = selection
    replace(0, length, cleaned)
    selection = TextRange(cursor.start.coerceAtMost(length), cursor.end.coerceAtMost(length))
}

private val SpacesAsDots = OutputTransformation {
    for (i in 0 until length) if (charAt(i) == ' ') replace(i, i + 1, ".")
}
