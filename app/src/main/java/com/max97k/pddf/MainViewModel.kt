// Copyright 2026 Max97k. All Rights Reserved.
package com.max97k.pddf

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.max97k.pddf.data.DensityMode
import com.max97k.pddf.data.NotificationPreference
import com.max97k.pddf.data.PasswordEntity
import com.max97k.pddf.data.PasswordRepository
import com.max97k.pddf.data.SecurityPreferences
import com.max97k.pddf.data.ThemeMode
import com.max97k.pddf.data.ThemePreferences
import com.max97k.pddf.di.IoDispatcher
import com.max97k.pddf.domain.model.AppUpdateStatus
import com.max97k.pddf.domain.repository.PdfRepository
import com.max97k.pddf.domain.usecase.AutoUnlockUseCase
import com.max97k.pddf.domain.usecase.BatchProcessUseCase
import com.max97k.pddf.domain.usecase.CheckAppUpdateUseCase
import com.max97k.pddf.domain.usecase.DecryptPdfUseCase
import com.max97k.pddf.domain.usecase.ExportMetadataReportUseCase
import com.max97k.pddf.domain.usecase.ExtractAttachmentsUseCase
import com.max97k.pddf.domain.usecase.PasswordVaultUseCase
import com.max97k.pddf.domain.usecase.ReversePdfPagesUseCase
import com.max97k.pddf.domain.usecase.StampPageNumbersUseCase
import com.max97k.pddf.util.FileUtils
import com.max97k.pddf.util.MemoryUtils
import com.max97k.pddf.util.Result
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

enum class DecryptStatus {
    SUCCESS,
    NOT_ENCRYPTED,
    WRONG_PASSWORD,
    UNSUPPORTED_ENCRYPTION,
    ERROR
}

enum class ConflictMode {
    OVERWRITE,
    SAVE_AS_COPY
}

