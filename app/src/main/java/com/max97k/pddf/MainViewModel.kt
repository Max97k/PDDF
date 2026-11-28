// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.max97k.pddf.data.PasswordEntity
import com.max97k.pddf.data.PasswordRepository
import com.max97k.pddf.data.SecurityPreferences
import com.max97k.pddf.data.ThemeMode
import com.max97k.pddf.data.DensityMode
import com.max97k.pddf.data.ThemePreferences
import com.max97k.pddf.di.IoDispatcher
import com.max97k.pddf.domain.model.PdfUiState
import com.max97k.pddf.domain.usecase.AutoUnlockUseCase
import com.max97k.pddf.domain.usecase.BatchProcessUseCase
import com.max97k.pddf.domain.usecase.DecryptPdfUseCase
import com.max97k.pddf.domain.usecase.PasswordVaultUseCase
import com.max97k.pddf.domain.usecase.ReversePdfPagesUseCase
import com.max97k.pddf.domain.usecase.ExportPlainTextUseCase
import com.max97k.pddf.domain.usecase.ExportMetadataReportUseCase
import com.max97k.pddf.util.FileUtils
import com.max97k.pddf.util.MemoryUtils
import com.max97k.pddf.util.Result
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private val exportPlainTextUseCase: ExportPlainTextUseCase,
    private val autoUnlockUseCase: AutoUnlockUseCase,
    private val batchProcessUseCase: BatchProcessUseCase,
    private val checkAppUpdateUseCase: com.max97k.pddf.domain.usecase.CheckAppUpdateUseCase,
    private val pdfRepository: com.max97k.pddf.domain.repository.PdfRepository,
    private val reversePdfPagesUseCase: ReversePdfPagesUseCase,
    private val stampPageNumbersUseCase: com.max97k.pddf.domain.usecase.StampPageNumbersUseCase,
    private val extractAttachmentsUseCase: com.max97k.pddf.domain.usecase.ExtractAttachmentsUseCase,
    private val exportMetadataReportUseCase: ExportMetadataReportUseCase
) : AndroidViewModel(application) {

    val themeMode: StateFlow<ThemeMode> = themePreferences.themeMode
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = ThemeMode.SYSTEM
        )

    val densityMode: StateFlow<DensityMode> = themePreferences.densityMode
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = DensityMode.STANDARD
        )

    val savedPasswords: StateFlow<ImmutableList<PasswordEntity>> = passwordVaultUseCase.allPasswords
        .map { result ->
            when (result) {
                is Result.Success -> result.data.toImmutableList()
                else -> persistentListOf()
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = persistentListOf()
        )

    // ---------------------------------------------------------------------------------------------
    // UDF State & Effect Streams
    // ---------------------------------------------------------------------------------------------
    private val _uiState = MutableStateFlow(MainUiState())
    private var lastOutputDirectoryUri: Uri? = null
    private var lastBatchWasInPlace: Boolean = false
    val uiState: StateFlow<MainUiState> = kotlinx.coroutines.flow.combine(
        _uiState,
        themeMode,
        densityMode,
        savedPasswords,
        securityPreferences.screenshotProtection,
        checkAppUpdateUseCase.updateStatus,
        securityPreferences.batchNotificationPreference,
        securityPreferences.autoLockDuration
    ) { params ->
        val baseState = params[0] as MainUiState
        val theme = params[1] as ThemeMode
        val density = params[2] as DensityMode
        @Suppress("UNCHECKED_CAST")
        val passwords = params[3] as ImmutableList<PasswordEntity>
        val screenshotProtection = params[4] as Boolean
        val updateStatus = params[5] as com.max97k.pddf.domain.model.AppUpdateStatus
        val batchNotificationPref = params[6] as com.max97k.pddf.data.NotificationPreference
        val autoLockDur = params[7] as Long

        baseState.copy(
            themeMode = theme,
            densityMode = density,
            savedPasswords = passwords,
            screenshotProtectionEnabled = screenshotProtection,
            appUpdateStatus = updateStatus,
            showStampDialog = showStampDialog.value,
            batchNotificationPreference = batchNotificationPref,
            autoLockDuration = autoLockDur
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = MainUiState()
    )

    private val _uiEffect = Channel<UiEffect>(Channel.BUFFERED)
    val uiEffect: Flow<UiEffect> = _uiEffect.receiveAsFlow()

    val selectedUris = MutableStateFlow<List<Uri>>(emptyList())
    val selectedFileNames = MutableStateFlow<List<String>>(emptyList())
    val selectedMetadata = MutableStateFlow<PdfMetadata?>(null)
    val isProcessing = MutableStateFlow(false)
    val statusMessage = MutableStateFlow<String?>(null)
    val lastDecryptedUri = MutableStateFlow<Uri?>(null)

    val conflictMode = MutableStateFlow(ConflictMode.SAVE_AS_COPY)
    val rememberConflictChoice = MutableStateFlow(false)

    val password = MutableStateFlow("")
    val passwordVisible = MutableStateFlow(false)
    val showSavePasswordDialog = MutableStateFlow(false)
    val showPasswordListDialog = MutableStateFlow(false)
    val requestOpenDocumentPicker = MutableStateFlow(false)
    val showStampDialog = MutableStateFlow(false)

    val isAutoUnlocking = MutableStateFlow(false)
    val showAutoUnlockPasswordPrompt = MutableStateFlow(false)
    val autoUnlockTargetUri = MutableStateFlow<Uri?>(null)
    val autoUnlockFileName = MutableStateFlow("")
    val autoUnlockErrorMessage = MutableStateFlow<String?>(null)
    val previewPdfUri = MutableStateFlow<Uri?>(null)

    // Legacy UDF UI state for boundary / backward compatibility
    val pdfUiState = MutableStateFlow<PdfUiState>(PdfUiState.Idle)

    val batchState = MutableStateFlow(BatchState())
    private var batchJob: Job? = null

    private var backgroundTime: Long = 0
    private var lastInteractionTime: Long = 0L
    private var autoLockJob: Job? = null

    private val prefs = application.getSharedPreferences("pdf_decryptor_prefs", Context.MODE_PRIVATE)
    private var pdfBoxInitJob: Job? = null

    init {
        pdfBoxInitJob = viewModelScope.launch(ioDispatcher) {
            PDFBoxResourceLoader.init(application)
        }

        // Restore conflict preferences
        viewModelScope.launch(ioDispatcher) {
            val savedRemember = prefs.getBoolean("remember_conflict_choice", false)
            val savedModeStr = prefs.getString("conflict_mode", ConflictMode.SAVE_AS_COPY.name)
            val savedMode = try {
                ConflictMode.valueOf(savedModeStr ?: ConflictMode.SAVE_AS_COPY.name)
            } catch (_: Exception) {
                ConflictMode.SAVE_AS_COPY
            }
            val activeMode = if (savedRemember) savedMode else ConflictMode.SAVE_AS_COPY
            conflictMode.value = activeMode
            rememberConflictChoice.value = savedRemember

            _uiState.update {
                it.copy(
                    rememberConflictChoice = savedRemember,
                    conflictMode = activeMode
                )
            }
        }
    }

    private suspend fun ensurePdfBoxInitialized() {
        pdfBoxInitJob?.join()
    }

    suspend fun extractPages(sourceUri: String, destUri: String, pageRange: String): kotlin.Result<Int> {
        return decryptPdfUseCase.extractPages(sourceUri, destUri, pageRange)
    }

    suspend fun createTempFile(prefix: String, suffix: String = ".pdf"): String {
        return decryptPdfUseCase.createTempFile(prefix, suffix)
    }

    suspend fun getShareableUri(fileUri: String): String {
        return pdfRepository.getShareableUri(fileUri)
    }

    fun emitEffect(effect: UiEffect) {
        viewModelScope.launch {
            _uiEffect.send(effect)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Unidirectional Action Dispatcher (UDF Intent Handler)
    // ---------------------------------------------------------------------------------------------
    fun onAction(action: MainUiAction) {
        when (action) {
            is MainUiAction.SelectFiles -> {
                setSelectedUris(getApplication<Application>(), action.uris)
                if (action.uris.size == 1) {
                    startAutoUnlockFlow(getApplication<Application>(), action.uris.first())
                }
            }
            is MainUiAction.ClearSelectedFiles -> {
                setSelectedUris(getApplication<Application>(), emptyList())
                clearSensitiveData()
            }
            is MainUiAction.RequestFilePicker -> triggerOpenDocumentPicker()
            is MainUiAction.ClearPassword -> clearSensitiveData()
            is MainUiAction.UpdatePassword -> {
                password.value = action.password
                _uiState.update { it.copy(password = action.password) }
            }
            is MainUiAction.SetPassword -> {
                password.value = action.password
                _uiState.update { it.copy(password = action.password) }
            }
            is MainUiAction.TogglePasswordVisibility -> {
                val newVisible = !passwordVisible.value
                passwordVisible.value = newVisible
                _uiState.update { it.copy(passwordVisible = newVisible) }
            }
            is MainUiAction.TogglePasswordVisible -> {
                val newVisible = !passwordVisible.value
                passwordVisible.value = newVisible
                _uiState.update { it.copy(passwordVisible = newVisible) }
            }
            is MainUiAction.DecryptInPlace -> decryptPdfsInPlace(getApplication<Application>(), uiState.value.selectedUris, uiState.value.password)
            is MainUiAction.DecryptToDirectory -> decryptPdfsToDirectory(getApplication<Application>(), uiState.value.selectedUris, action.outputDirectoryUri, uiState.value.password, uiState.value.conflictMode)
            is MainUiAction.DecryptToZip -> decryptPdfsToZip(getApplication<Application>(), uiState.value.selectedUris, action.destUri, uiState.value.password)
            is MainUiAction.DecryptToUri -> decryptPdfToUri(getApplication<Application>(), uiState.value.selectedUris.firstOrNull() ?: return, action.destUri, uiState.value.password)
            is MainUiAction.DecryptAndPreview -> decryptAndPreview(getApplication<Application>(), action.uri, action.passwordValue)
            is MainUiAction.RequestSaveAsPicker -> handleSaveAsRequest()
            is MainUiAction.RequestExportCsv -> handleExportRequest("csv")
            is MainUiAction.RequestExportJson -> handleExportRequest("json")
            is MainUiAction.ExportReportToUri -> exportReportToUri(getApplication<Application>(), action.uri, action.format)
            is MainUiAction.CancelBatch -> cancelBatch()
            is MainUiAction.StartAutoUnlock -> startAutoUnlockFlow(getApplication<Application>(), action.uri)
            is MainUiAction.HandleExternalIntent -> handleExternalPdfIntent(getApplication<Application>(), action.uri, action.onViewerReady)
            is MainUiAction.UnlockWithManualPassword -> unlockWithManualPassword(getApplication<Application>(), uiState.value.autoUnlockTargetUri ?: return, action.enteredPassword, action.rememberPassword, action.onViewerReady)
            is MainUiAction.DismissAutoUnlockPrompt -> dismissAutoUnlockPrompt()
            is MainUiAction.SavePassword -> savePassword(action.name, action.passwordValue)
            is MainUiAction.DeletePassword -> deletePasswordWithUndo(action.entity)
            is MainUiAction.RestorePassword -> restorePassword(action.entity)
            is MainUiAction.SelectSavedPassword -> {
                password.value = action.passwordValue
                showPasswordListDialog.value = false
                _uiState.update { it.copy(password = action.passwordValue, showPasswordListDialog = false) }
            }
            is MainUiAction.RequestOpenPasswordList -> emitEffect(UiEffect.TriggerBiometricAuth)
            is MainUiAction.RequestOpenSavePassword -> {
                showSavePasswordDialog.value = true
                _uiState.update { it.copy(showSavePasswordDialog = true) }
            }
            is MainUiAction.ExportVault -> {
                viewModelScope.launch {
                    val result = withContext(ioDispatcher) {
                        try {
                            val context = getApplication<android.app.Application>().applicationContext
                            val stream = context.contentResolver.openOutputStream(action.uri, "wt")
                            if (stream != null) {
                                passwordVaultUseCase.exportEncryptedVault(stream)
                            } else {
                                com.max97k.pddf.util.Result.Error(IllegalStateException("Could not open output stream"))
                            }
                        } catch (e: Exception) {
                            com.max97k.pddf.util.Result.Error(e)
                        }
                    }
                    val context = getApplication<android.app.Application>().applicationContext
                    when (result) {
                        is com.max97k.pddf.util.Result.Success -> emitEffect(UiEffect.ShowSnackbar(context.getString(R.string.msg_vault_exported)))
                        is com.max97k.pddf.util.Result.Error -> emitEffect(UiEffect.ShowSnackbar(context.getString(R.string.msg_vault_export_failed)))
                        else -> {}
                    }
                }
            }
            is MainUiAction.ImportVault -> {
                viewModelScope.launch {
                    val result = withContext(ioDispatcher) {
                        try {
                            val context = getApplication<android.app.Application>().applicationContext
                            val stream = context.contentResolver.openInputStream(action.uri)
                            if (stream != null) {
                                passwordVaultUseCase.importEncryptedVault(stream)
                            } else {
                                com.max97k.pddf.util.Result.Error(IllegalStateException("Could not open input stream"))
                            }
                        } catch (e: Exception) {
                            com.max97k.pddf.util.Result.Error(e)
                        }
                    }
                    val context = getApplication<android.app.Application>().applicationContext
                    when (result) {
                        is com.max97k.pddf.util.Result.Success -> emitEffect(UiEffect.ShowSnackbar(context.getString(R.string.msg_vault_imported, result.data)))
                        is com.max97k.pddf.util.Result.Error -> emitEffect(UiEffect.ShowSnackbar(context.getString(R.string.msg_vault_import_failed)))
                        else -> {}
                    }
                }
            }
            is MainUiAction.SetSavePasswordDialogVisible -> {
                showSavePasswordDialog.value = action.visible
                _uiState.update { it.copy(showSavePasswordDialog = action.visible) }
            }
            is MainUiAction.SetPasswordListDialogVisible -> {
                showPasswordListDialog.value = action.visible
                _uiState.update { it.copy(showPasswordListDialog = action.visible) }
            }
            is MainUiAction.SetWhatsNewDialogVisible -> {
                _uiState.update { it.copy(showWhatsNewDialog = action.visible) }
            }
            is MainUiAction.SetBatchFailureDialogVisible -> {
                _uiState.update { it.copy(showBatchFailureDialog = action.visible) }
            }
            is MainUiAction.RetryFailedBatchItems -> {
                _uiState.update { it.copy(showBatchFailureDialog = false) }
                handleRetryFailedBatchItems(action)
            }
            is MainUiAction.SetPreviewPdfUri -> {
                previewPdfUri.value = action.uri
                _uiState.update { it.copy(previewPdfUri = action.uri) }
            }
            is MainUiAction.SetStampDialogVisible -> {
                showStampDialog.value = action.visible
                _uiState.update { it.copy(showStampDialog = action.visible) }
            }
            is MainUiAction.RequestStampSaveAsPicker -> {
                emitEffect(UiEffect.LaunchCreateStampedDocument("stamped_document.pdf", action.config))
            }
            is MainUiAction.StampPages -> {
                val sourceUri = uiState.value.activePreviewUri ?: uiState.value.selectedUris.firstOrNull()
                if (sourceUri != null) {
                    viewModelScope.launch {
                        isProcessing.value = true
                        _uiState.update { it.copy(isProcessing = true, statusMessage = "⏳ Stamping page numbers...") }

                        val success = stampPageNumbersUseCase.stamp(
                            sourceUri = sourceUri.toString(),
                            destUri = action.destUri.toString(),
                            format = action.config.format,
                            position = action.config.position,
                            fontSize = action.config.fontSize,
                            margin = action.config.margin,
                            passwordValue = uiState.value.password
                        )

                        isProcessing.value = false
                        if (success) {
                            _uiState.update { it.copy(isProcessing = false, statusMessage = "✅ Successfully stamped document.") }
                            emitEffect(UiEffect.ShowToast("Document stamped successfully"))
                        } else {
                            _uiState.update { it.copy(isProcessing = false, statusMessage = "❌ Failed to stamp document") }
                            emitEffect(UiEffect.ShowToast("Failed to stamp document"))
                        }
                    }
                }
            }
            is MainUiAction.SetTheme -> setTheme(action.mode)
            is MainUiAction.SetDensityMode -> setDensityMode(action.mode)
            is MainUiAction.UpdateConflictSettings -> updateConflictSettings(action.mode, action.remember)
            is MainUiAction.SetScreenshotProtection -> setScreenshotProtection(action.enabled)
            is MainUiAction.SetAutoLockDuration -> {
                viewModelScope.launch {
                    securityPreferences.saveAutoLockDuration(action.duration)
                }
                onUserInteraction()
            }
            is MainUiAction.CopyUriStream -> copyUriStream(getApplication<Application>(), action.sourceUri, action.destUri)
            is MainUiAction.OpenPdfExternal -> emitEffect(UiEffect.OpenPdfExternally(action.uri))
            is MainUiAction.SharePdf -> emitEffect(UiEffect.SharePdf(action.uri))
            is MainUiAction.OpenDownloads -> emitEffect(UiEffect.OpenFileDownloads)
            is MainUiAction.OpenUrl -> emitEffect(UiEffect.OpenUrl(action.url))
            is MainUiAction.ReversePages -> reversePages(action.uri)
            is MainUiAction.AppBackgrounded -> onAppBackgrounded()
            is MainUiAction.AppForegrounded -> onAppForegrounded()
            is MainUiAction.RequestSaveAttachment -> {
                // UI layer handles launcher via SideEffect
            }
            is MainUiAction.SaveAttachmentToUri -> {
                selectedUris.value.firstOrNull()?.let { sourceUri ->
                    saveAttachment(getApplication<Application>(), sourceUri.toString(), action.attachmentName, action.destUri.toString(), password.value)
                }
            }
            is MainUiAction.RequestSaveAllAttachments -> {
                // UI layer handles launcher via SideEffect
            }
            is MainUiAction.SaveAllAttachmentsToDirectory -> {
                selectedUris.value.firstOrNull()?.let { sourceUri ->
                    saveAllAttachments(getApplication<Application>(), sourceUri.toString(), action.directoryUri.toString(), password.value)
                }
            }
            is MainUiAction.CheckForUpdates -> {
                viewModelScope.launch {
                    checkAppUpdateUseCase.checkForUpdate(userInitiated = true)
                }
            }
            is MainUiAction.SilentCheckForUpdates -> {
                viewModelScope.launch {
                    checkAppUpdateUseCase.checkForUpdate(userInitiated = false)
                }
            }
            is MainUiAction.StartFlexibleUpdate -> {
                checkAppUpdateUseCase.startFlexibleUpdate(action.launcher)
            }
            is MainUiAction.CompleteAppUpdate -> {
                viewModelScope.launch {
                    checkAppUpdateUseCase.completeUpdate()
                }
            }
            is MainUiAction.SetBatchNotificationPreference -> {
                setBatchNotificationPreference(action.pref)
            }
            is MainUiAction.ResetAppUpdateStatus -> {
                checkAppUpdateUseCase.resetStatus()
            }
            is MainUiAction.AddWatermark -> {
                viewModelScope.launch {
                    val context = getApplication<Application>()
                    val tempFile = java.io.File(java.io.File(context.cacheDir, "decrypted").apply { mkdirs() }, "watermarked_temp_${System.currentTimeMillis()}.pdf")
                    tempFile.deleteOnExit()
                    val success = pdfRepository.addWatermark(action.uri.toString(), tempFile.absolutePath, action.text)
                    if (success) {
                        val shareUri = pdfRepository.getShareableUri(tempFile.absolutePath)
                        emitEffect(UiEffect.SharePdf(Uri.parse(shareUri)))
                    } else {
                        emitEffect(UiEffect.ShowToast("Failed to apply watermark"))
                    }
                }
            }
            is MainUiAction.RotatePreview -> {
                val currentUri = uiState.value.previewPdfUri ?: return
                viewModelScope.launch(ioDispatcher) {
                    isProcessing.value = true
                    _uiState.update { it.copy(isProcessing = true) }
                    try {
                        val success = decryptPdfUseCase.rotatePages(currentUri.toString(), currentUri.toString(), null, action.degrees)
                        if (success) {
                            withContext(Dispatchers.Main) {
                                _uiState.update { it.copy(previewPdfUri = null) }
                                previewPdfUri.value = null
                                kotlinx.coroutines.delay(50)
                                _uiState.update { it.copy(previewPdfUri = currentUri) }
                                previewPdfUri.value = currentUri
                            }
                        }
                    } finally {
                        isProcessing.value = false
                        _uiState.update { it.copy(isProcessing = false) }
                    }
                }
            }
            is MainUiAction.RequestReEncrypt -> {
                _uiState.update { it.copy(showReEncryptDialog = true, activeReEncryptUri = action.uri) }
            }
            is MainUiAction.DismissReEncryptDialog -> {
                _uiState.update { it.copy(showReEncryptDialog = false, activeReEncryptUri = null) }
            }
            is MainUiAction.SubmitReEncrypt -> {
                val uri = _uiState.value.activeReEncryptUri
                if (uri != null) {
                    _uiState.update { it.copy(showReEncryptDialog = false, isProcessing = true) }
                    viewModelScope.launch {
                        val charsCopy = action.passwordChars.copyOf() // In case it gets wiped too early by UI
                        com.max97k.pddf.util.MemoryUtils.wipe(action.passwordChars) // wipe UI copy if we can

                        val destUriString = uri.toString()
                        val result = decryptPdfUseCase.reEncrypt(
                            inputUriString = uri.toString(),
                            outputUriString = destUriString,
                            newPasswordChars = charsCopy
                        )
                        com.max97k.pddf.util.MemoryUtils.wipe(charsCopy)

                        _uiState.update { state ->
                            state.copy(
                                isProcessing = false,
                                activeReEncryptUri = null,
                                statusMessage = if (result.isSuccess) "✅ PDF Protected Successfully" else "❌ Failed to Protect PDF"
                            )
                        }
                        if (result.isSuccess) {
                            emitEffect(UiEffect.ShowSnackbar("PDF Protected Successfully"))
                        } else {
                            emitEffect(UiEffect.ShowSnackbar("Failed to Protect PDF"))
                        }
                    }
                } else {
                    _uiState.update { it.copy(showReEncryptDialog = false) }
                    com.max97k.pddf.util.MemoryUtils.wipe(action.passwordChars)
                }
            }
        }
    }


    private fun handleExportRequest(format: String) {
        val fileName = "metadata_report_${System.currentTimeMillis()}.$format"
        _uiState.update { it.copy(exportFormat = format) }
        emitEffect(UiEffect.LaunchCreateExportDocument(fileName, format))
    }

    private fun exportReportToUri(context: Context, uri: Uri, format: String) {
        val state = uiState.value
        val uris = state.selectedUris
        val names = state.selectedFileNames

        if (uris.isEmpty()) return

        viewModelScope.launch {
            isProcessing.value = true
            statusMessage.value = "Processing..."

            try {
                val metadataList = mutableListOf<Pair<String, PdfMetadata>>()
                for (i in uris.indices) {
                    val fileUri = uris[i]
                    val fileName = names.getOrNull(i) ?: "unknown.pdf"

                    val meta = decryptPdfUseCase.extractMetadata(fileUri.toString(), state.password)
                    if (meta != null) {
                        metadataList.add(Pair(fileName, meta))
                    } else {
                        // Fallback metadata if extraction fails
                        metadataList.add(Pair(fileName, PdfMetadata(
                            title = "Unknown",
                            author = "Unknown",
                            pageCount = 0,
                            fileSizeMb = 0.0,
                            pdfVersion = "Unknown",
                            encryptionMethod = "Unknown",
                            canPrint = false,
                            canCopy = false
                        )))
                    }
                }

                val outputStream = withContext(ioDispatcher) {
                    context.contentResolver.openOutputStream(uri, "wt")
                }

                if (outputStream != null) {
                    val success = if (format == "csv") {
                        exportMetadataReportUseCase.exportToCsv(metadataList, outputStream)
                    } else {
                        exportMetadataReportUseCase.exportToJson(metadataList, outputStream)
                    }

                    if (success) {
                        statusMessage.value = context.getString(R.string.summary_decrypted_saved, metadataList.size)
                    } else {
                        statusMessage.value = context.getString(R.string.summary_error, 1)
                    }
                } else {
                    statusMessage.value = context.getString(R.string.summary_error, 1)
                }
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) {
                    android.util.Log.e("MainViewModel", "Failed to export metadata report", e)
                }
                statusMessage.value = context.getString(R.string.summary_error, 1)
            } finally {
                isProcessing.value = false
            }
        }
    }
    private fun handleSaveAsRequest() {
        val state = uiState.value
        if (state.isBatch) {
            emitEffect(UiEffect.LaunchDirectoryPicker)
        } else {
            val fileName = state.selectedFileNames.firstOrNull() ?: "decrypted.pdf"
            emitEffect(UiEffect.LaunchCreateDocument(fileName))
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Semantic Helper Methods
    // ---------------------------------------------------------------------------------------------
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
        viewModelScope.launch {
            securityPreferences.saveScreenshotProtection(enabled)
            // _uiState is not updated directly — the combine() picks it up
            // via securityPreferences.screenshotProtection StateFlow automatically.
        }
    }

    fun setBatchNotificationPreference(pref: com.max97k.pddf.data.NotificationPreference) {
        viewModelScope.launch {
            securityPreferences.saveBatchNotificationPreference(pref)
        }
    }

    fun triggerOpenDocumentPicker() {
        requestOpenDocumentPicker.value = true
        emitEffect(UiEffect.LaunchFilePicker)
    }

    fun onDocumentPickerLaunched() {
        requestOpenDocumentPicker.value = false
    }

    fun updateConflictSettings(mode: ConflictMode, remember: Boolean) {
        conflictMode.value = mode
        rememberConflictChoice.value = remember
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
            val currentUris = selectedUris.value
            val uriSet = uris.toHashSet()
            val removedUris = currentUris.filterNot { it in uriSet }
            for (removedUri in removedUris) {
                FileUtils.releasePersistableUriPermissionSafely(context, removedUri)
            }
            FileUtils.pruneStalePersistedUriPermissions(context, uris)

            val pdfPairs = uris.mapNotNull { uri ->
                val name = FileUtils.getFileName(context, uri)
                val type = try {
                    context.contentResolver.getType(uri)
                } catch (_: SecurityException) {
                    null
                }
                val isPdf = name.endsWith(".pdf", ignoreCase = true) ||
                        type?.contains("pdf", ignoreCase = true) == true
                if (isPdf) Pair(uri, name) else null
            }

            val pdfUris = pdfPairs.map { it.first }
            val pdfNames = pdfPairs.map { it.second }

            selectedUris.value = pdfUris
            selectedFileNames.value = pdfNames
            selectedMetadata.value = null
            statusMessage.value = null

            _uiState.update {
                it.copy(
                    selectedUris = pdfUris.toImmutableList(),
                    selectedFileNames = pdfNames.toImmutableList(),
                    selectedMetadata = null,
                    statusMessage = null
                )
            }

            if (pdfUris.isNotEmpty()) {
                checkSelectedPdfs(context, pdfPairs)
            }
        }
    }

    private fun handleRetryFailedBatchItems(action: MainUiAction.RetryFailedBatchItems) {
        val context = getApplication<Application>()
        batchJob?.cancel()
        batchJob = viewModelScope.launch {
            val previousFailedFiles = batchState.value.failedFiles
            val unselectedFailures = previousFailedFiles.filter { Uri.parse(it.uri) !in action.selectedUris }

            val initBatch = BatchState(isProcessing = true, progress = 0, total = action.selectedUris.size)
            batchState.value = initBatch
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    statusMessage = "Processing...",
                    batchState = initBatch,
                    showBatchFailureDialog = false
                )
            }

            ensurePdfBoxInitialized()

            val result = if (!lastBatchWasInPlace) {
                val outputDir = lastOutputDirectoryUri
                if (outputDir == null) {
                    val errMsg = "Error: Original output directory unknown."
                    statusMessage.value = errMsg
                    isProcessing.value = false
                    batchState.value = BatchState(failedFiles = previousFailedFiles)
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            statusMessage = errMsg,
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
                    onProgress = { current, _ ->
                        val updatedBatch = batchState.value.copy(progress = current)
                        batchState.value = updatedBatch
                        _uiState.update { it.copy(batchState = updatedBatch) }
                    }
                )
            } else {
                batchProcessUseCase.processInPlace(
                    inputUriStrings = action.selectedUris.map { it.toString() },
                    passwordValue = action.alternativePassword,
                    onProgress = { current, _ ->
                        val updatedBatch = batchState.value.copy(progress = current)
                        batchState.value = updatedBatch
                        _uiState.update { it.copy(batchState = updatedBatch) }
                    }
                )
            }

            val summaryList = mutableListOf<String>()
            if (result.successCount > 0) summaryList.add(context.getString(R.string.summary_decrypted_saved, result.successCount))
            if (result.notEncryptedCount > 0) summaryList.add(context.getString(R.string.summary_not_encrypted, result.notEncryptedCount))
            if (result.wrongPasswordCount > 0) summaryList.add(context.getString(R.string.summary_wrong_password, result.wrongPasswordCount))
            if (result.unsupportedCount > 0) summaryList.add(context.getString(R.string.summary_unsupported, result.unsupportedCount))
            if (result.errorCount > 0) summaryList.add(context.getString(R.string.summary_error, result.errorCount))
            if (result.cancelledCount > 0) summaryList.add("Cancelled: ${result.cancelledCount} files")

            val finalMsg = summaryList.joinToString("\n")
            statusMessage.value = finalMsg
            val finalLastUri = result.lastDecryptedUri?.let { Uri.parse(it) }

            val remainingFailures = unselectedFailures + result.failedFiles
            batchState.value = BatchState(failedFiles = remainingFailures.toImmutableList())
            _uiState.update {
                it.copy(
                    isProcessing = false,
                    statusMessage = finalMsg,
                    lastDecryptedUri = finalLastUri ?: it.lastDecryptedUri,
                    batchState = BatchState(failedFiles = remainingFailures.toImmutableList())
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
                    val fileSizeBytes = com.max97k.pddf.util.FileUtils.getFileSize(getApplication(), uri)
                    if (stream != null) {
                        stream.use { inputStream ->
                            val doc = com.tom_roush.pdfbox.pdmodel.PDDocument.load(
                                inputStream.buffered(),
                                com.max97k.pddf.util.MemoryUtils.getOptimalMemorySetting(fileSizeBytes)
                            )
                            doc.use {
                                if (!it.isEncrypted) unencryptedNames.add(fileName)
                            }
                        }
                    } else {
                        corruptedNames.add(fileName)
                    }
                } catch (_: com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException) {
                    // Valid password-encrypted PDF, normal expectation
                } catch (e: Exception) {
                    val msg = e.message?.lowercase() ?: ""
                    if (msg.contains("password") || msg.contains("incorrect password") || msg.contains("password is required")) {
                        // Valid password-encrypted PDF, normal expectation
                    } else if (msg.contains("security handler") ||
                        msg.contains("cryptfilter") ||
                        msg.contains("certificate") ||
                        msg.contains("public key") ||
                        msg.contains("unsupported") ||
                        msg.contains("filter") ||
                        msg.contains("drm") ||
                        msg.contains("algorithm")
                    ) {
                        unsupportedNames.add(fileName)
                    } else {
                        corruptedNames.add(fileName)
                    }
                }
            }

            selectedMetadata.value = extractedMetadata

            val warnings = mutableListOf<String>()
            if (unencryptedNames.isNotEmpty()) {
                warnings.add(context.getString(R.string.msg_notice_some_unencrypted, unencryptedNames.joinToString(", ")))
            }
            if (unsupportedNames.isNotEmpty()) {
                warnings.add(context.getString(R.string.msg_warning_unsupported, unsupportedNames.joinToString(", ")))
            }
            if (corruptedNames.isNotEmpty()) {
                warnings.add("⚠️ Warning: ${corruptedNames.joinToString(", ")} is corrupted or unreadable.")
            }

            val finalMsg = if (warnings.isNotEmpty()) warnings.joinToString("\n") else null
            statusMessage.value = finalMsg

            _uiState.update {
                it.copy(
                    selectedMetadata = extractedMetadata,
                    statusMessage = finalMsg
                )
            }

            if (corruptedNames.isNotEmpty()) {
                emitEffect(UiEffect.ShowSnackbar("⚠️ Warning: ${corruptedNames.joinToString(", ")} is corrupted or unreadable."))
            }
        }
    }

    fun handleExternalPdfIntent(
        context: Context,
        uri: Uri,
        onViewerReady: (Uri) -> Unit = {}
    ) {
        viewModelScope.launch {
            val fileName = withContext(ioDispatcher) { FileUtils.getFileName(context, uri) }
            isAutoUnlocking.value = true
            autoUnlockTargetUri.value = uri
            autoUnlockFileName.value = fileName
            autoUnlockErrorMessage.value = null

            _uiState.update {
                it.copy(
                    isAutoUnlocking = true,
                    autoUnlockTargetUri = uri,
                    autoUnlockFileName = fileName,
                    autoUnlockErrorMessage = null
                )
            }

            ensurePdfBoxInitialized()

            when (val result = autoUnlockUseCase.tryAutoUnlock(uri.toString())) {
                is AutoUnlockUseCase.AutoUnlockResult.NotEncrypted -> {
                    isAutoUnlocking.value = false
                    lastDecryptedUri.value = uri
                    previewPdfUri.value = uri
                    _uiState.update { it.copy(isAutoUnlocking = false, lastDecryptedUri = uri, previewPdfUri = uri) }
                    onViewerReady(uri)
                }
                is AutoUnlockUseCase.AutoUnlockResult.UnlockedWithSavedPassword -> {
                    val msg = context.getString(R.string.summary_decrypted_saved, 1)
                    val outUri = Uri.parse(result.outputUri)
                    isAutoUnlocking.value = false
                    lastDecryptedUri.value = outUri
                    previewPdfUri.value = outUri
                    statusMessage.value = msg
                    _uiState.update {
                        it.copy(
                            isAutoUnlocking = false,
                            lastDecryptedUri = outUri,
                            previewPdfUri = outUri,
                            statusMessage = msg
                        )
                    }
                    onViewerReady(outUri)
                }
                is AutoUnlockUseCase.AutoUnlockResult.RequireManualPassword -> {
                    isAutoUnlocking.value = false
                    showAutoUnlockPasswordPrompt.value = true
                    _uiState.update { it.copy(isAutoUnlocking = false, showAutoUnlockPasswordPrompt = true) }
                }
                is AutoUnlockUseCase.AutoUnlockResult.Error -> {
                    isAutoUnlocking.value = false
                    showAutoUnlockPasswordPrompt.value = false
                    val errorMsg = result.message.ifBlank { context.getString(R.string.summary_error, 1) }
                    statusMessage.value = errorMsg
                    _uiState.update {
                        it.copy(
                            isAutoUnlocking = false,
                            showAutoUnlockPasswordPrompt = false,
                            statusMessage = errorMsg
                        )
                    }
                    emitEffect(UiEffect.ShowSnackbar(errorMsg))
                }
            }
        }
    }

    fun startAutoUnlockFlow(context: Context, uri: Uri, onViewerReady: (Uri) -> Unit = {}) {
        handleExternalPdfIntent(context, uri, onViewerReady)
    }

    fun decryptAndPreview(context: Context, uri: Uri, passwordValue: String) {
        viewModelScope.launch {
            if (autoUnlockFileName.value.isBlank()) {
                autoUnlockFileName.value = withContext(ioDispatcher) { FileUtils.getFileName(context, uri) }
            }
            autoUnlockTargetUri.value = uri
            unlockWithManualPassword(
                context = context,
                uri = uri,
                enteredPassword = passwordValue,
                rememberPassword = false
            )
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
            isProcessing.value = true
            autoUnlockErrorMessage.value = null
            _uiState.update { it.copy(isProcessing = true, autoUnlockErrorMessage = null) }

            ensurePdfBoxInitialized()

            val effectiveFileName = autoUnlockFileName.value.ifBlank {
                withContext(ioDispatcher) { FileUtils.getFileName(context, uri) }
            }

            val (status, resultUriString) = autoUnlockUseCase.unlockWithManualPassword(
                sourceUriString = uri.toString(),
                enteredPassword = enteredPassword,
                rememberPassword = rememberPassword,
                fileName = effectiveFileName
            )
            val resultUri = resultUriString?.let { Uri.parse(it) }

            isProcessing.value = false
            _uiState.update { it.copy(isProcessing = false) }

            when (status) {
                DecryptStatus.SUCCESS -> {
                    if (resultUri != null) {
                        val msg = context.getString(R.string.summary_decrypted_saved, 1)
                        lastDecryptedUri.value = resultUri
                        previewPdfUri.value = resultUri
                        showAutoUnlockPasswordPrompt.value = false
                        autoUnlockErrorMessage.value = null
                        statusMessage.value = msg
                        _uiState.update {
                            it.copy(
                                lastDecryptedUri = resultUri,
                                previewPdfUri = resultUri,
                                showAutoUnlockPasswordPrompt = false,
                                autoUnlockErrorMessage = null,
                                statusMessage = msg
                            )
                        }
                        onViewerReady(resultUri)
                    }
                }
                DecryptStatus.WRONG_PASSWORD -> {
                    val errMsg = context.getString(R.string.msg_wrong_password_try_again)
                    autoUnlockErrorMessage.value = errMsg
                    statusMessage.value = errMsg
                    _uiState.update { it.copy(autoUnlockErrorMessage = errMsg, statusMessage = errMsg) }
                }
                DecryptStatus.NOT_ENCRYPTED -> {
                    lastDecryptedUri.value = uri
                    previewPdfUri.value = uri
                    showAutoUnlockPasswordPrompt.value = false
                    _uiState.update {
                        it.copy(
                            lastDecryptedUri = uri,
                            previewPdfUri = uri,
                            showAutoUnlockPasswordPrompt = false
                        )
                    }
                    onViewerReady(uri)
                }
                DecryptStatus.UNSUPPORTED_ENCRYPTION -> {
                    showAutoUnlockPasswordPrompt.value = false
                    val warningMsg = context.getString(R.string.summary_unsupported, 1)
                    statusMessage.value = warningMsg
                    _uiState.update {
                        it.copy(
                            showAutoUnlockPasswordPrompt = false,
                            statusMessage = warningMsg
                        )
                    }
                    emitEffect(UiEffect.ShowSnackbar(warningMsg))
                }
                else -> {
                    val errMsg = context.getString(R.string.summary_error, 1)
                    autoUnlockErrorMessage.value = errMsg
                    statusMessage.value = errMsg
                    _uiState.update { it.copy(autoUnlockErrorMessage = errMsg, statusMessage = errMsg) }
                }
            }
        }
    }

    fun dismissAutoUnlockPrompt() {
        showAutoUnlockPasswordPrompt.value = false
        autoUnlockErrorMessage.value = null
        _uiState.update { it.copy(showAutoUnlockPasswordPrompt = false, autoUnlockErrorMessage = null) }
    }

    fun decryptPdfsInPlace(context: Context, inputUris: List<Uri>, passwordValue: String) {
        lastBatchWasInPlace = true
        batchJob = viewModelScope.launch {
            isProcessing.value = true
            statusMessage.value = "Processing..."
            val initBatch = BatchState(isProcessing = true, progress = 0, total = inputUris.size)
            batchState.value = initBatch
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    statusMessage = "Processing...",
                    batchState = initBatch,
                    showBatchFailureDialog = false
                )
            }

            ensurePdfBoxInitialized()

            val result = batchProcessUseCase.processInPlace(
                inputUriStrings = inputUris.map { it.toString() },
                passwordValue = passwordValue,
                onProgress = { current, _ ->
                    val updatedBatch = batchState.value.copy(progress = current)
                    batchState.value = updatedBatch
                    _uiState.update { it.copy(batchState = updatedBatch) }
                }
            )

            val summaryList = mutableListOf<String>()
            if (result.successCount > 0) summaryList.add(context.getString(R.string.summary_decrypted_saved, result.successCount))
            if (result.notEncryptedCount > 0) summaryList.add(context.getString(R.string.summary_not_encrypted, result.notEncryptedCount))
            if (result.wrongPasswordCount > 0) summaryList.add(context.getString(R.string.summary_wrong_password, result.wrongPasswordCount))
            if (result.unsupportedCount > 0) summaryList.add(context.getString(R.string.summary_unsupported, result.unsupportedCount))
            if (result.errorCount > 0) summaryList.add(context.getString(R.string.summary_error, result.errorCount))
            if (result.cancelledCount > 0) summaryList.add("Cancelled: ${result.cancelledCount} files")

            val finalMsg = summaryList.joinToString("\n")
            statusMessage.value = finalMsg
            val finalLastUri = result.lastDecryptedUri?.let { Uri.parse(it) }
            if (finalLastUri != null) {
                lastDecryptedUri.value = finalLastUri
            }
            isProcessing.value = false
            val remainingFailures = result.failedFiles
            batchState.value = BatchState(failedFiles = remainingFailures.toImmutableList())

            _uiState.update {
                it.copy(
                    statusMessage = finalMsg,
                    lastDecryptedUri = finalLastUri ?: it.lastDecryptedUri,
                    isProcessing = false,
                    batchState = BatchState(failedFiles = remainingFailures.toImmutableList())
                )
            }
        }
    }

    fun decryptAndOverwrite(context: Context, inputUris: List<Uri>, passwordValue: String) {
        decryptPdfsInPlace(context, inputUris, passwordValue)
    }


    fun decryptPdfsToZip(
        context: Context,
        inputUris: List<Uri>,
        destZipUri: Uri,
        passwordValue: String
    ) {
        batchJob = viewModelScope.launch {
            isProcessing.value = true
            statusMessage.value = "Processing..."
            val initBatch = BatchState(isProcessing = true, progress = 0, total = inputUris.size)
            batchState.value = initBatch
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    statusMessage = "Processing...",
                    batchState = initBatch
                )
            }

            ensurePdfBoxInitialized()

            // Decrypt to temp directory first
            var successCount = 0
            var errorCount = 0
            val tempUris = mutableListOf<String>()

            for ((index, inputUri) in inputUris.withIndex()) {
                ensureActive()
                val tempUri = pdfRepository.createTempFile("decrypted_${System.currentTimeMillis()}_$index", ".pdf")
                val status = decryptPdfUseCase.decrypt(
                    inputUriString = inputUri.toString(),
                    outputUriString = tempUri,
                    passwordValue = passwordValue
                )

                if (status == com.max97k.pddf.DecryptStatus.SUCCESS) {
                    tempUris.add(tempUri)
                    successCount++
                } else {
                    pdfRepository.deleteFile(tempUri)
                    errorCount++
                }

                // Update progress for decryption phase
                val updatedBatch = batchState.value.copy(progress = index + 1)
                batchState.value = updatedBatch
                _uiState.update { it.copy(batchState = updatedBatch) }
            }

            // Package to ZIP
            val zipSuccess = if (tempUris.isNotEmpty()) {
                pdfRepository.packageToZip(tempUris, destZipUri.toString()) { current, _ ->
                    // optional: progress update for zipping
                }
            } else false

            // Cleanup temp files
            tempUris.forEach { pdfRepository.deleteFile(it) }

            val finalMsg = if (zipSuccess) {
                context.getString(R.string.summary_decrypted_saved, successCount)
            } else if (tempUris.isEmpty()) {
                context.getString(R.string.msg_wrong_password_try_again)
            } else {
                "Failed to create ZIP archive"
            }

            isProcessing.value = false
            batchState.value = BatchState()

            _uiState.update {
                it.copy(
                    statusMessage = finalMsg,
                    isProcessing = false,
                    batchState = BatchState()
                )
            }
        }
    }

    fun decryptPdfToUri(context: Context, inputUri: Uri, destUri: Uri, passwordValue: String) {
        viewModelScope.launch {
            isProcessing.value = true
            statusMessage.value = "Processing..."
            _uiState.update { it.copy(isProcessing = true, statusMessage = "Processing...") }

            ensurePdfBoxInitialized()
            val (status, duration) = decryptPdfUseCase.decryptWithTiming(inputUri.toString(), destUri.toString(), passwordValue)
            val msg = when (status) {
                DecryptStatus.SUCCESS -> context.getString(R.string.summary_decrypted_saved, 1)
                DecryptStatus.NOT_ENCRYPTED -> context.getString(R.string.summary_not_encrypted, 1)
                DecryptStatus.WRONG_PASSWORD -> context.getString(R.string.summary_wrong_password, 1)
                DecryptStatus.UNSUPPORTED_ENCRYPTION -> context.getString(R.string.summary_unsupported, 1)
                DecryptStatus.ERROR -> context.getString(R.string.summary_error, 1)
            }

            statusMessage.value = msg
            if (status == DecryptStatus.SUCCESS) {
                lastDecryptedUri.value = destUri
            }
            isProcessing.value = false

            _uiState.update {
                it.copy(
                    isProcessing = false,
                    statusMessage = msg,
                    lastDecryptedUri = if (status == DecryptStatus.SUCCESS) destUri else it.lastDecryptedUri,
                    lastDecryptionDurationMs = if (status == DecryptStatus.SUCCESS) duration else null
                )
            }
        }
    }

    fun decryptAndSaveAs(context: Context, inputUri: Uri?, destUri: Uri, passwordValue: String) {
        if (inputUri != null) {
            decryptPdfToUri(context, inputUri, destUri, passwordValue)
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
        batchJob = viewModelScope.launch {
            isProcessing.value = true
            statusMessage.value = "Processing..."
            val initBatch = BatchState(isProcessing = true, progress = 0, total = inputUris.size)
            batchState.value = initBatch
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    statusMessage = "Processing...",
                    batchState = initBatch,
                    showBatchFailureDialog = false
                )
            }

            ensurePdfBoxInitialized()

            val result = batchProcessUseCase.processToDirectory(
                inputUriStrings = inputUris.map { it.toString() },
                outputDirectoryUriString = outputDirectoryUri.toString(),
                passwordValue = passwordValue,
                conflictMode = conflictMode,
                onProgress = { current, _ ->
                    val updatedBatch = batchState.value.copy(progress = current)
                    batchState.value = updatedBatch
                    _uiState.update { it.copy(batchState = updatedBatch) }
                }
            )

            if (result.errorOutputDir) {
                val errOutputDir = context.getString(R.string.msg_error_output_dir)
                statusMessage.value = errOutputDir
                isProcessing.value = false
                batchState.value = BatchState(failedFiles = result.failedFiles.toImmutableList())
                _uiState.update {
                    it.copy(
                        statusMessage = errOutputDir,
                        isProcessing = false,
                        batchState = BatchState(failedFiles = result.failedFiles.toImmutableList())
                    )
                }
                return@launch
            }

            val summaryList = mutableListOf<String>()
            if (result.successCount > 0) summaryList.add(context.getString(R.string.summary_decrypted_saved, result.successCount))
            if (result.notEncryptedCount > 0) summaryList.add(context.getString(R.string.summary_not_encrypted, result.notEncryptedCount))
            if (result.wrongPasswordCount > 0) summaryList.add(context.getString(R.string.summary_wrong_password, result.wrongPasswordCount))
            if (result.unsupportedCount > 0) summaryList.add(context.getString(R.string.summary_unsupported, result.unsupportedCount))
            if (result.errorCount > 0) summaryList.add(context.getString(R.string.summary_error, result.errorCount))
            if (result.cancelledCount > 0) summaryList.add("Cancelled: ${result.cancelledCount} files")

            val finalMsg = summaryList.joinToString("\n")
            statusMessage.value = finalMsg
            val finalLastUri = result.lastDecryptedUri?.let { Uri.parse(it) }
            if (finalLastUri != null) {
                lastDecryptedUri.value = finalLastUri
            }
            isProcessing.value = false
            val remainingFailures = result.failedFiles
            batchState.value = BatchState(failedFiles = remainingFailures.toImmutableList())

            _uiState.update {
                it.copy(
                    statusMessage = finalMsg,
                    lastDecryptedUri = finalLastUri ?: it.lastDecryptedUri,
                    isProcessing = false,
                    batchState = BatchState(failedFiles = remainingFailures.toImmutableList())
                )
            }
        }
    }

    fun decryptMultiplePdfs(
        context: Context,
        inputUris: List<Uri>,
        outputDirectoryUri: Uri,
        passwordValue: String,
        prefix: String = "",
        overwrite: Boolean = false
    ) {
        val mode = if (overwrite) ConflictMode.OVERWRITE else ConflictMode.SAVE_AS_COPY
        decryptPdfsToDirectory(context, inputUris, outputDirectoryUri, passwordValue, mode)
    }

    private fun reversePages(sourceUri: Uri) {
        viewModelScope.launch(ioDispatcher) {
            isProcessing.value = true
            _uiState.update { it.copy(isProcessing = true) }
            val result = reversePdfPagesUseCase.reversePages(sourceUri.toString())
            result.onSuccess { reversedUriString ->
                emitEffect(UiEffect.SharePdf(Uri.parse(reversedUriString)))
            }.onFailure { error ->
                emitEffect(UiEffect.ShowSnackbar(error.localizedMessage ?: "Failed to reverse pages"))
            }
            isProcessing.value = false
            _uiState.update { it.copy(isProcessing = false) }
        }
    }

    fun copyUriStream(context: Context, sourceUri: Uri, destUri: Uri) {
        viewModelScope.launch(ioDispatcher) {
            isProcessing.value = true
            _uiState.update { it.copy(isProcessing = true) }
            try {
                val bytesCopied = decryptPdfUseCase.openSafeInputStream(sourceUri.toString())?.use { input ->
                    decryptPdfUseCase.openSafeOutputStream(destUri.toString())?.use { output ->
                        input.copyTo(output)
                    }
                } ?: -1L

                if (bytesCopied > 0) {
                    val msg = context.getString(R.string.summary_decrypted_saved, 1)
                    statusMessage.value = msg
                    lastDecryptedUri.value = destUri
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            statusMessage = msg,
                            lastDecryptedUri = destUri
                        )
                    }
                    emitEffect(UiEffect.ShowToast(msg))
                } else {
                    val errMsg = context.getString(R.string.summary_error, 1)
                    statusMessage.value = errMsg
                    _uiState.update { it.copy(isProcessing = false, statusMessage = errMsg) }
                    emitEffect(UiEffect.ShowToast(errMsg))
                }
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) {
                    android.util.Log.e("MainViewModel", "Unexpected error in batch process", e)
                }
                val errMsg = context.getString(R.string.summary_error, 1)
                statusMessage.value = errMsg
                _uiState.update { it.copy(isProcessing = false, statusMessage = errMsg) }
                emitEffect(UiEffect.ShowToast(errMsg))
            } finally {
                isProcessing.value = false
            }
        }
    }

    fun cancelBatch() {
        batchJob?.cancel()
    }

    fun saveAttachment(context: Context, sourceUriString: String, attachmentName: String, destUriString: String, passwordValue: String) {
        viewModelScope.launch(ioDispatcher) {
            isProcessing.value = true
            _uiState.update { it.copy(isProcessing = true) }
            val success = extractAttachmentsUseCase.saveAttachment(sourceUriString, attachmentName, destUriString, passwordValue)
            if (success) {
                emitEffect(UiEffect.ShowToast(context.getString(R.string.summary_decrypted_saved, 1)))
            } else {
                emitEffect(UiEffect.ShowToast(context.getString(R.string.summary_error, 1)))
            }
            isProcessing.value = false
            _uiState.update { it.copy(isProcessing = false) }
        }
    }

    fun saveAllAttachments(context: Context, sourceUriString: String, directoryUriString: String, passwordValue: String) {
        viewModelScope.launch(ioDispatcher) {
            isProcessing.value = true
            _uiState.update { it.copy(isProcessing = true) }
            val attachments = extractAttachmentsUseCase.getAttachments(sourceUriString, passwordValue)
            var successCount = 0
            for (attachment in attachments) {
                val destUri = com.max97k.pddf.util.FileUtils.findChildUriInTree(context, Uri.parse(directoryUriString), attachment.name)?.toString()
                    ?: pdfRepository.createDocumentInDirectory(directoryUriString, attachment.name, attachment.mimeType)
                if (destUri != null) {
                    if (extractAttachmentsUseCase.saveAttachment(sourceUriString, attachment.name, destUri, passwordValue)) {
                        successCount++
                    }
                }
            }
            if (successCount == attachments.size && successCount > 0) {
                emitEffect(UiEffect.ShowToast(context.getString(R.string.summary_decrypted_saved, successCount)))
            } else if (successCount > 0) {
                emitEffect(UiEffect.ShowToast("Saved $successCount / ${attachments.size} attachments"))
            } else {
                emitEffect(UiEffect.ShowToast(context.getString(R.string.summary_error, 1)))
            }
            isProcessing.value = false
            _uiState.update { it.copy(isProcessing = false) }
        }
    }

    fun savePassword(name: String, passwordValue: String) {
        viewModelScope.launch(ioDispatcher) {
            passwordVaultUseCase.insertPassword(name, passwordValue)
            showSavePasswordDialog.value = false
            _uiState.update { it.copy(showSavePasswordDialog = false) }
        }
    }

    fun restorePassword(entity: PasswordEntity) {
        viewModelScope.launch(ioDispatcher) {
            passwordVaultUseCase.insertPassword(entity.name, entity.passwordValue)
        }
    }

    fun deletePassword(id: Int) {
        viewModelScope.launch(ioDispatcher) {
            passwordVaultUseCase.deletePassword(id)
        }
    }

    fun deletePasswordWithUndo(entity: PasswordEntity) {
        deletePassword(entity.id)
    }

    fun onUserInteraction() {
        lastInteractionTime = System.currentTimeMillis()
        autoLockJob?.cancel()
        val duration = uiState.value.autoLockDuration
        if (duration > 0) {
            autoLockJob = viewModelScope.launch {
                kotlinx.coroutines.delay(duration)
                triggerAutoLock()
            }
        }
    }

    private fun triggerAutoLock() {
        clearSensitiveData()
        _uiState.update { it.copy(previewPdfUri = null, isAutoUnlocking = false) }
        previewPdfUri.value = null
        isAutoUnlocking.value = false
        FileUtils.cleanUpDecryptedCache(getApplication<Application>())
    }

    fun onAppBackgrounded() {
        backgroundTime = System.currentTimeMillis()
        autoLockJob?.cancel()
    }

    fun onAppForegrounded() {
        val duration = uiState.value.autoLockDuration
        if (backgroundTime > 0 && duration > 0 && (System.currentTimeMillis() - backgroundTime) > duration) {
            triggerAutoLock()
        }
        backgroundTime = 0
        onUserInteraction()
    }

    fun clearSensitiveData() {
        val currentChars = password.value.toCharArray()
        MemoryUtils.wipe(currentChars)
        password.value = ""
        showSavePasswordDialog.value = false
        showPasswordListDialog.value = false
        _uiState.update {
            it.copy(
                password = "",
                showSavePasswordDialog = false,
                showPasswordListDialog = false
            )
        }
    }

    internal suspend fun decryptSinglePdf(context: Context, inputUri: Uri, outputUri: Uri, passwordValue: String): Pair<DecryptStatus, Long> {
        ensurePdfBoxInitialized()
        return decryptPdfUseCase.decryptWithTiming(inputUri.toString(), outputUri.toString(), passwordValue)
    }

    // ---------------------------------------------------------------------------------------------
    // Test Harness Helper (Allows Direct State Injection in Unit / Screenshot Tests)
    // ---------------------------------------------------------------------------------------------
    fun updateStateForTesting(transform: (MainUiState) -> MainUiState) {
        _uiState.update(transform)
        val s = _uiState.value
        selectedUris.value = s.selectedUris
        selectedFileNames.value = s.selectedFileNames
        selectedMetadata.value = s.selectedMetadata
        password.value = s.password
        passwordVisible.value = s.passwordVisible
        isProcessing.value = s.isProcessing
        statusMessage.value = s.statusMessage
        lastDecryptedUri.value = s.lastDecryptedUri
        previewPdfUri.value = s.previewPdfUri
        batchState.value = s.batchState
        isAutoUnlocking.value = s.isAutoUnlocking
        showAutoUnlockPasswordPrompt.value = s.showAutoUnlockPasswordPrompt
        autoUnlockTargetUri.value = s.autoUnlockTargetUri
        autoUnlockFileName.value = s.autoUnlockFileName
        autoUnlockErrorMessage.value = s.autoUnlockErrorMessage
        showSavePasswordDialog.value = s.showSavePasswordDialog
        showPasswordListDialog.value = s.showPasswordListDialog
        conflictMode.value = s.conflictMode
        rememberConflictChoice.value = s.rememberConflictChoice
    }
}
