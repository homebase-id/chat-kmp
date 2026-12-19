package id.homebase.core.widget

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import id.homebase.api.util.cleanDomain

// No theme token lands on 6dp (small is 8, extraSmall is 4) and the radius was picked by hand.
val HomebaseFieldShape = RoundedCornerShape(6.dp)

/**
 * Shared input for a Homebase id (domain). A space shows as a dot, so a typed space works as a
 * dot and mobile IMEs behave predictably (no auto-period after double-space, etc.). Prefer the
 * overload over the dotted id; this one leaves keeping [value] to the caller.
 */
@Composable
fun HomebaseIdField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    textStyle: TextStyle = LocalTextStyle.current,
    isError: Boolean = false,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    focusRequester: FocusRequester? = null,
    imeAction: ImeAction = ImeAction.Done,
    onImeAction: (() -> Unit)? = null,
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
        value = value,
        onValueChange = onValueChange,
        modifier = fieldModifier,
        textStyle = textStyle,
        label = label,
        placeholder = placeholder,
        supportingText = supportingText,
        trailingIcon = trailingIcon,
        singleLine = true,
        isError = isError,
        enabled = enabled,
        readOnly = readOnly,
        interactionSource = interactionSource,
        shape = HomebaseFieldShape,
        colors = homebaseFieldColors(enabled, isError, focused),
        visualTransformation = SpacesAsDots,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Uri,
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = imeAction,
        ),
        keyboardActions = KeyboardActions(
            onDone = { onImeAction?.invoke() },
            onNext = { onImeAction?.invoke() },
            onGo = { onImeAction?.invoke() },
            onSend = { onImeAction?.invoke() },
            onSearch = { onImeAction?.invoke() },
        ),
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

/**
 * [HomebaseIdField] over the dotted id: it keeps its own text, seeded once from [homebaseId], and reports the
 * id as the user edits it.
 */
@Composable
fun HomebaseIdField(
    homebaseId: String,
    onHomebaseIdChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    focusRequester: FocusRequester? = null,
    imeAction: ImeAction = ImeAction.Done,
) {
    var field by remember { mutableStateOf(TextFieldValue(homebaseId, TextRange(homebaseId.length))) }
    // Not homebaseId: two edits in one frame both see the id from the last composition.
    var reported by remember { mutableStateOf(homebaseId) }
    HomebaseIdField(
        value = field,
        onValueChange = { incoming ->
            field = homebaseIdFieldValue(incoming)
            val dotted = field.text.cleanDomain(preserveTrailingDot = false, preserveTrailingDash = false)
            if (dotted != reported) {
                reported = dotted
                onHomebaseIdChange(dotted)
            }
        },
        modifier = modifier,
        label = label,
        placeholder = placeholder,
        supportingText = supportingText,
        trailingIcon = trailingIcon,
        isError = isError,
        enabled = enabled,
        readOnly = readOnly,
        focusRequester = focusRequester,
        imeAction = imeAction,
    )
}

/** Clean text is kept as typed: rewriting a typed '.' to ' ' made the keyboard drop the next quick key. */
internal fun homebaseIdFieldValue(incoming: TextFieldValue): TextFieldValue {
    val cleaned = incoming.text.cleanDomain()
    return if (cleaned == incoming.text.replace(' ', '.')) incoming
    else incoming.copy(text = cleaned.replace('.', ' '))
}

// OutputTransformation needs the TextFieldState field, which changes typing and the cursor: needs device testing.
@Suppress("DEPRECATION")
private val SpacesAsDots = VisualTransformation { text ->
    TransformedText(text = AnnotatedString(text.text.replace(' ', '.')), offsetMapping = OffsetMapping.Identity)
}
