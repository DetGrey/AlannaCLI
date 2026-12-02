package com.example.lifetogether.ui.common.dialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.example.lifetogether.ui.common.button.PrimaryButton
import com.example.lifetogether.ui.common.button.SecondaryButton
import com.example.lifetogether.ui.theme.LifeTogetherTokens

@Composable
fun ConfirmationDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    dialogTitle: String,
    dialogMessage: String? = null,
    dismissButtonMessage: String? = null,
    confirmButtonMessage: String,
    confirmEnabled: Boolean = true,
    content: @Composable () -> Unit = {},
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = dialogTitle) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(LifeTogetherTokens.spacing.medium),
            ) {
                if (!dialogMessage.isNullOrBlank()) {
                    Text(text = dialogMessage)
                }
                content()
            }
        },
        dismissButton = dismissButtonMessage?.let { label ->
            {
                SecondaryButton(
                    text = label,
                    onClick = onDismiss,
                )
            }
        },
        confirmButton = {
            PrimaryButton(
                text = confirmButtonMessage,
                onClick = onConfirm,
                enabled = confirmEnabled,
            )
        },
    )
}
