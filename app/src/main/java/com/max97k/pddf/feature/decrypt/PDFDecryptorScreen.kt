// Copyright 2026 Max97k. All Rights Reserved.
@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class
)

package com.max97k.pddf.feature.decrypt

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.res.painterResource
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.core.layout.WindowSizeClass
import com.max97k.pddf.MainUiAction
import com.max97k.pddf.MainUiState
import com.max97k.pddf.MainViewModel
import com.max97k.pddf.R
import com.max97k.pddf.StatusLevel
import com.max97k.pddf.UiEffect
import com.max97k.pddf.domain.model.AppUpdateStatus
import com.max97k.pddf.domain.model.StampConfig
import com.max97k.pddf.feature.vault.BiometricHelper
import com.max97k.pddf.feature.vault.SavePasswordDialog
import com.max97k.pddf.feature.vault.SavedPasswordListDialog
import com.max97k.pddf.feature.viewer.PdfExtractPagesDialog
import com.max97k.pddf.feature.viewer.PdfViewerDialog
import com.max97k.pddf.print.PdfPrintDocumentAdapter
import com.max97k.pddf.ui.components.AboutDialog
import com.max97k.pddf.ui.components.DocumentDetailsCard
import com.max97k.pddf.ui.components.EmptyStateCard
import com.max97k.pddf.ui.components.PasswordInputSection
import com.max97k.pddf.ui.components.PostDecryptActionSection
import com.max97k.pddf.ui.components.PrivacyShieldOverlay
import com.max97k.pddf.ui.components.SelectedFilesCard
import com.max97k.pddf.ui.components.SettingsBottomSheet
import com.max97k.pddf.ui.components.StampConfigDialog
import com.max97k.pddf.ui.theme.MyApplicationTheme
import com.max97k.pddf.util.FileUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun createDocumentIntent(mimeType: String, title: String): Intent =
    Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = mimeType
        putExtra(Intent.EXTRA_TITLE, title)
    }

