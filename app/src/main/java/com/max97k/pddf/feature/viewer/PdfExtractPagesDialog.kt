// Copyright 2026 Max97k. All Rights Reserved.
package com.max97k.pddf.feature.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.max97k.pddf.R
import com.max97k.pddf.util.PageRangeParser

@Composable
fun PdfExtractPagesDialog(
    totalPages: Int,
    onDismiss: () -> Unit,
    onSaveAs: (String) -> Unit,
    onShare: (String) -> Unit
) {
    val pageRangeState = rememberTextFieldState()
    val pageRange = pageRangeState.text.toString()

    val parsedPages = PageRangeParser.parse(pageRange, totalPages)
    val isValid = parsedPages.isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_title_extract_pages)) },
        text = {
            Column {
                OutlinedTextField(
                    state = pageRangeState,
                    label = { Text(stringResource(R.string.hint_page_range)) },
                    modifier = Modifier.fillMaxWidth(),
                    lineLimits = TextFieldLineLimits.SingleLine
                )

                val previewText = if (pageRange.isBlank()) {
                    ""
                } else if (isValid) {
                    stringResource(R.string.msg_extracted_pages_preview, parsedPages.size)
                } else {
                    stringResource(R.string.error_invalid_page_range)
                }

                Text(
                    text = previewText,
                    color = if (isValid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSaveAs(pageRange) },
                enabled = isValid
            ) {
                Text(stringResource(R.string.btn_save_as))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.btn_cancel))
                }
                TextButton(
                    onClick = { onShare(pageRange) },
                    enabled = isValid
                ) {
                    Text(stringResource(R.string.btn_share_file))
                }
            }
        }
    )
}
