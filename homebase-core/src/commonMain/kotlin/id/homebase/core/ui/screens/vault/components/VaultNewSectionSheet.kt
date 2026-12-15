package id.homebase.core.ui.screens.vault.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.resources.MR
import id.homebase.resources.vault_new_section_add
import id.homebase.resources.vault_new_section_field_label
import id.homebase.resources.vault_new_section_name_exists
import id.homebase.resources.vault_new_section_title
import org.jetbrains.compose.resources.stringResource

@Composable
fun VaultNewSectionSheet(
    existingSectionNames: Set<String>,
    suggestedName: String? = null,
    onAdd: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(suggestedName.orEmpty()) }
    val focusRequester = remember { FocusRequester() }

    val title = text.trim()
    val isDuplicate = title.isNotEmpty() && existingSectionNames.any { it.equals(title, ignoreCase = true) }
    val isAddEnabled = title.isNotEmpty() && !isDuplicate

    AdaptiveSheet(onDismiss = onDismiss, expandFully = true) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 16.dp),
        ) {
            // The body scrolls and Add stays below it: a landscape phone's dialog over the keyboard is short.
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(MR.string.vault_new_section_title),
                    style = MaterialTheme.typography.titleLarge,
                )

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(MR.string.vault_new_section_field_label)) },
                    singleLine = true,
                    // On a landscape phone the keyboard leaves no room for Add: its Done key adds too.
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (isAddEnabled) onAdd(title) }),
                    isError = isDuplicate,
                    supportingText = if (isDuplicate) {
                        { Text(stringResource(MR.string.vault_new_section_name_exists)) }
                    } else {
                        null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = { onAdd(title) },
                enabled = isAddEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
            ) {
                Text(stringResource(MR.string.vault_new_section_add))
            }
        }
        // Inside the sheet: on a wide window it's a dialog of its own, composed after this screen's frame.
        LaunchedEffect(Unit) {
            withFrameNanos {}
            focusRequester.requestFocus()
        }
    }
}