private fun openPdfDocumentsIntent(): Intent =
    Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "application/pdf"
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        )
    }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PDFDecryptorScreen(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    windowSizeClass: WindowSizeClass = currentWindowAdaptiveInfo().windowSizeClass
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var currentStampConfig by remember { mutableStateOf<StampConfig?>(null) }

    val stampDocumentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { destUri ->
        if (destUri != null && currentStampConfig != null) {
            viewModel.onAction(MainUiAction.StampPages(destUri, currentStampConfig!!))
        }
    }
    val exportReportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        if (uri != null) {
            viewModel.onAction(MainUiAction.ExportReportToUri(uri, uiState.exportFormat))
        }
    }

    val shareFileLabel by rememberUpdatedState(stringResource(R.string.btn_share_file))
    LaunchedEffect(Unit) {
        viewModel.uiEffect.collect { effect ->
            when (effect) {
                is UiEffect.LaunchCreateExportDocument -> exportReportLauncher.launch(effect.defaultFileName)
                is UiEffect.ShowSnackbar -> scope.launch {
                    val result = snackbarHostState.showSnackbar(effect.message, effect.actionLabel, duration = effect.duration)
                    if (result == SnackbarResult.ActionPerformed) effect.onAction?.invoke()
                }
                is UiEffect.ShowToast -> Toast.makeText(context, effect.message, Toast.LENGTH_SHORT).show()
                is UiEffect.LaunchCreateStampedDocument -> {
                    currentStampConfig = effect.config
                    stampDocumentLauncher.launch(effect.defaultFileName)
                }
                is UiEffect.SharePdf -> {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/pdf"
                        putExtra(Intent.EXTRA_STREAM, effect.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { context.startActivity(Intent.createChooser(shareIntent, shareFileLabel)) }
                }
                else -> Unit
            }
        }
    }

    PDFDecryptorScreen(
        uiState = uiState,
        onAction = viewModel::onAction,
        modifier = modifier,
        snackbarHostState = snackbarHostState,
        windowSizeClass = windowSizeClass,
        viewModel = viewModel
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PDFDecryptorScreen(
    uiState: MainUiState,
    onAction: (MainUiAction) -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    windowSizeClass: WindowSizeClass = currentWindowAdaptiveInfo().windowSizeClass,
    viewModel: MainViewModel? = null
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current

    var showAboutDialog by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var isAppPaused by remember { mutableStateOf(false) }
    var showExtractPagesDialog by remember { mutableStateOf(false) }
    var pendingAttachmentName by remember { mutableStateOf<String?>(null) }
    var pageRangeToExtract by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingManualUpdateLaunch by rememberSaveable { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }

    val openPasswordVault: () -> Unit = {
        val fragmentActivity = context as? FragmentActivity
        if (fragmentActivity != null) {
            BiometricHelper.authenticate(
                activity = fragmentActivity,
                title = context.resources.getString(R.string.biometric_prompt_title),
                subtitle = context.resources.getString(R.string.biometric_prompt_subtitle),
                onSuccess = { onAction(MainUiAction.SetPasswordListDialogVisible(true)) },
                onError = { errorCode, errString ->
                    if (errorCode != androidx.biometric.BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != androidx.biometric.BiometricPrompt.ERROR_NEGATIVE_BUTTON
                    ) {
                        Toast.makeText(context, errString, Toast.LENGTH_SHORT).show()
                    }
                }
            )
        } else {
            onAction(MainUiAction.SetPasswordListDialogVisible(true))
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { isAppPaused = true }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { isAppPaused = false }

    BackHandler(
        enabled = uiState.hasSelectedFiles || uiState.showPasswordListDialog || uiState.showSavePasswordDialog ||
            uiState.showAutoUnlockPasswordPrompt || uiState.previewPdfUri != null || showAboutDialog
    ) {
        when {
            showAboutDialog -> showAboutDialog = false
            uiState.previewPdfUri != null -> onAction(MainUiAction.SetPreviewPdfUri(null))
            uiState.showPasswordListDialog -> onAction(MainUiAction.SetPasswordListDialogVisible(false))
            uiState.showSavePasswordDialog -> onAction(MainUiAction.SetSavePasswordDialogVisible(false))
            uiState.showAutoUnlockPasswordPrompt -> onAction(MainUiAction.DismissAutoUnlockPrompt)
            uiState.hasSelectedFiles -> onAction(MainUiAction.ClearSelectedFiles)
        }
    }

    val versionName = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0.1.0"
    }
    LaunchedEffect(versionName) {
        val shouldShow = withContext(Dispatchers.IO) {
            val sharedPrefs = context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
            val lastSeen = sharedPrefs.getString("last_seen_version", null)
            if (lastSeen != versionName) {
                sharedPrefs.edit().putString("last_seen_version", versionName).apply()
                true
            } else false
        }
        if (shouldShow) showAboutDialog = true
    }

    val isSecureModeActive = uiState.isSecureModeActive
    val activity = context as? Activity
    DisposableEffect(isSecureModeActive) {
        if (isSecureModeActive) {
            activity?.window?.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
            activity?.window?.setBackgroundDrawable(ColorDrawable(android.graphics.Color.BLACK))
            activity?.setTaskDescription(ActivityManager.TaskDescription.Builder().setPrimaryColor(android.graphics.Color.BLACK).build())
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            activity?.window?.setBackgroundDrawable(null)
            activity?.setTaskDescription(ActivityManager.TaskDescription.Builder().setPrimaryColor(0).build())
        }
        onDispose {}
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uris = mutableListOf<Uri>()
            result.data?.clipData?.let { clip ->
                for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
            } ?: result.data?.data?.let { uris.add(it) }
            if (uris.isNotEmpty()) {
                val takeFlags = (result.data?.flags ?: 0) and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                if (takeFlags != 0) uris.forEach { FileUtils.takePersistableUriPermissionSafely(context, it, takeFlags) }
                onAction(MainUiAction.SelectFiles(uris))
            }
        }
    }

    val openDocumentTreeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) result.data?.data?.let { onAction(MainUiAction.DecryptToDirectory(it)) }
    }
    val createZipDocumentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) result.data?.data?.let { onAction(MainUiAction.DecryptToZip(it)) }
    }
    val createAttachmentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val destUri = result.data?.data
            val attName = pendingAttachmentName
            if (destUri != null && attName != null) onAction(MainUiAction.SaveAttachmentToUri(destUri, attName))
            pendingAttachmentName = null
        }
    }
    val saveAllAttachmentsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { treeUri ->
                context.contentResolver.takePersistableUriPermission(
                    treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                onAction(MainUiAction.SaveAllAttachmentsToDirectory(treeUri))
            }
        }
    }
    val createDocumentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) result.data?.data?.let { onAction(MainUiAction.DecryptToUri(it)) }
    }
    val extractPdfDocumentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val destUri = result.data?.data
            val sourceUri = uiState.previewPdfUri
            val range = pageRangeToExtract
            if (destUri != null && sourceUri != null && range != null && viewModel != null) {
                scope.launch {
                    val res = viewModel.extractPages(sourceUri.toString(), destUri.toString(), range)
                    Toast.makeText(context, if (res.isSuccess) "Pages extracted successfully" else "Extraction failed", Toast.LENGTH_SHORT).show()
                }
            }
            pageRangeToExtract = null
        }
    }
    val savePreviewDocumentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val destUri = result.data?.data
            val sourceUri = uiState.previewPdfUri
            if (destUri != null && sourceUri != null) onAction(MainUiAction.CopyUriStream(sourceUri, destUri))
        }
    }
    val updateLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK && uiState.appUpdateStatus is AppUpdateStatus.Downloading) {
            onAction(MainUiAction.SilentCheckForUpdates)
        }
    }
    val exportVaultLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) result.data?.data?.let { onAction(MainUiAction.ExportVault(it)) }
    }
    val importVaultLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) result.data?.data?.let { onAction(MainUiAction.ImportVault(it)) }
    }

    LaunchedEffect(uiState.appUpdateStatus, pendingManualUpdateLaunch) {
        when (uiState.appUpdateStatus) {
            is AppUpdateStatus.Available -> if (pendingManualUpdateLaunch) {
                pendingManualUpdateLaunch = false
                onAction(MainUiAction.StartFlexibleUpdate(updateLauncher))
            }
            is AppUpdateStatus.UpToDate, is AppUpdateStatus.Failed, is AppUpdateStatus.Downloading -> pendingManualUpdateLaunch = false
            is AppUpdateStatus.Downloaded -> {
                pendingManualUpdateLaunch = false
                val res = snackbarHostState.showSnackbar(
                    message = context.resources.getString(R.string.status_update_downloaded),
                    actionLabel = context.resources.getString(R.string.btn_restart_update),
                    duration = SnackbarDuration.Indefinite
                )
                if (res == SnackbarResult.ActionPerformed) onAction(MainUiAction.CompleteAppUpdate)
            }
            else -> Unit
        }
    }

    val dragAndDropTarget = remember {
        object : DragAndDropTarget {
            override fun onStarted(event: DragAndDropEvent) {}
            override fun onEntered(event: DragAndDropEvent) { isDragging = true }
            override fun onExited(event: DragAndDropEvent) { isDragging = false }
            override fun onEnded(event: DragAndDropEvent) { isDragging = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                isDragging = false
                val dragEvent = event.toAndroidDragEvent()
                val clipData = dragEvent.clipData ?: return false
                (context as? Activity)?.requestDragAndDropPermissions(dragEvent)
                val uris = (0 until clipData.itemCount).mapNotNull { clipData.getItemAt(it).uri }
                if (uris.isNotEmpty()) { onAction(MainUiAction.SelectFiles(uris)); return true }
                return false
            }
        }
    }

    LaunchedEffect(uiState.statusMessage) {
        when (uiState.statusLevel) {
            StatusLevel.ERROR -> view.performHapticFeedback(HapticFeedbackConstants.REJECT)
            StatusLevel.SUCCESS -> view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            else -> Unit
        }
    }

    val isExpandedLayout =
        windowSizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND) &&
            windowSizeClass.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    Box(
        modifier = modifier
            .fillMaxSize()
            .focusRequester(focusRequester)
            .focusable()
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyUp) {
                    when {
                        event.isCtrlPressed && event.key == Key.O -> {
                            onAction(MainUiAction.RequestFilePicker); true
                        }
                        event.isCtrlPressed && event.key == Key.P && uiState.previewPdfUri != null -> {
                            val pm = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager
                            val name = uiState.selectedFileNames.firstOrNull() ?: "PDDF_Document"
                            pm?.print(name, PdfPrintDocumentAdapter(context, uiState.previewPdfUri, name), PrintAttributes.Builder().build())
                            true
                        }
                        event.key == Key.Escape -> when {
                            uiState.previewPdfUri != null -> { onAction(MainUiAction.SetPreviewPdfUri(null)); true }
                            uiState.showAutoUnlockPasswordPrompt -> { onAction(MainUiAction.DismissAutoUnlockPrompt); true }
                            else -> false
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .dragAndDropTarget(
                    shouldStartDragAndDrop = { it.toAndroidDragEvent().clipDescription?.hasMimeType("application/pdf") == true },
                    target = dragAndDropTarget
                )
                .background(if (isDragging) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f) else MaterialTheme.colorScheme.background)
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = if (isLandscape) 12.dp else 24.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = if (isLandscape) 8.dp else 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(40.dp)) {
                            val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    Box(contentAlignment = Alignment.Center) {
                                Icon(painterResource(R.drawable.ic_m3_lock), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(22.dp))
                            }
                        }
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(onClick = openPasswordVault) {
                            Icon(painterResource(R.drawable.ic_m3_list), stringResource(R.string.content_desc_saved_passwords), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { showSettingsSheet = true }) {
                            Icon(painterResource(R.drawable.ic_m3_settings), stringResource(R.string.content_desc_settings), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { showAboutDialog = true }) {
                            Icon(painterResource(R.drawable.ic_m3_help_outline), stringResource(R.string.content_desc_about), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                if (uiState.appUpdateStatus is AppUpdateStatus.Available ||
                    uiState.appUpdateStatus is AppUpdateStatus.Downloading ||
                    uiState.appUpdateStatus is AppUpdateStatus.Downloaded
                ) {
                    AppUpdateBannerCard(
                        status = uiState.appUpdateStatus,
                        onStartUpdate = { onAction(MainUiAction.StartFlexibleUpdate(updateLauncher)) },
                        onCompleteUpdate = { onAction(MainUiAction.CompleteAppUpdate) },
                        modifier = Modifier.padding(bottom = 12.dp)
                    )
                }

                val onSelectPdfsClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    openDocumentLauncher.launch(openPdfDocumentsIntent())
                }
                val onSaveAttachmentClick: (String) -> Unit = { attachmentName ->
                    val att = uiState.selectedMetadata?.attachments?.find { it.name == attachmentName }
                    if (att != null) {
                        pendingAttachmentName = att.name
                        createAttachmentLauncher.launch(createDocumentIntent(att.mimeType, att.name))
                    }
                }
                val onSaveAllAttachmentsClick = {
                    saveAllAttachmentsLauncher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))
                }
                val onSaveAsSingleClick = {
                    createDocumentLauncher.launch(createDocumentIntent("application/pdf", uiState.selectedFileNames.firstOrNull() ?: "decrypted.pdf"))
                }
                val onSaveAsBatchClick = {
                    openDocumentTreeLauncher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))
                }
                val onSaveAsZipClick = {
                    createZipDocumentLauncher.launch(createDocumentIntent("application/zip", "decrypted_batch.zip"))
                }

                if (isExpandedLayout) {
                    Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        Column(
                            modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            DocumentSelectionPane(
                                uiState = uiState,
                                onSelectPdfs = onSelectPdfsClick,
                                onAction = onAction,
                                onSaveAttachment = onSaveAttachmentClick,
                                onSaveAllAttachments = onSaveAllAttachmentsClick
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            DecryptionControlsPane(
                                uiState = uiState,
                                showEmptyPlaceholder = true,
                                onAction = onAction,
                                onOpenPasswordVault = openPasswordVault,
                                onSaveAsSingle = onSaveAsSingleClick,
                                onSaveAsBatch = onSaveAsBatchClick,
                                onSaveAsZip = onSaveAsZipClick
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = if (isLandscape) Arrangement.Top else Arrangement.Center
                    ) {
                        DocumentSelectionPane(
                            uiState = uiState,
                            onSelectPdfs = onSelectPdfsClick,
                            onAction = onAction,
                            onSaveAttachment = onSaveAttachmentClick,
                            onSaveAllAttachments = onSaveAllAttachmentsClick
                        )
                        DecryptionControlsPane(
                            uiState = uiState,
                            showEmptyPlaceholder = false,
                            onAction = onAction,
                            onOpenPasswordVault = openPasswordVault,
                            onSaveAsSingle = onSaveAsSingleClick,
                            onSaveAsBatch = onSaveAsBatchClick,
                            onSaveAsZip = onSaveAsZipClick
                        )
                    }
                }
            }
            PrivacyShieldOverlay(isVisible = uiState.screenshotProtectionEnabled && isAppPaused)
        }

        if (showSettingsSheet) {
            SettingsBottomSheet(
                currentTheme = uiState.themeMode,
                currentDensity = uiState.densityMode,
                currentBatchNotificationPreference = uiState.batchNotificationPreference,
                screenshotProtectionEnabled = uiState.screenshotProtectionEnabled,
                currentAutoLockDuration = uiState.autoLockDuration,
                onThemeSelected = { onAction(MainUiAction.SetTheme(it)) },
                onDensitySelected = { onAction(MainUiAction.SetDensityMode(it)) },
                onBatchNotificationSelected = { onAction(MainUiAction.SetBatchNotificationPreference(it)) },
                onScreenshotProtectionToggled = { onAction(MainUiAction.SetScreenshotProtection(it)) },
                onExportCsv = { onAction(MainUiAction.RequestExportCsv) },
                onExportJson = { onAction(MainUiAction.RequestExportJson) },
                onAutoLockDurationSelected = { onAction(MainUiAction.SetAutoLockDuration(it)) },
                onDismiss = { showSettingsSheet = false }
            )
        }

        if (uiState.previewPdfUri != null) {
            val shareFileTitle = stringResource(R.string.btn_share_file)
            PdfViewerDialog(
                uri = uiState.previewPdfUri,
                title = uiState.selectedFileNames.firstOrNull() ?: "",
                onDismiss = { onAction(MainUiAction.SetPreviewPdfUri(null)) },
                onRotateAll = { onAction(MainUiAction.RotatePreview(it)) },
                onShare = {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/pdf"
                        putExtra(Intent.EXTRA_STREAM, uiState.previewPdfUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { context.startActivity(Intent.createChooser(intent, shareFileTitle)) }
                },
                onSaveAs = {
                    savePreviewDocumentLauncher.launch(
                        createDocumentIntent("application/pdf", uiState.selectedFileNames.firstOrNull() ?: "decrypted.pdf")
                    )
                },
                onAddWatermark = { onAction(MainUiAction.AddWatermark(uiState.previewPdfUri, it)) },
                onExtract = { showExtractPagesDialog = true }
            )
        }

        if (showExtractPagesDialog && viewModel != null && uiState.previewPdfUri != null) {
            val previewUri = uiState.previewPdfUri
            val metadataPages = uiState.selectedMetadata?.pageCount ?: 0
            val totalPages by produceState(initialValue = metadataPages, key1 = previewUri, key2 = metadataPages) {
                if (metadataPages <= 0) {
                    value = withContext(Dispatchers.IO) {
                        runCatching {
                            context.contentResolver.openFileDescriptor(previewUri, "r")?.use { pfd ->
                                PdfRenderer(pfd).use { it.pageCount }
                            } ?: 0
                        }.getOrDefault(0)
                    }
                }
            }
            val shareFileTitle = stringResource(R.string.btn_share_file)
            PdfExtractPagesDialog(
                totalPages = totalPages,
                onDismiss = { showExtractPagesDialog = false },
                onSaveAs = { pageRange ->
                    showExtractPagesDialog = false
                    pageRangeToExtract = pageRange
                    extractPdfDocumentLauncher.launch(
                        createDocumentIntent("application/pdf", "extracted_${uiState.selectedFileNames.firstOrNull() ?: "document"}.pdf")
                    )
                },
                onShare = { pageRange ->
                    showExtractPagesDialog = false
                    scope.launch {
                        runCatching {
                            val tempUri = viewModel.createTempFile("extracted_", ".pdf")
                            val extractResult = viewModel.extractPages(uiState.previewPdfUri.toString(), tempUri, pageRange)
                            if (extractResult.isSuccess) {
                                val shareUri = viewModel.getShareableUri(tempUri)
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "application/pdf"
                                    putExtra(Intent.EXTRA_STREAM, Uri.parse(shareUri))
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, shareFileTitle))
                            } else {
                                Toast.makeText(context, "Extraction failed", Toast.LENGTH_SHORT).show()
                            }
                        }.onFailure {
                            Toast.makeText(context, "Extraction error", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            )
        }
    }

    if (uiState.showReEncryptDialog) {
        ReEncryptPasswordDialog(
            onConfirm = { onAction(MainUiAction.SubmitReEncrypt(it)) },
            onDismiss = { onAction(MainUiAction.DismissReEncryptDialog) }
        )
    }
    if (uiState.showSavePasswordDialog) {
        SavePasswordDialog(
            currentPassword = uiState.password,
            onDismiss = { onAction(MainUiAction.SetSavePasswordDialogVisible(false)) },
            onSave = { name, pass -> onAction(MainUiAction.SavePassword(name, pass)) }
        )
    }
    if (uiState.showPasswordListDialog) {
        SavedPasswordListDialog(
            savedPasswords = uiState.savedPasswords,
            densityMode = uiState.densityMode,
            onDismiss = { onAction(MainUiAction.SetPasswordListDialogVisible(false)) },
            onSelectPassword = { onAction(MainUiAction.SelectSavedPassword(it)) },
            onExportClick = { exportVaultLauncher.launch(createDocumentIntent("application/json", "vault.json")) },
            onImportClick = {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "application/octet-stream"))
                }
                importVaultLauncher.launch(intent)
            },
            onDeletePassword = { savedPass ->
                onAction(MainUiAction.DeletePassword(savedPass))
                scope.launch {
                    val res = snackbarHostState.showSnackbar(
                        message = context.resources.getString(R.string.msg_password_deleted),
                        actionLabel = context.resources.getString(R.string.btn_undo),
                        duration = SnackbarDuration.Short
                    )
                    if (res == SnackbarResult.ActionPerformed) onAction(MainUiAction.RestorePassword(savedPass))
                }
            }
        )
    }
    if (uiState.batchState.isProcessing) {
        BatchProgressDialog(
            progress = uiState.batchState.progress,
            total = uiState.batchState.total,
            onCancel = { onAction(MainUiAction.CancelBatch) }
        )
    }
    if (uiState.showBatchFailureDialog) {
        BatchFailureDetailsDialog(
            failedFiles = uiState.batchState.failedFiles,
            onRetry = { uris, altPass -> onAction(MainUiAction.RetryFailedBatchItems(uris, altPass)) },
            onDismiss = { onAction(MainUiAction.SetBatchFailureDialogVisible(false)) }
        )
    }
    if (uiState.showAutoUnlockPasswordPrompt) {
        AutoUnlockPasswordDialog(
            fileName = uiState.autoUnlockFileName,
            errorMessage = uiState.autoUnlockErrorMessage,
            onUnlock = { pass, remember -> onAction(MainUiAction.UnlockWithManualPassword(pass, remember)) },
            onDismiss = { onAction(MainUiAction.DismissAutoUnlockPrompt) }
        )
    }
    if (uiState.showStampDialog) {
        StampConfigDialog(
            onDismiss = { onAction(MainUiAction.SetStampDialogVisible(false)) },
            onConfirm = { config ->
                onAction(MainUiAction.SetStampDialogVisible(false))
                onAction(MainUiAction.RequestStampSaveAsPicker(config))
            }
        )
    }
    if (showAboutDialog) {
        AboutDialog(
            versionName = versionName,
            appUpdateStatus = uiState.appUpdateStatus,
            onCheckForUpdates = {
                pendingManualUpdateLaunch = true
                onAction(MainUiAction.CheckForUpdates)
            },
            onStartUpdate = { onAction(MainUiAction.StartFlexibleUpdate(updateLauncher)) },
            onCompleteUpdate = { onAction(MainUiAction.CompleteAppUpdate) },
            onDismiss = {
                pendingManualUpdateLaunch = false
                showAboutDialog = false
                if (uiState.appUpdateStatus is AppUpdateStatus.Failed || uiState.appUpdateStatus is AppUpdateStatus.UpToDate) {
                    onAction(MainUiAction.ResetAppUpdateStatus)
                }
            }
        )
    }
}

