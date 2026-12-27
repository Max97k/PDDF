// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf.feature.decrypt

import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.max97k.pddf.R
import com.max97k.pddf.feature.vault.PasswordStrengthIndicator

@Composable
fun AutoUnlockPasswordDialog(
    fileName: String,
    errorMessage: String?,
    onUnlock: (password: String, rememberPassword: Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val inputPassState = rememberTextFieldState()
    val inputPass = inputPassState.text.toString()
    var passVisible by remember { mutableStateOf(false) }
    var rememberPass by remember { mutableStateOf(true) }

    val unlockAction = {
        val current = inputPassState.text.toString()
        if (current.isNotBlank()) {
            onUnlock(current, rememberPass)
        }
    }

    AlertDialog(
        modifier = modifier
            .imePadding()
            .padding(24.dp)
            .wrapContentWidth()
            .wrapContentHeight(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            securePolicy = SecureFlagPolicy.SecureOn
        ),
        title = {
            Text(
                text = stringResource(R.string.title_unlock_pdf),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = fileName.ifBlank { stringResource(R.string.label_document) },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedSecureTextField(
                    state = inputPassState,
                    label = { Text(stringResource(R.string.label_password)) },
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                    isError = errorMessage != null,
                    supportingText = if (errorMessage != null) {
                        { Text(errorMessage, color = MaterialTheme.colorScheme.error) }
                    } else null,
                    textObfuscationMode = if (passVisible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    onKeyboardAction = { unlockAction() },
                    trailingIcon = {
                        val img = if (passVisible) painterResource(R.drawable.ic_m3_visibility) else painterResource(R.drawable.ic_m3_visibility_off)
                        val desc = if (passVisible) {
                            stringResource(R.string.hide_password)
                        } else {
                            stringResource(R.string.show_password)
                        }
                        IconButton(
                            onClick = { passVisible = !passVisible },
                            modifier = Modifier.semantics {
                                stateDescription = desc
                            }
                        ) {
                            Icon(img, contentDescription = desc)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                PasswordStrengthIndicator(password = inputPass)
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .toggleable(
                            value = rememberPass,
                            onValueChange = { rememberPass = it },
                            role = Role.Checkbox
                        )
                ) {
                    Checkbox(
                        checked = rememberPass,
                        onCheckedChange = null
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.label_remember_password),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = unlockAction,
                enabled = inputPass.isNotBlank()
            ) {
                Text(stringResource(R.string.btn_unlock_pdf))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.btn_cancel))
            }
        }
    )
}
