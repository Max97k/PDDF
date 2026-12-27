// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.max97k.pddf.R
import com.max97k.pddf.domain.model.StampConfig

@Composable
fun StampConfigDialog(
    onDismiss: () -> Unit,
    onConfirm: (StampConfig) -> Unit
) {
    val formatState = rememberTextFieldState(initialText = "Page %d of %d")
    val positionState = rememberTextFieldState(initialText = "bottom-center")
    val fontSizeState = rememberTextFieldState(initialText = "12.0")
    val marginState = rememberTextFieldState(initialText = "20.0")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.title_configure_page_numbers)) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    state = formatState,
                    label = { Text(stringResource(R.string.label_format_page_numbers)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    state = positionState,
                    label = { Text(stringResource(R.string.label_position_page_numbers)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    state = fontSizeState,
                    label = { Text(stringResource(R.string.label_font_size)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    state = marginState,
                    label = { Text(stringResource(R.string.label_margin)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                val config = StampConfig(
                    format = formatState.text.toString(),
                    position = positionState.text.toString(),
                    fontSize = fontSizeState.text.toString().toFloatOrNull() ?: 12f,
                    margin = marginState.text.toString().toFloatOrNull() ?: 20f
                )
                onConfirm(config)
            }) {
                Text(stringResource(R.string.btn_next))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.btn_cancel))
            }
        }
    )
}