@Composable
private fun DocumentSelectionPane(
    uiState: MainUiState,
    onSelectPdfs: () -> Unit,
    onAction: (MainUiAction) -> Unit,
    onSaveAttachment: (String) -> Unit,
    onSaveAllAttachments: () -> Unit
) {
    Button(onClick = onSelectPdfs, modifier = Modifier.fillMaxWidth().height(56.dp)) {
        Icon(painterResource(R.drawable.ic_m3_folder), contentDescription = null)
        Spacer(modifier = Modifier.width(8.dp))
        Text(stringResource(R.string.btn_select_pdfs))
    }

    AnimatedContent(
        targetState = uiState.hasSelectedFiles,
        transitionSpec = {
            (fadeIn(tween(220, delayMillis = 90)) + expandVertically()).togetherWith(fadeOut(tween(90)) + shrinkVertically())
        },
        label = "DocumentSelectionAnimation"
    ) { hasFiles ->
        if (hasFiles) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(modifier = Modifier.height(16.dp))
                SelectedFilesCard(
                    fileNames = uiState.selectedFileNames,
                    fileCount = uiState.fileCount,
                    onClear = { onAction(MainUiAction.ClearSelectedFiles) }
                )
                AnimatedVisibility(visible = uiState.selectedMetadata != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                    Column {
                        Spacer(modifier = Modifier.height(12.dp))
                        uiState.selectedMetadata?.let { metadata ->
                            DocumentDetailsCard(
                                metadata = metadata,
                                decryptionDurationMs = uiState.lastDecryptionDurationMs,
                                onPreview = uiState.activePreviewUri?.let { uri -> { onAction(MainUiAction.SetPreviewPdfUri(uri)) } },
                                onReversePages = uiState.activePreviewUri?.let { uri -> { onAction(MainUiAction.ReversePages(uri)) } },
                                onStamp = { onAction(MainUiAction.SetStampDialogVisible(true)) },
                                onSaveAttachment = onSaveAttachment,
                                onSaveAllAttachments = onSaveAllAttachments,
                                uriHash = uiState.selectedUris.firstOrNull()?.toString()?.hashCode()
                            )
                        }
                    }
                }
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(modifier = Modifier.height(16.dp))
                EmptyStateCard()
            }
        }
    }
}

