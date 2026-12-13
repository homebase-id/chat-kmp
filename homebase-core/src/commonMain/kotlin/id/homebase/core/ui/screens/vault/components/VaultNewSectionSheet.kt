package id.homebase.core.ui.screens.vault.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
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

    val isDuplicate = text.isNotBlank() &&
        existingSectionNames.any { it.equals(text.trim(), ignoreCase = true) }
    val isAddEnabled = text.isNotBlank() && !isDuplicate

    AdaptiveSheet(onDismiss = onDismiss, expandFully = true) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 16.dp),
        ) {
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

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = { text.trim().let { title -> dismiss { onAdd(title) } } },
                enabled = isAddEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
            ) {
                Text(stringResource(MR.string.vault_new_section_add))
            }
        }
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }
}
