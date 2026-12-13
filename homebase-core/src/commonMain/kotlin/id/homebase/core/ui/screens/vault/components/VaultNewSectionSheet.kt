package id.homebase.core.ui.screens.vault.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
    // The sheet stays through its close, and the section list changes only once the server answers; a close cut short
    // (the sheet grabbed back) leaves the form open, where another name can still be added.
    val sent = remember { mutableStateListOf<String>() }
    val isSent = sent.any { it.equals(title, ignoreCase = true) }
    // A name just sent lands in the list while the sheet is still closing: it isn't someone else's.
    val isDuplicate = !isSent && title.isNotEmpty() && existingSectionNames.any { it.equals(title, ignoreCase = true) }
    val isAddEnabled = title.isNotEmpty() && !isDuplicate && !isSent

    AdaptiveSheet(onDismiss = onDismiss, expandFully = true) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // Only the sheet: a centred dialog padded by the keyboard's height would grow a blank band.
                .then(if (isDialog) Modifier else Modifier.imePadding())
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
                // Added before the sheet closes: a back press during its close would drop a pending add.
                onClick = {
                    sent += title
                    onAdd(title)
                    dismiss()
                },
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