@Composable
private fun DecryptionControlsPane(
    uiState: MainUiState,
    showEmptyPlaceholder: Boolean,
    onAction: (MainUiAction) -> Unit,
    onOpenPasswordVault: () -> Unit,
    onSaveAsSingle: () -> Unit,
    onSaveAsBatch: () -> Unit,
    onSaveAsZip: () -> Unit
) {
    if (!uiState.hasSelectedFiles) {
        if (showEmptyPlaceholder) {
            Card(
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.title_password_actions), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(stringResource(R.string.desc_password_actions), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            }
        }
        return
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (!showEmptyPlaceholder) Spacer(modifier = Modifier.height(12.dp))
        PasswordInputSection(
            password = uiState.password,
            passwordVisible = uiState.passwordVisible,
            onPasswordChange = { onAction(MainUiAction.UpdatePassword(it)) },
            onTogglePasswordVisible = { onAction(MainUiAction.TogglePasswordVisibility) },
            onOpenPasswordList = onOpenPasswordVault,
            onOpenSavePassword = { onAction(MainUiAction.SetSavePasswordDialogVisible(true)) }
        )
        Spacer(modifier = Modifier.height(24.dp))
        if (uiState.isProcessing && !uiState.batchState.isProcessing) {
            CircularProgressIndicator(modifier = Modifier.size(48.dp), color = MaterialTheme.colorScheme.primary, strokeWidth = 4.dp)
        } else if (!uiState.isProcessing) {
            DecryptActionButtons(uiState, onAction, onSaveAsSingle, onSaveAsBatch, onSaveAsZip)
        }
        if (uiState.statusMessage != null) {
            Spacer(modifier = Modifier.height(20.dp))
            StatusBannerCard(uiState.statusMessage, uiState.statusLevel)
            Spacer(modifier = Modifier.height(16.dp))
            PostDecryptActionSection(
                previewUri = uiState.activePreviewUri,
                lastDecryptedUri = uiState.lastDecryptedUri,
                onPreviewClick = { uiState.activePreviewUri?.let { onAction(MainUiAction.SetPreviewPdfUri(it)) } },
                onProtectClick = { uiState.lastDecryptedUri?.let { onAction(MainUiAction.RequestReEncrypt(it)) } }
            )
            if (uiState.batchState.failedFiles.isNotEmpty() && !uiState.batchState.isProcessing) {
                Spacer(modifier = Modifier.height(16.dp))
                Button(onClick = { onAction(MainUiAction.SetBatchFailureDialogVisible(true)) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.btn_view_details_retry))
                }
            }
        }
    }
}

