package id.homebase.core.widget

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import id.homebase.api.client.ServerAnswer
import id.homebase.resources.MR
import id.homebase.resources.close
import id.homebase.resources.copy_details
import id.homebase.resources.details
import id.homebase.resources.server_answer_correlation_id
import id.homebase.resources.server_answer_error_code
import id.homebase.resources.server_answer_status
import org.jetbrains.compose.resources.stringResource

/** A failed request's "Details": what the server answered, for the user to copy and send on (UI_BEHAVIORS.md §3). */
@Composable
fun ServerAnswerDialog(answer: ServerAnswer, onCopy: (String) -> Unit, onDismiss: () -> Unit) {
    val text = listOfNotNull(
        stringResource(MR.string.server_answer_status, answer.status),
        answer.errorCode?.let { stringResource(MR.string.server_answer_error_code, it) },
        answer.correlationId?.let { stringResource(MR.string.server_answer_correlation_id, it) },
    ).joinToString("\n")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.string.details)) },
        text = { SelectionContainer { Text(text) } },
        confirmButton = { TextButton(onClick = { onCopy(text); onDismiss() }) { Text(stringResource(MR.string.copy_details)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(MR.string.close)) } },
    )
}
