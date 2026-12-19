package network.sentinel.dvpn.app.ui.common.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import network.sentinel.dvpn.app.R

/**
 * Generic confirmation dialog used for destructive or session-changing
 * actions (disconnect, close channel, wipe wallet).
 *
 * @param title dialog title.
 * @param text body message explaining the consequence.
 * @param onConfirm invoked when the user confirms; the dialog is NOT
 *   auto-dismissed so callers control the state.
 * @param onDismiss invoked on dismiss (back, outside tap) or cancel.
 * @param modifier outer modifier.
 * @param confirmText overrides the default "Confirm" label.
 * @param dismissText overrides the default "Cancel" label.
 * @param destructive renders the confirm label in the error color.
 */
@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    confirmText: String = stringResource(R.string.action_confirm),
    dismissText: String = stringResource(R.string.action_cancel),
    destructive: Boolean = false,
) {
    AlertDialog(
        modifier = modifier,
        onDismissRequest = onDismiss,
        title = { Text(text = title) },
        text = { Text(text = text) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = confirmText,
                    color = if (destructive) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = dismissText)
            }
        },
    )
}