@Composable
private fun AppUpdateBannerCard(
    status: AppUpdateStatus,
    onStartUpdate: () -> Unit,
    onCompleteUpdate: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDownloaded = status is AppUpdateStatus.Downloaded
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isDownloaded) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer
        ),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(
                    painterResource(R.drawable.ic_m3_system_update),
                    contentDescription = null,
                    tint = if (isDownloaded) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
                )
                Column(modifier = Modifier.weight(1f)) {
                    val label = when (status) {
                        is AppUpdateStatus.Available -> stringResource(R.string.status_update_available, status.availableVersionCode.toString())
                        is AppUpdateStatus.Downloading -> stringResource(R.string.status_update_downloading, status.progressPercent)
                        is AppUpdateStatus.Downloaded -> stringResource(R.string.status_update_downloaded)
                        else -> ""
                    }
                    Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    if (status is AppUpdateStatus.Downloading) {
                        Spacer(modifier = Modifier.height(6.dp))
                        if (status.totalBytesToDownload > 0L) LinearProgressIndicator(progress = { status.progressPercent / 100f }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            when (status) {
                is AppUpdateStatus.Available -> { Spacer(Modifier.width(8.dp)); Button(onClick = onStartUpdate) { Text(stringResource(R.string.btn_update_now)) } }
                is AppUpdateStatus.Downloaded -> { Spacer(Modifier.width(8.dp)); Button(onClick = onCompleteUpdate) { Text(stringResource(R.string.btn_restart_update)) } }
                else -> Unit
            }
        }
    }
}

