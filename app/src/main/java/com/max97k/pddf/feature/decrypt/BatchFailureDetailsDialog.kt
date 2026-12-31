// Copyright 2026 Max97k. All Rights Reserved.
package com.max97k.pddf.feature.decrypt

import android.net.Uri
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.max97k.pddf.DecryptStatus
import com.max97k.pddf.R
import com.max97k.pddf.domain.model.FailedFileRecord

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchFailureDetailsDialog(
    failedFiles: List<FailedFileRecord>,
    onRetry: (selectedUris: List<Uri>, alternativePassword: String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedUris by remember { mutableStateOf(failedFiles.map { Uri.parse(it.uri) }.toSet()) }
    val passwordState = rememberTextFieldState()
    val password = passwordState.text.toString()
    var passwordVisible by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.title_batch_failure_details)) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.desc_batch_failure_select),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp)
                ) {
                    items(failedFiles) { record ->
                        val uri = Uri.parse(record.uri)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                        ) {
                            Checkbox(
                                checked = selectedUris.contains(uri),
                                onCheckedChange = { checked ->
                                    selectedUris = if (checked) {
                                        selectedUris + uri
                                    } else {
                                        selectedUris - uri
                                    }
                                }
                            )
                            Column(modifier = Modifier.padding(start = 8.dp)) {
                                Text(text = record.fileName, style = MaterialTheme.typography.bodyMedium)
                                val localizedReason = when (record.errorType) {
                                    DecryptStatus.WRONG_PASSWORD -> stringResource(R.string.msg_wrong_password_try_again)
                                    else -> record.message
                                }
                                Text(
                                    text = localizedReason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedSecureTextField(
                    state = passwordState,
                    label = { Text(stringResource(R.string.label_alternative_password)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    textObfuscationMode = if (passwordVisible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                painter = if (passwordVisible) painterResource(R.drawable.ic_m3_visibility) else painterResource(R.drawable.ic_m3_visibility_off),
                                contentDescription = if (passwordVisible) stringResource(R.string.hide_password) else stringResource(R.string.show_password)
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onRetry(selectedUris.toList(), password) },
                enabled = selectedUris.isNotEmpty() && password.isNotBlank()
            ) {
                Text(stringResource(R.string.btn_retry_selected))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(id = R.string.btn_cancel))
            }
        },
        modifier = modifier
    )
}