@HiltViewModel
class MainViewModel @Inject constructor(
    application: Application,
    private val repository: PasswordRepository,
    private val themePreferences: ThemePreferences,
    private val securityPreferences: SecurityPreferences,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val decryptPdfUseCase: DecryptPdfUseCase,
    private val passwordVaultUseCase: PasswordVaultUseCase,
    private val autoUnlockUseCase: AutoUnlockUseCase,
    private val batchProcessUseCase: BatchProcessUseCase,
    private val checkAppUpdateUseCase: CheckAppUpdateUseCase,
    private val pdfRepository: PdfRepository,
    private val reversePdfPagesUseCase: ReversePdfPagesUseCase,
    private val stampPageNumbersUseCase: StampPageNumbersUseCase,
    private val extractAttachmentsUseCase: ExtractAttachmentsUseCase,
    private val exportMetadataReportUseCase: ExportMetadataReportUseCase
) : AndroidViewModel(application) {

    val themeMode: StateFlow<ThemeMode> = themePreferences.themeMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ThemeMode.SYSTEM)

    val densityMode: StateFlow<DensityMode> = themePreferences.densityMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DensityMode.STANDARD)

    val savedPasswords: StateFlow<ImmutableList<PasswordEntity>> = passwordVaultUseCase.allPasswords
        .map { if (it is Result.Success) it.data.toImmutableList() else persistentListOf() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), persistentListOf())

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    val requestOpenDocumentPicker = MutableStateFlow(false)

    private val _uiEffect = MutableSharedFlow<UiEffect>(extraBufferCapacity = 16)
    val uiEffect: SharedFlow<UiEffect> = _uiEffect.asSharedFlow()

    private var lastOutputDirectoryUri: Uri? = null
    private var lastBatchWasInPlace: Boolean = false
    private var batchJob: Job? = null
    private var backgroundTime: Long = 0L
    private var lastInteractionTime: Long = 0L
    private var autoLockJob: Job? = null
    private val prefs = application.getSharedPreferences("pdf_decryptor_prefs", Context.MODE_PRIVATE)
    private var pdfBoxInitJob: Job? = null

    init {
        pdfBoxInitJob = viewModelScope.launch(ioDispatcher) {
            PDFBoxResourceLoader.init(application)
        }

        viewModelScope.launch(ioDispatcher) {
            val savedRemember = prefs.getBoolean("remember_conflict_choice", false)
            val savedModeStr = prefs.getString("conflict_mode", ConflictMode.SAVE_AS_COPY.name)
            val savedMode = runCatching {
                ConflictMode.valueOf(savedModeStr ?: ConflictMode.SAVE_AS_COPY.name)
            }.getOrDefault(ConflictMode.SAVE_AS_COPY)
            val activeMode = if (savedRemember) savedMode else ConflictMode.SAVE_AS_COPY
            _uiState.update { it.copy(rememberConflictChoice = savedRemember, conflictMode = activeMode) }
        }

        viewModelScope.launch {
            combine(
                themePreferences.themeMode,
                themePreferences.densityMode,
                passwordVaultUseCase.allPasswords.map {
                    if (it is Result.Success) it.data.toImmutableList() else persistentListOf()
                },
                securityPreferences.screenshotProtection,
                checkAppUpdateUseCase.updateStatus,
                securityPreferences.batchNotificationPreference,
                securityPreferences.autoLockDuration
            ) { params ->
                @Suppress("UNCHECKED_CAST")
                Triple(
                    Triple(params[0] as ThemeMode, params[1] as DensityMode, params[2] as ImmutableList<PasswordEntity>),
                    Triple(params[3] as Boolean, params[4] as AppUpdateStatus, params[5] as NotificationPreference),
                    params[6] as Long
                )
            }.collect { (t1, t2, autoLockDur) ->
                _uiState.update {
                    it.copy(
                        themeMode = t1.first,
                        densityMode = t1.second,
                        savedPasswords = t1.third,
                        screenshotProtectionEnabled = t2.first,
                        appUpdateStatus = t2.second,
                        batchNotificationPreference = t2.third,
                        autoLockDuration = autoLockDur
                    )
                }
            }
        }
    }

    private suspend fun ensurePdfBoxInitialized() {
        pdfBoxInitJob?.join()
    }

    suspend fun extractPages(sourceUri: String, destUri: String, pageRange: String): kotlin.Result<Int> =
        decryptPdfUseCase.extractPages(sourceUri, destUri, pageRange)

    suspend fun createTempFile(prefix: String, suffix: String = ".pdf"): String =
        decryptPdfUseCase.createTempFile(prefix, suffix)

    suspend fun getShareableUri(fileUri: String): String =
        pdfRepository.getShareableUri(fileUri)

    fun emitEffect(effect: UiEffect) {
        if (!_uiEffect.tryEmit(effect)) {
            viewModelScope.launch { _uiEffect.emit(effect) }
        }
    }

    fun onAction(action: MainUiAction) {
        val app = getApplication<Application>()
        when (action) {
            is MainUiAction.SelectFiles -> {
                setSelectedUris(app, action.uris)
                if (action.uris.size == 1) handleExternalPdfIntent(app, action.uris.first())
            }
            is MainUiAction.ClearSelectedFiles -> {
                setSelectedUris(app, emptyList())
                clearSensitiveData()
            }
            is MainUiAction.RequestFilePicker -> triggerOpenDocumentPicker()
            is MainUiAction.ClearPassword -> clearSensitiveData()
            is MainUiAction.UpdatePassword -> _uiState.update { it.copy(password = action.password) }
            is MainUiAction.TogglePasswordVisibility -> _uiState.update { it.copy(passwordVisible = !it.passwordVisible) }
            is MainUiAction.DecryptInPlace -> decryptPdfsInPlace(app, _uiState.value.selectedUris, _uiState.value.password)
            is MainUiAction.DecryptToDirectory -> decryptPdfsToDirectory(app, _uiState.value.selectedUris, action.outputDirectoryUri, _uiState.value.password, _uiState.value.conflictMode)
            is MainUiAction.DecryptToZip -> decryptPdfsToZip(app, _uiState.value.selectedUris, action.destUri, _uiState.value.password)
            is MainUiAction.DecryptToUri -> decryptPdfToUri(app, _uiState.value.selectedUris.firstOrNull() ?: return, action.destUri, _uiState.value.password)
            is MainUiAction.DecryptAndPreview -> decryptAndPreview(app, action.uri, action.passwordValue)
            is MainUiAction.RequestSaveAsPicker -> handleSaveAsRequest()
            is MainUiAction.RequestExportCsv -> handleExportRequest("csv")
            is MainUiAction.RequestExportJson -> handleExportRequest("json")
            is MainUiAction.ExportReportToUri -> exportReportToUri(app, action.uri, action.format)
            is MainUiAction.CancelBatch -> cancelBatch()
            is MainUiAction.StartAutoUnlock -> handleExternalPdfIntent(app, action.uri)
            is MainUiAction.HandleExternalIntent -> handleExternalPdfIntent(app, action.uri, action.onViewerReady)
            is MainUiAction.UnlockWithManualPassword -> unlockWithManualPassword(app, _uiState.value.autoUnlockTargetUri ?: return, action.enteredPassword, action.rememberPassword, action.onViewerReady)
            is MainUiAction.DismissAutoUnlockPrompt -> dismissAutoUnlockPrompt()
            is MainUiAction.SavePassword -> savePassword(action.name, action.passwordValue)
            is MainUiAction.DeletePassword -> deletePasswordWithUndo(action.entity)
            is MainUiAction.RestorePassword -> restorePassword(action.entity)
            is MainUiAction.SelectSavedPassword -> _uiState.update { it.copy(password = action.passwordValue, showPasswordListDialog = false) }
            is MainUiAction.RequestOpenPasswordList -> emitEffect(UiEffect.TriggerBiometricAuth)
            is MainUiAction.RequestOpenSavePassword -> _uiState.update { it.copy(showSavePasswordDialog = true) }
            is MainUiAction.ExportVault -> handleVaultTransfer(isExport = true, uri = action.uri)
            is MainUiAction.ImportVault -> handleVaultTransfer(isExport = false, uri = action.uri)
            is MainUiAction.SetSavePasswordDialogVisible -> _uiState.update { it.copy(showSavePasswordDialog = action.visible) }
            is MainUiAction.SetPasswordListDialogVisible -> _uiState.update { it.copy(showPasswordListDialog = action.visible) }
            is MainUiAction.SetWhatsNewDialogVisible -> _uiState.update { it.copy(showWhatsNewDialog = action.visible) }
            is MainUiAction.SetBatchFailureDialogVisible -> _uiState.update { it.copy(showBatchFailureDialog = action.visible) }
            is MainUiAction.RetryFailedBatchItems -> {
                _uiState.update { it.copy(showBatchFailureDialog = false) }
                handleRetryFailedBatchItems(action)
            }
            is MainUiAction.SetPreviewPdfUri -> _uiState.update { it.copy(previewPdfUri = action.uri) }
            is MainUiAction.SetStampDialogVisible -> _uiState.update { it.copy(showStampDialog = action.visible) }
            is MainUiAction.RequestStampSaveAsPicker -> emitEffect(UiEffect.LaunchCreateStampedDocument("stamped_document.pdf", action.config))
            is MainUiAction.StampPages -> handleStampPages(action)
            is MainUiAction.SetTheme -> setTheme(action.mode)
            is MainUiAction.SetDensityMode -> setDensityMode(action.mode)
            is MainUiAction.UpdateConflictSettings -> updateConflictSettings(action.mode, action.remember)
            is MainUiAction.SetScreenshotProtection -> setScreenshotProtection(action.enabled)
            is MainUiAction.SetAutoLockDuration -> {
                viewModelScope.launch { securityPreferences.saveAutoLockDuration(action.duration) }
                lastInteractionTime = 0L
                onUserInteraction()
            }
            is MainUiAction.CopyUriStream -> copyUriStream(app, action.sourceUri, action.destUri)
            is MainUiAction.OpenPdfExternal -> emitEffect(UiEffect.OpenPdfExternally(action.uri))
            is MainUiAction.SharePdf -> emitEffect(UiEffect.SharePdf(action.uri))
            is MainUiAction.OpenDownloads -> emitEffect(UiEffect.OpenFileDownloads)
            is MainUiAction.OpenUrl -> emitEffect(UiEffect.OpenUrl(action.url))
            is MainUiAction.ReversePages -> reversePages(action.uri)
            is MainUiAction.AppBackgrounded -> onAppBackgrounded()
            is MainUiAction.AppForegrounded -> onAppForegrounded()
            is MainUiAction.RequestSaveAttachment, is MainUiAction.RequestSaveAllAttachments -> Unit
            is MainUiAction.SaveAttachmentToUri -> _uiState.value.selectedUris.firstOrNull()?.let {
                saveAttachment(app, it.toString(), action.attachmentName, action.destUri.toString(), _uiState.value.password)
            }
            is MainUiAction.SaveAllAttachmentsToDirectory -> _uiState.value.selectedUris.firstOrNull()?.let {
                saveAllAttachments(app, it.toString(), action.directoryUri.toString(), _uiState.value.password)
            }
            is MainUiAction.CheckForUpdates -> viewModelScope.launch { checkAppUpdateUseCase.checkForUpdate(userInitiated = true) }
            is MainUiAction.SilentCheckForUpdates -> viewModelScope.launch { checkAppUpdateUseCase.checkForUpdate(userInitiated = false) }
            is MainUiAction.StartFlexibleUpdate -> checkAppUpdateUseCase.startFlexibleUpdate(action.launcher)
            is MainUiAction.CompleteAppUpdate -> viewModelScope.launch { checkAppUpdateUseCase.completeUpdate() }
            is MainUiAction.SetBatchNotificationPreference -> setBatchNotificationPreference(action.pref)
            is MainUiAction.ResetAppUpdateStatus -> checkAppUpdateUseCase.resetStatus()
            is MainUiAction.AddWatermark -> handleAddWatermark(app, action)
            is MainUiAction.RotatePreview -> handleRotatePreview(action.degrees)
            is MainUiAction.RequestReEncrypt -> _uiState.update { it.copy(showReEncryptDialog = true, activeReEncryptUri = action.uri) }
            is MainUiAction.DismissReEncryptDialog -> _uiState.update { it.copy(showReEncryptDialog = false, activeReEncryptUri = null) }
            is MainUiAction.SubmitReEncrypt -> handleReEncrypt(action.passwordChars)
        }
    }

    private fun handleVaultTransfer(isExport: Boolean, uri: Uri) {
        viewModelScope.launch {
            val context = getApplication<Application>().applicationContext
            val result = withContext(ioDispatcher) {
                try {
                    if (isExport) {
                        context.contentResolver.openOutputStream(uri, "wt")?.let {
                            passwordVaultUseCase.exportEncryptedVault(it)
                        } ?: Result.Error(IllegalStateException("Could not open output stream"))
                    } else {
                        context.contentResolver.openInputStream(uri)?.let {
                            passwordVaultUseCase.importEncryptedVault(it)
                        } ?: Result.Error(IllegalStateException("Could not open input stream"))
                    }
                } catch (e: Exception) {
                    Result.Error(e)
                }
            }
            val msg = when {
                isExport && result is Result.Success -> context.getString(R.string.msg_vault_exported)
                isExport -> context.getString(R.string.msg_vault_export_failed)
                result is Result.Success<*> -> context.getString(R.string.msg_vault_imported, result.data as Int)
                else -> context.getString(R.string.msg_vault_import_failed)
            }
            emitEffect(UiEffect.ShowSnackbar(msg))
        }
    }

    private fun handleStampPages(action: MainUiAction.StampPages) {
        val sourceUri = _uiState.value.activePreviewUri ?: _uiState.value.selectedUris.firstOrNull() ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, statusMessage = "⏳ Stamping page numbers...") }
            val success = stampPageNumbersUseCase.stamp(
                sourceUri = sourceUri.toString(),
                destUri = action.destUri.toString(),
                format = action.config.format,
                position = action.config.position,
                fontSize = action.config.fontSize,
                margin = action.config.margin,
                passwordValue = _uiState.value.password
            )
            _uiState.update {
                it.copy(
                    isProcessing = false,
                    statusMessage = if (success) "✅ Successfully stamped document." else "❌ Failed to stamp document",
                    explicitStatusLevel = if (success) StatusLevel.SUCCESS else StatusLevel.ERROR
                )
            }
            emitEffect(UiEffect.ShowToast(if (success) "Document stamped successfully" else "Failed to stamp document"))
        }
    }

    private fun handleAddWatermark(context: Context, action: MainUiAction.AddWatermark) {
        viewModelScope.launch {
            val decryptedDir = File(context.cacheDir, "decrypted").apply { mkdirs() }
            val tempFile = File(decryptedDir, "watermarked_temp_${System.currentTimeMillis()}.pdf").apply { deleteOnExit() }
            val success = pdfRepository.addWatermark(action.uri.toString(), tempFile.absolutePath, action.text)
            if (success) {
                emitEffect(UiEffect.SharePdf(Uri.parse(pdfRepository.getShareableUri(tempFile.absolutePath))))
            } else {
                emitEffect(UiEffect.ShowToast("Failed to apply watermark"))
            }
        }
    }

    private fun handleRotatePreview(degrees: Int) {
        val currentUri = _uiState.value.previewPdfUri ?: return
        viewModelScope.launch(ioDispatcher) {
            _uiState.update { it.copy(isProcessing = true) }
            try {
                if (decryptPdfUseCase.rotatePages(currentUri.toString(), currentUri.toString(), null, degrees)) {
                    withContext(Dispatchers.Main) {
                        _uiState.update { it.copy(previewPdfUri = null) }
                        delay(50)
                        _uiState.update { it.copy(previewPdfUri = currentUri) }
                    }
                }
            } finally {
                _uiState.update { it.copy(isProcessing = false) }
            }
        }
    }

    private fun handleReEncrypt(passwordChars: CharArray) {
        val uri = _uiState.value.activeReEncryptUri
        if (uri == null) {
            _uiState.update { it.copy(showReEncryptDialog = false) }
            MemoryUtils.wipe(passwordChars)
            return
        }
        _uiState.update { it.copy(showReEncryptDialog = false, isProcessing = true) }
        viewModelScope.launch {
            val charsCopy = passwordChars.copyOf()
            MemoryUtils.wipe(passwordChars)
            val result = decryptPdfUseCase.reEncrypt(uri.toString(), uri.toString(), charsCopy)
            MemoryUtils.wipe(charsCopy)
            val statusMsg = if (result.isSuccess) "✅ PDF Protected Successfully" else "❌ Failed to Protect PDF"
            val level = if (result.isSuccess) StatusLevel.SUCCESS else StatusLevel.ERROR
            _uiState.update { it.copy(isProcessing = false, activeReEncryptUri = null, statusMessage = statusMsg, explicitStatusLevel = level) }
            emitEffect(UiEffect.ShowSnackbar(if (result.isSuccess) "PDF Protected Successfully" else "Failed to Protect PDF"))
        }
    }

    private fun handleExportRequest(format: String) {
        if (_uiState.value.selectedUris.isEmpty()) {
            emitEffect(UiEffect.ShowSnackbar(getApplication<Application>().getString(R.string.title_empty_state)))
            return
        }
        val fileName = "metadata_report_${System.currentTimeMillis()}.$format"
        _uiState.update { it.copy(exportFormat = format) }
        emitEffect(UiEffect.LaunchCreateExportDocument(fileName, format))
    }

    private fun exportReportToUri(context: Context, uri: Uri, format: String) {
        val state = _uiState.value
        val uris = state.selectedUris
        if (uris.isEmpty()) return

        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, statusMessage = "Processing...") }
            val finalMsg = try {
                val metadataList = uris.mapIndexed { i, fileUri ->
                    val fileName = state.selectedFileNames.getOrNull(i) ?: "unknown.pdf"
                    val meta = decryptPdfUseCase.extractMetadata(fileUri.toString(), state.password)
                        ?: PdfMetadata("Unknown", "Unknown", 0, 0.0, "Unknown", "Unknown", canPrint = false, canCopy = false)
                    fileName to meta
                }
                val outputStream = withContext(ioDispatcher) { context.contentResolver.openOutputStream(uri, "wt") }
                val ok = outputStream != null && if (format == "csv") {
                    exportMetadataReportUseCase.exportToCsv(metadataList, outputStream)
                } else {
                    exportMetadataReportUseCase.exportToJson(metadataList, outputStream)
                }
                if (ok) context.getString(R.string.summary_decrypted_saved, metadataList.size)
                else context.getString(R.string.summary_error, 1)
            } catch (_: Exception) {
                context.getString(R.string.summary_error, 1)
            }
            _uiState.update { it.copy(isProcessing = false, statusMessage = finalMsg) }
        }
    }

    private fun handleSaveAsRequest() {
        val state = _uiState.value
        if (state.isBatch) {
            emitEffect(UiEffect.LaunchDirectoryPicker)
        } else {
            emitEffect(UiEffect.LaunchCreateDocument(state.selectedFileNames.firstOrNull() ?: "decrypted.pdf"))
        }
    }

    fun setTheme(mode: ThemeMode) {
        viewModelScope.launch {
            themePreferences.saveThemeMode(mode)
            _uiState.update { it.copy(themeMode = mode) }
        }
    }

    fun setDensityMode(mode: DensityMode) {
        viewModelScope.launch {
            themePreferences.saveDensityMode(mode)
            _uiState.update { it.copy(densityMode = mode) }
        }
    }

    fun setScreenshotProtection(enabled: Boolean) {
        viewModelScope.launch { securityPreferences.saveScreenshotProtection(enabled) }
    }

    fun setBatchNotificationPreference(pref: NotificationPreference) {
        viewModelScope.launch { securityPreferences.saveBatchNotificationPreference(pref) }
    }

    fun triggerOpenDocumentPicker() {
        requestOpenDocumentPicker.value = true
        emitEffect(UiEffect.LaunchFilePicker)
    }

    fun onDocumentPickerLaunched() {
        requestOpenDocumentPicker.value = false
    }

    fun updateConflictSettings(mode: ConflictMode, remember: Boolean) {
        _uiState.update { it.copy(conflictMode = mode, rememberConflictChoice = remember) }
        viewModelScope.launch(ioDispatcher) {
            prefs.edit().apply {
                putBoolean("remember_conflict_choice", remember)
                if (remember) putString("conflict_mode", mode.name) else remove("conflict_mode")
                apply()
            }
        }
    }

    fun setSelectedUris(context: Context, uris: List<Uri>) {
        viewModelScope.launch(ioDispatcher) {
            val uriSet = uris.toHashSet()
            _uiState.value.selectedUris
                .filterNot { it in uriSet }
                .forEach { FileUtils.releasePersistableUriPermissionSafely(context, it) }
            FileUtils.pruneStalePersistedUriPermissions(context, uris)

            val pdfPairs = uris.mapNotNull { uri ->
                val name = FileUtils.getFileName(context, uri)
                val type = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                if (name.endsWith(".pdf", ignoreCase = true) || type?.contains("pdf", ignoreCase = true) == true) {
                    uri to name
                } else null
            }

            val pdfUris = pdfPairs.map { it.first }.toImmutableList()
            val pdfNames = pdfPairs.map { it.second }.toImmutableList()
            _uiState.update {
                it.copy(selectedUris = pdfUris, selectedFileNames = pdfNames, selectedMetadata = null, statusMessage = null, explicitStatusLevel = null)
            }
            if (pdfUris.isNotEmpty()) checkSelectedPdfs(context, pdfPairs)
        }
    }

    private fun buildBatchSummaryMessage(context: Context, result: BatchProcessUseCase.BatchResult): String =
        buildList {
            if (result.successCount > 0) add(context.getString(R.string.summary_decrypted_saved, result.successCount))
            if (result.notEncryptedCount > 0) add(context.getString(R.string.summary_not_encrypted, result.notEncryptedCount))
            if (result.wrongPasswordCount > 0) add(context.getString(R.string.summary_wrong_password, result.wrongPasswordCount))
            if (result.unsupportedCount > 0) add(context.getString(R.string.summary_unsupported, result.unsupportedCount))
            if (result.errorCount > 0) add(context.getString(R.string.summary_error, result.errorCount))
            if (result.cancelledCount > 0) add("Cancelled: ${result.cancelledCount} files")
        }.joinToString("\n")

    private fun handleRetryFailedBatchItems(action: MainUiAction.RetryFailedBatchItems) {
        val context = getApplication<Application>()
        batchJob?.cancel()
        batchJob = viewModelScope.launch {
            val previousFailedFiles = _uiState.value.batchState.failedFiles
            val unselectedFailures = previousFailedFiles.filter { Uri.parse(it.uri) !in action.selectedUris }
            val initBatch = BatchState(isProcessing = true, progress = 0, total = action.selectedUris.size)
            _uiState.update {
                it.copy(isProcessing = true, statusMessage = "Processing...", batchState = initBatch, showBatchFailureDialog = false)
            }
            ensurePdfBoxInitialized()

            val onProgress: (Int, Int) -> Unit = { current, _ ->
                _uiState.update { it.copy(batchState = it.batchState.copy(progress = current)) }
            }
            val result = if (!lastBatchWasInPlace) {
                val outputDir = lastOutputDirectoryUri ?: run {
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            statusMessage = "Error: Original output directory unknown.",
                            batchState = BatchState(failedFiles = previousFailedFiles)
                        )
                    }
                    return@launch
                }
                batchProcessUseCase.processToDirectory(
                    inputUriStrings = action.selectedUris.map { it.toString() },
                    outputDirectoryUriString = outputDir.toString(),
                    passwordValue = action.alternativePassword,
                    conflictMode = _uiState.value.conflictMode,
                    onProgress = onProgress
                )
            } else {
                batchProcessUseCase.processInPlace(
                    inputUriStrings = action.selectedUris.map { it.toString() },
                    passwordValue = action.alternativePassword,
                    onProgress = onProgress
                )
            }

            val finalMsg = buildBatchSummaryMessage(context, result)
            val finalLastUri = result.lastDecryptedUri?.let(Uri::parse)
            val remainingFailures = (unselectedFailures + result.failedFiles).toImmutableList()
            _uiState.update {
                it.copy(
                    isProcessing = false,
                    statusMessage = finalMsg,
                    lastDecryptedUri = finalLastUri ?: it.lastDecryptedUri,
                    batchState = BatchState(failedFiles = remainingFailures)
                )
            }
        }
    }

    private fun checkSelectedPdfs(context: Context, pdfPairs: List<Pair<Uri, String>>) {
        viewModelScope.launch(ioDispatcher) {
            ensurePdfBoxInitialized()
            val unencryptedNames = mutableListOf<String>()
            val unsupportedNames = mutableListOf<String>()
            val corruptedNames = mutableListOf<String>()
            var extractedMetadata: PdfMetadata? = null

            for ((uri, fileName) in pdfPairs) {
                if (extractedMetadata == null) {
                    extractedMetadata = decryptPdfUseCase.extractMetadata(uri.toString())
                }
                try {
                    val stream = decryptPdfUseCase.openSafeInputStream(uri.toString())
                    val fileSizeBytes = FileUtils.getFileSize(getApplication(), uri)
                    if (stream != null) {
                        stream.use { inputStream ->
                            PDDocument.load(inputStream.buffered(), MemoryUtils.getOptimalMemorySetting(fileSizeBytes)).use {
                                if (!it.isEncrypted) unencryptedNames.add(fileName)
                            }
                        }
                    } else {
                        corruptedNames.add(fileName)
                    }
                } catch (_: InvalidPasswordException) {
                } catch (e: Exception) {
                    val msg = e.message?.lowercase() ?: ""
                    when {
                        msg.contains("password") || msg.contains("incorrect password") || msg.contains("password is required") -> Unit
                        msg.contains("security handler") || msg.contains("cryptfilter") || msg.contains("certificate") ||
                            msg.contains("public key") || msg.contains("unsupported") || msg.contains("filter") ||
                            msg.contains("drm") || msg.contains("algorithm") -> unsupportedNames.add(fileName)
                        else -> corruptedNames.add(fileName)
                    }
                }
            }

            val warnings = buildList {
                if (unencryptedNames.isNotEmpty()) add(context.getString(R.string.msg_notice_some_unencrypted, unencryptedNames.joinToString(", ")))
                if (unsupportedNames.isNotEmpty()) add(context.getString(R.string.msg_warning_unsupported, unsupportedNames.joinToString(", ")))
                if (corruptedNames.isNotEmpty()) add("⚠️ Warning: ${corruptedNames.joinToString(", ")} is corrupted or unreadable.")
            }
            val finalMsg = warnings.takeIf { it.isNotEmpty() }?.joinToString("\n")
            _uiState.update { it.copy(selectedMetadata = extractedMetadata, statusMessage = finalMsg) }
            if (corruptedNames.isNotEmpty()) {
                emitEffect(UiEffect.ShowSnackbar("⚠️ Warning: ${corruptedNames.joinToString(", ")} is corrupted or unreadable."))
            }
        }
    }

    fun handleExternalPdfIntent(context: Context, uri: Uri, onViewerReady: (Uri) -> Unit = {}) {
        viewModelScope.launch {
            val fileName = withContext(ioDispatcher) { FileUtils.getFileName(context, uri) }
            _uiState.update {
                it.copy(isAutoUnlocking = true, autoUnlockTargetUri = uri, autoUnlockFileName = fileName, autoUnlockErrorMessage = null)
            }
            ensurePdfBoxInitialized()

            when (val result = autoUnlockUseCase.tryAutoUnlock(uri.toString())) {
                is AutoUnlockUseCase.AutoUnlockResult.NotEncrypted -> {
                    _uiState.update { it.copy(isAutoUnlocking = false, lastDecryptedUri = uri, previewPdfUri = uri) }
                    onViewerReady(uri)
                }
                is AutoUnlockUseCase.AutoUnlockResult.UnlockedWithSavedPassword -> {
                    val outUri = Uri.parse(result.outputUri)
                    val msg = context.getString(R.string.summary_decrypted_saved, 1)
                    _uiState.update {
                        it.copy(isAutoUnlocking = false, lastDecryptedUri = outUri, previewPdfUri = outUri, statusMessage = msg)
                    }
                    onViewerReady(outUri)
                }
                is AutoUnlockUseCase.AutoUnlockResult.RequireManualPassword -> {
                    _uiState.update { it.copy(isAutoUnlocking = false, showAutoUnlockPasswordPrompt = true) }
                }
                is AutoUnlockUseCase.AutoUnlockResult.Error -> {
                    val errorMsg = result.message.ifBlank { context.getString(R.string.summary_error, 1) }
                    _uiState.update { it.copy(isAutoUnlocking = false, showAutoUnlockPasswordPrompt = false, statusMessage = errorMsg) }
                    emitEffect(UiEffect.ShowSnackbar(errorMsg))
                }
            }
        }
    }

    fun decryptAndPreview(context: Context, uri: Uri, passwordValue: String) {
        viewModelScope.launch {
            val currentName = _uiState.value.autoUnlockFileName.ifBlank {
                withContext(ioDispatcher) { FileUtils.getFileName(context, uri) }
            }
            _uiState.update { it.copy(autoUnlockFileName = currentName, autoUnlockTargetUri = uri) }
            unlockWithManualPassword(context, uri, passwordValue, rememberPassword = false)
        }
    }

    fun unlockWithManualPassword(
        context: Context,
        uri: Uri,
        enteredPassword: String,
        rememberPassword: Boolean,
        onViewerReady: (Uri) -> Unit = {}
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, autoUnlockErrorMessage = null) }
            ensurePdfBoxInitialized()
            val effectiveFileName = _uiState.value.autoUnlockFileName.ifBlank {
                withContext(ioDispatcher) { FileUtils.getFileName(context, uri) }
            }

            val (status, resultUriString) = autoUnlockUseCase.unlockWithManualPassword(
                sourceUriString = uri.toString(),
                enteredPassword = enteredPassword,
                rememberPassword = rememberPassword,
                fileName = effectiveFileName
            )
            val resultUri = resultUriString?.let(Uri::parse)
            _uiState.update { it.copy(isProcessing = false) }

            when (status) {
                DecryptStatus.SUCCESS -> if (resultUri != null) {
                    val msg = context.getString(R.string.summary_decrypted_saved, 1)
                    _uiState.update {
                        it.copy(lastDecryptedUri = resultUri, previewPdfUri = resultUri, showAutoUnlockPasswordPrompt = false, autoUnlockErrorMessage = null, statusMessage = msg, explicitStatusLevel = StatusLevel.SUCCESS)
                    }
                    onViewerReady(resultUri)
                }
                DecryptStatus.WRONG_PASSWORD -> {
                    val errMsg = context.getString(R.string.msg_wrong_password_try_again)
                    _uiState.update { it.copy(autoUnlockErrorMessage = errMsg, statusMessage = errMsg, explicitStatusLevel = StatusLevel.ERROR) }
                }
                DecryptStatus.NOT_ENCRYPTED -> {
                    _uiState.update { it.copy(lastDecryptedUri = uri, previewPdfUri = uri, showAutoUnlockPasswordPrompt = false, explicitStatusLevel = StatusLevel.INFO) }
                    onViewerReady(uri)
                }
                DecryptStatus.UNSUPPORTED_ENCRYPTION -> {
                    val warningMsg = context.getString(R.string.summary_unsupported, 1)
                    _uiState.update { it.copy(showAutoUnlockPasswordPrompt = false, statusMessage = warningMsg, explicitStatusLevel = StatusLevel.WARNING) }
                    emitEffect(UiEffect.ShowSnackbar(warningMsg))
                }
                else -> {
                    val errMsg = context.getString(R.string.summary_error, 1)
                    _uiState.update { it.copy(autoUnlockErrorMessage = errMsg, statusMessage = errMsg, explicitStatusLevel = StatusLevel.ERROR) }
                }
            }
        }
    }

    fun dismissAutoUnlockPrompt() {
        _uiState.update {
            val hadError = it.autoUnlockErrorMessage != null
            it.copy(
                showAutoUnlockPasswordPrompt = false,
                autoUnlockErrorMessage = null,
                statusMessage = if (hadError) null else it.statusMessage,
                explicitStatusLevel = if (hadError) null else it.explicitStatusLevel
            )
        }
    }

    fun decryptPdfsInPlace(context: Context, inputUris: List<Uri>, passwordValue: String) {
        lastBatchWasInPlace = true
        launchBatchOperation(context, inputUris.size) {
            batchProcessUseCase.processInPlace(
                inputUriStrings = inputUris.map { it.toString() },
                passwordValue = passwordValue,
                onProgress = { current, _ ->
                    _uiState.update { it.copy(batchState = it.batchState.copy(progress = current)) }
                }
            )
        }
    }

    fun decryptPdfsToDirectory(
        context: Context,
        inputUris: List<Uri>,
        outputDirectoryUri: Uri,
        passwordValue: String,
        conflictMode: ConflictMode
    ) {
        lastOutputDirectoryUri = outputDirectoryUri
        lastBatchWasInPlace = false
        launchBatchOperation(context, inputUris.size) {
            batchProcessUseCase.processToDirectory(
                inputUriStrings = inputUris.map { it.toString() },
                outputDirectoryUriString = outputDirectoryUri.toString(),
                passwordValue = passwordValue,
                conflictMode = conflictMode,
                onProgress = { current, _ ->
                    _uiState.update { it.copy(batchState = it.batchState.copy(progress = current)) }
                }
            )
        }
    }

    private fun launchBatchOperation(
        context: Context,
        totalCount: Int,
        runBatch: suspend () -> BatchProcessUseCase.BatchResult
    ) {
        batchJob = viewModelScope.launch {
            val initBatch = BatchState(isProcessing = true, progress = 0, total = totalCount)
            _uiState.update {
                it.copy(isProcessing = true, statusMessage = "Processing...", batchState = initBatch, showBatchFailureDialog = false)
            }
            ensurePdfBoxInitialized()
            val result = runBatch()
            if (result.errorOutputDir) {
                val errOutputDir = context.getString(R.string.msg_error_output_dir)
                _uiState.update {
                    it.copy(statusMessage = errOutputDir, isProcessing = false, batchState = BatchState(failedFiles = result.failedFiles.toImmutableList()))
                }
                return@launch
            }
            val finalMsg = buildBatchSummaryMessage(context, result)
            val finalLastUri = result.lastDecryptedUri?.let(Uri::parse)
            _uiState.update {
                it.copy(
                    statusMessage = finalMsg,
                    lastDecryptedUri = finalLastUri ?: it.lastDecryptedUri,
                    isProcessing = false,
                    batchState = BatchState(failedFiles = result.failedFiles.toImmutableList())
                )
            }
        }
    }

    fun decryptPdfsToZip(context: Context, inputUris: List<Uri>, destZipUri: Uri, passwordValue: String) {
        batchJob = viewModelScope.launch {
            val initBatch = BatchState(isProcessing = true, progress = 0, total = inputUris.size)
            _uiState.update { it.copy(isProcessing = true, statusMessage = "Processing...", batchState = initBatch) }
            ensurePdfBoxInitialized()

            var successCount = 0
            val tempUris = mutableListOf<String>()
            for ((index, inputUri) in inputUris.withIndex()) {
                ensureActive()
                val tempUri = pdfRepository.createTempFile("decrypted_${System.currentTimeMillis()}_$index", ".pdf")
                val status = decryptPdfUseCase.decrypt(inputUri.toString(), tempUri, passwordValue)
                if (status == DecryptStatus.SUCCESS) {
                    tempUris.add(tempUri)
                    successCount++
                } else {
                    pdfRepository.deleteFile(tempUri)
                }
                _uiState.update { it.copy(batchState = it.batchState.copy(progress = index + 1)) }
            }

            val zipSuccess = tempUris.isNotEmpty() && pdfRepository.packageToZip(tempUris, destZipUri.toString()) { _, _ -> }
            tempUris.forEach { pdfRepository.deleteFile(it) }

            val finalMsg = when {
                zipSuccess -> context.getString(R.string.summary_decrypted_saved, successCount)
                tempUris.isEmpty() -> context.getString(R.string.msg_wrong_password_try_again)
                else -> "Failed to create ZIP archive"
            }
            _uiState.update {
                it.copy(
                    statusMessage = finalMsg,
                    explicitStatusLevel = if (zipSuccess) StatusLevel.SUCCESS else StatusLevel.ERROR,
                    isProcessing = false,
                    batchState = BatchState()
                )
            }
        }
    }

    fun decryptPdfToUri(context: Context, inputUri: Uri, destUri: Uri, passwordValue: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessing = true, statusMessage = "Processing...") }
            ensurePdfBoxInitialized()
            val (status, duration) = decryptPdfUseCase.decryptWithTiming(inputUri.toString(), destUri.toString(), passwordValue)
            val (msg, level) = when (status) {
                DecryptStatus.SUCCESS -> context.getString(R.string.summary_decrypted_saved, 1) to StatusLevel.SUCCESS
                DecryptStatus.NOT_ENCRYPTED -> context.getString(R.string.summary_not_encrypted, 1) to StatusLevel.WARNING
                DecryptStatus.WRONG_PASSWORD -> context.getString(R.string.summary_wrong_password, 1) to StatusLevel.ERROR
                DecryptStatus.UNSUPPORTED_ENCRYPTION -> context.getString(R.string.summary_unsupported, 1) to StatusLevel.WARNING
                DecryptStatus.ERROR -> context.getString(R.string.summary_error, 1) to StatusLevel.ERROR
            }
            _uiState.update {
                it.copy(
                    isProcessing = false,
                    statusMessage = msg,
                    explicitStatusLevel = level,
                    lastDecryptedUri = if (status == DecryptStatus.SUCCESS) destUri else it.lastDecryptedUri,
                    lastDecryptionDurationMs = if (status == DecryptStatus.SUCCESS) duration else null
                )
            }
        }
    }

    private fun reversePages(sourceUri: Uri) {
        viewModelScope.launch(ioDispatcher) {
            _uiState.update { it.copy(isProcessing = true) }
            reversePdfPagesUseCase.reversePages(sourceUri.toString())
                .onSuccess { emitEffect(UiEffect.SharePdf(Uri.parse(it))) }
                .onFailure { emitEffect(UiEffect.ShowSnackbar(it.localizedMessage ?: "Failed to reverse pages")) }
            _uiState.update { it.copy(isProcessing = false) }
        }
    }

    fun copyUriStream(context: Context, sourceUri: Uri, destUri: Uri) {
        viewModelScope.launch(ioDispatcher) {
            _uiState.update { it.copy(isProcessing = true) }
            try {
                val bytesCopied = decryptPdfUseCase.openSafeInputStream(sourceUri.toString())?.use { input ->
                    decryptPdfUseCase.openSafeOutputStream(destUri.toString())?.use { output -> input.copyTo(output) }
                } ?: -1L
                val ok = bytesCopied > 0
                val msg = context.getString(if (ok) R.string.summary_decrypted_saved else R.string.summary_error, 1)
                _uiState.update {
                    it.copy(isProcessing = false, statusMessage = msg, lastDecryptedUri = if (ok) destUri else it.lastDecryptedUri)
                }
                emitEffect(UiEffect.ShowToast(msg))
            } catch (_: Exception) {
                val errMsg = context.getString(R.string.summary_error, 1)
                _uiState.update { it.copy(isProcessing = false, statusMessage = errMsg) }
                emitEffect(UiEffect.ShowToast(errMsg))
            }
        }
    }

    fun cancelBatch() {
        batchJob?.cancel()
    }

    fun saveAttachment(context: Context, sourceUriString: String, attachmentName: String, destUriString: String, passwordValue: String) {
        viewModelScope.launch(ioDispatcher) {
            _uiState.update { it.copy(isProcessing = true) }
            val success = extractAttachmentsUseCase.saveAttachment(sourceUriString, attachmentName, destUriString, passwordValue)
            emitEffect(UiEffect.ShowToast(context.getString(if (success) R.string.summary_decrypted_saved else R.string.summary_error, 1)))
            _uiState.update { it.copy(isProcessing = false) }
        }
    }

    fun saveAllAttachments(context: Context, sourceUriString: String, directoryUriString: String, passwordValue: String) {
        viewModelScope.launch(ioDispatcher) {
            _uiState.update { it.copy(isProcessing = true) }
            val attachments = extractAttachmentsUseCase.getAttachments(sourceUriString, passwordValue)
            var successCount = 0
            for (attachment in attachments) {
                val destUri = FileUtils.findChildUriInTree(context, Uri.parse(directoryUriString), attachment.name)?.toString()
                    ?: pdfRepository.createDocumentInDirectory(directoryUriString, attachment.name, attachment.mimeType)
                if (destUri != null && extractAttachmentsUseCase.saveAttachment(sourceUriString, attachment.name, destUri, passwordValue)) {
                    successCount++
                }
            }
            val msg = when {
                successCount == attachments.size && successCount > 0 -> context.getString(R.string.summary_decrypted_saved, successCount)
                successCount > 0 -> "Saved $successCount / ${attachments.size} attachments"
                else -> context.getString(R.string.summary_error, 1)
            }
            emitEffect(UiEffect.ShowToast(msg))
            _uiState.update { it.copy(isProcessing = false) }
        }
    }

    fun savePassword(name: String, passwordValue: String) {
        viewModelScope.launch(ioDispatcher) {
            passwordVaultUseCase.insertPassword(name, passwordValue)
            _uiState.update { it.copy(showSavePasswordDialog = false) }
        }
    }

    fun restorePassword(entity: PasswordEntity) {
        viewModelScope.launch(ioDispatcher) { passwordVaultUseCase.insertPassword(entity.name, entity.passwordValue) }
    }

    fun deletePassword(id: Int) {
        viewModelScope.launch(ioDispatcher) { passwordVaultUseCase.deletePassword(id) }
    }

    fun deletePasswordWithUndo(entity: PasswordEntity) {
        deletePassword(entity.id)
    }

    fun onUserInteraction() {
        val now = System.currentTimeMillis()
        if (now - lastInteractionTime < 1000L && autoLockJob?.isActive == true) return
        lastInteractionTime = now
        autoLockJob?.cancel()
        val duration = _uiState.value.autoLockDuration
        if (duration > 0) {
            autoLockJob = viewModelScope.launch {
                delay(duration)
                triggerAutoLock()
            }
        }
    }

    private fun triggerAutoLock() {
        clearSensitiveData()
        _uiState.update { it.copy(previewPdfUri = null, isAutoUnlocking = false) }
        FileUtils.cleanUpDecryptedCache(getApplication<Application>())
    }

    fun onAppBackgrounded() {
        backgroundTime = System.currentTimeMillis()
        autoLockJob?.cancel()
    }

    fun onAppForegrounded() {
        val duration = _uiState.value.autoLockDuration
        if (backgroundTime > 0 && duration > 0 && (System.currentTimeMillis() - backgroundTime) > duration) {
            triggerAutoLock()
        }
        backgroundTime = 0L
        lastInteractionTime = 0L
        onUserInteraction()
    }

    fun clearSensitiveData() {
        val currentChars = _uiState.value.password.toCharArray()
        MemoryUtils.wipe(currentChars)
        _uiState.update { it.copy(password = "", showSavePasswordDialog = false, showPasswordListDialog = false) }
    }

    internal suspend fun decryptSinglePdf(context: Context, inputUri: Uri, outputUri: Uri, passwordValue: String): Pair<DecryptStatus, Long> {
        ensurePdfBoxInitialized()
        return decryptPdfUseCase.decryptWithTiming(inputUri.toString(), outputUri.toString(), passwordValue)
    }

    fun updateStateForTesting(transform: (MainUiState) -> MainUiState) {
        _uiState.update(transform)
    }
}