@Composable
private fun StatusBannerCard(
    statusMessage: String,
    statusLevel: StatusLevel,
    modifier: Modifier = Modifier
) {
    val (containerColor, contentColor, icon) = when (statusLevel) {
        StatusLevel.ERROR -> Triple(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer, painterResource(R.drawable.ic_m3_error))
        StatusLevel.WARNING -> Triple(MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer, painterResource(R.drawable.ic_m3_warning))
        StatusLevel.INFO -> Triple(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer, painterResource(R.drawable.ic_m3_help_outline))
        else -> Triple(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, painterResource(R.drawable.ic_m3_check_circle))
    }
    val displayMessage = if ('\n' !in statusMessage) {
        statusMessage
            .removePrefix("✅")
            .removePrefix("⚠️")
            .removePrefix("⚠")
            .removePrefix("❌")
            .trimStart()
    } else {
        statusMessage
    }
    Card(modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = containerColor)) {
        Row(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(24.dp))
            Text(
                text = displayMessage,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = contentColor,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun DecryptActionButtons(
    uiState: MainUiState,
    onAction: (MainUiAction) -> Unit,
    onSaveAsSingle: () -> Unit,
    onSaveAsBatch: () -> Unit,
    onSaveAsZip: () -> Unit
) {
    val view = LocalView.current
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (uiState.isSingleFile) {
            Button(
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    uiState.selectedUris.firstOrNull()?.let { onAction(MainUiAction.DecryptAndPreview(it, uiState.password)) }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                enabled = uiState.password.isNotEmpty(),
                shape = RoundedCornerShape(16.dp)
            ) {
                Icon(painterResource(R.drawable.ic_m3_visibility), contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.btn_decrypt_and_preview), textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
            }
        }
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM); onAction(MainUiAction.DecryptInPlace) },
                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 52.dp),
                enabled = uiState.password.isNotEmpty(),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                border = BorderStroke(1.dp, if (uiState.password.isNotEmpty()) MaterialTheme.colorScheme.error.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant)
            ) {
                Text(stringResource(R.string.btn_overwrite), textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
            }
            FilledTonalButton(
                onClick = { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM); if (uiState.isBatch) onSaveAsBatch() else onSaveAsSingle() },
                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 52.dp),
                enabled = uiState.password.isNotEmpty(),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text(stringResource(R.string.btn_save_as), textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
            }
            if (uiState.isBatch) {
                FilledTonalButton(
                    onClick = { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM); onSaveAsZip() },
                    modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 52.dp),
                    enabled = uiState.password.isNotEmpty(),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                ) {
                    Text(stringResource(R.string.btn_save_as_zip), textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
fun PDFDecryptorRoute(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    windowSizeClass: WindowSizeClass = currentWindowAdaptiveInfo().windowSizeClass
) {
    PDFDecryptorScreen(viewModel = viewModel, modifier = modifier, snackbarHostState = snackbarHostState, windowSizeClass = windowSizeClass)
}

@Preview(showBackground = true)
@Composable
fun PDFDecryptorScreenPreview() {
    MyApplicationTheme {
        PDFDecryptorScreen(uiState = MainUiState(), onAction = {})
    }
}
