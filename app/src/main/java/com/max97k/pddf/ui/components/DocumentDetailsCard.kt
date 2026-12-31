// Copyright 2026 Max97k. All Rights Reserved.
package com.max97k.pddf.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.max97k.pddf.PdfMetadata
import com.max97k.pddf.R
import com.max97k.pddf.data.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

@Composable
private fun QuickActionChip(
    label: String,
    icon: Painter,
    onClick: () -> Unit,
    emphasized: Boolean = false
) {
    AssistChip(
        onClick = onClick,
        label = { Text(text = label, style = MaterialTheme.typography.labelMedium) },
        leadingIcon = {
            Icon(painter = icon, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize))
        },
        colors = if (emphasized) {
            AssistChipDefaults.assistChipColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                labelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                leadingIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
        } else {
            AssistChipDefaults.assistChipColors()
        },
        border = AssistChipDefaults.assistChipBorder(
            enabled = true,
            borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
    )
}

@Composable
fun DocumentDetailsCard(
    metadata: PdfMetadata,
    modifier: Modifier = Modifier,
    decryptionDurationMs: Long? = null,
    onPreview: (() -> Unit)? = null,
    onReversePages: (() -> Unit)? = null,
    onStamp: (() -> Unit)? = null,
    onSaveAttachment: ((String) -> Unit)? = null,
    onSaveAllAttachments: (() -> Unit)? = null,
    uriHash: Int? = null
) {
    var expanded by remember { mutableStateOf(false) }
    var attachmentsExpanded by remember { mutableStateOf(false) }
    val view = LocalView.current
    val context = LocalContext.current
    var readingProgress by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(uriHash) {
        if (uriHash != null) {
            val percent = withContext(Dispatchers.IO) {
                val progress = AppDatabase.getDatabase(context).readingProgressDao().getProgress(uriHash)
                if (progress != null && progress.totalPages > 0) {
                    ((progress.lastViewedPage.toFloat() / (progress.totalPages - 1).coerceAtLeast(1)) * 100)
                        .roundToInt().coerceIn(0, 100)
                } else null
            }
            readingProgress = percent
        }
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clickable {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_RELEASE)
                expanded = !expanded
            },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Surface(
                        modifier = Modifier.size(36.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(R.drawable.ic_m3_info),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.title_document_details),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                IconButton(onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_RELEASE)
                    expanded = !expanded
                }) {
                    Icon(
                        painter = painterResource(R.drawable.ic_m3_expand_more),
                        contentDescription = stringResource(
                            if (expanded) R.string.content_desc_collapse else R.string.content_desc_expand
                        ),
                        modifier = Modifier.rotate(if (expanded) 180f else 0f)
                    )
                }
            }

            if (onPreview != null || onReversePages != null || onStamp != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onPreview != null) {
                        QuickActionChip(stringResource(R.string.btn_preview_pdf), painterResource(R.drawable.ic_m3_visibility), onPreview, emphasized = true)
                    }
                    if (onReversePages != null) {
                        QuickActionChip(stringResource(R.string.btn_reverse_pages), painterResource(R.drawable.ic_m3_swap_vert), onReversePages)
                    }
                    if (onStamp != null) {
                        QuickActionChip(stringResource(R.string.btn_stamp_pages), painterResource(R.drawable.ic_m3_format_list_numbered), onStamp)
                    }
                }
            }

            if (readingProgress != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Reading progress: $readingProgress%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                )
                Spacer(modifier = Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { (readingProgress ?: 0) / 100f },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }

            if (expanded) {
                Spacer(modifier = Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.label_doc_title, metadata.title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(stringResource(R.string.label_doc_author, metadata.author), style = MaterialTheme.typography.bodyMedium)
                        val pagesText = if (metadata.pageCount > 0) metadata.pageCount.toString() else stringResource(R.string.label_unknown)
                        Text(stringResource(R.string.label_doc_pages, pagesText), style = MaterialTheme.typography.bodyMedium)
                        val fileSizeText = when {
                            metadata.fileSizeMb >= 0.01 -> "${String.format(Locale.US, "%.2f", metadata.fileSizeMb)} MB"
                            metadata.fileSizeMb > 0.0 -> "< 0.01 MB"
                            else -> stringResource(R.string.label_unknown)
                        }
                        Text(stringResource(R.string.label_doc_file_size, fileSizeText), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.label_doc_encryption, metadata.encryptionMethod), style = MaterialTheme.typography.bodyMedium)
                        val printStatus = stringResource(if (metadata.canPrint) R.string.label_printing_allowed else R.string.label_printing_denied)
                        val copyStatus = stringResource(if (metadata.canCopy) R.string.label_copying_allowed else R.string.label_copying_denied)
                        Text(stringResource(R.string.label_doc_permissions, "$printStatus, $copyStatus"), style = MaterialTheme.typography.bodyMedium)

                        if (decryptionDurationMs != null) {
                            Spacer(modifier = Modifier.height(2.dp))
                            val durationSec = decryptionDurationMs / 1000.0
                            val mbps = if (durationSec > 0) metadata.fileSizeMb / durationSec else 0.0
                            Text(
                                text = "Performance: ${decryptionDurationMs}ms (${String.format(Locale.US, "%.2f", mbps)} MB/s)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(stringResource(R.string.label_signatures), style = MaterialTheme.typography.titleSmall)
                if (metadata.signatures.isEmpty()) {
                    Text(stringResource(R.string.label_unsigned), style = MaterialTheme.typography.bodySmall)
                } else {
                    metadata.signatures.forEach { sig ->
                        val validText = stringResource(if (sig.isValid) R.string.label_valid_signature else R.string.label_invalid_signature)
                        Text(stringResource(R.string.label_validity, validText), style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.label_signer, sig.signerName), style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.label_sign_date, sig.signingDate), style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.label_reason, sig.reason), style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.label_location, sig.location), style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.label_cert_subject, sig.certificateSubject), style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.label_cert_issuer, sig.certificateIssuer), style = MaterialTheme.typography.bodySmall)
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                }

                if (metadata.attachments.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_RELEASE)
                            attachmentsExpanded = !attachmentsExpanded
                        },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Attachments (${metadata.attachments.size})", style = MaterialTheme.typography.titleSmall)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (onSaveAllAttachments != null) {
                                TextButton(onClick = onSaveAllAttachments) { Text(stringResource(R.string.btn_save_all)) }
                            }
                            Icon(
                                painter = painterResource(R.drawable.ic_m3_expand_more),
                                contentDescription = stringResource(
                                    if (attachmentsExpanded) R.string.content_desc_collapse else R.string.content_desc_expand
                                ),
                                modifier = Modifier.rotate(if (attachmentsExpanded) 180f else 0f)
                            )
                        }
                    }

                    if (attachmentsExpanded) {
                        metadata.attachments.forEach { attachment ->
                            val attSizeText = when {
                                attachment.sizeBytes > 1024 * 1024 -> String.format(Locale.US, "%.2f MB", attachment.sizeBytes / (1024.0 * 1024.0))
                                attachment.sizeBytes > 1024 -> String.format(Locale.US, "%.2f KB", attachment.sizeBytes / 1024.0)
                                else -> "${attachment.sizeBytes} B"
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(attachment.name, style = MaterialTheme.typography.bodyMedium)
                                    Text("$attSizeText, ${attachment.mimeType}", style = MaterialTheme.typography.bodySmall)
                                }
                                if (onSaveAttachment != null) {
                                    IconButton(onClick = { onSaveAttachment(attachment.name) }) {
                                        Icon(painterResource(R.drawable.ic_m3_download), contentDescription = "Save ${attachment.name}")
                                    }
                                }
                            }
                        }
                    }
                }

                if (metadata.fonts.isNotEmpty() || metadata.hasMissingNonEmbeddedSystemFonts) {
                    Spacer(modifier = Modifier.height(16.dp))
                    var fontsExpanded by remember { mutableStateOf(false) }
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_RELEASE)
                            fontsExpanded = !fontsExpanded
                        },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.title_font_diagnostics), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                Icon(
                                    painter = painterResource(R.drawable.ic_m3_expand_more),
                                    contentDescription = stringResource(
                                        if (fontsExpanded) R.string.content_desc_collapse else R.string.content_desc_expand
                                    ),
                                    modifier = Modifier.rotate(if (fontsExpanded) 180f else 0f)
                                )
                            }
                            if (fontsExpanded) {
                                Spacer(modifier = Modifier.height(8.dp))
                                if (metadata.hasMissingNonEmbeddedSystemFonts) {
                                    Text(stringResource(R.string.warning_missing_fonts), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                }
                                metadata.fonts.forEach { font ->
                                    val subsetText = if (font.isSubset) stringResource(R.string.label_subset) else ""
                                    val embedText = stringResource(if (font.isEmbedded) R.string.label_embedded else R.string.label_not_embedded)
                                    Text(stringResource(R.string.label_font_item, font.name, font.subType, embedText, subsetText), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
