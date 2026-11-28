// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf

import android.app.Application
import androidx.room.Room
import com.max97k.pddf.data.AppDatabase
import com.max97k.pddf.data.PasswordRepository
import com.max97k.pddf.data.SecurityPreferences
import com.max97k.pddf.data.ThemePreferences
import com.max97k.pddf.data.repository.PdfRepositoryImpl
import com.max97k.pddf.domain.repository.PdfRepository
import com.max97k.pddf.domain.usecase.AutoUnlockUseCase
import com.max97k.pddf.domain.usecase.BatchProcessUseCase
import com.max97k.pddf.domain.usecase.DecryptPdfUseCase
import com.max97k.pddf.domain.usecase.PasswordVaultUseCase
import com.max97k.pddf.domain.usecase.ExportPlainTextUseCase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

fun createTestMainViewModel(
    application: Application,
    repository: PasswordRepository = PasswordRepository(
        Room.inMemoryDatabaseBuilder(application, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .passwordDao()
    ),
    themePreferences: ThemePreferences = ThemePreferences(application),
    securityPreferences: SecurityPreferences = SecurityPreferences(application),
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    pdfRepository: PdfRepository = PdfRepositoryImpl(application, ioDispatcher, com.max97k.pddf.domain.usecase.AnalyzePdfFontsUseCase()),
    decryptPdfUseCase: DecryptPdfUseCase = DecryptPdfUseCase(pdfRepository, ioDispatcher),
    passwordVaultUseCase: PasswordVaultUseCase = PasswordVaultUseCase(repository),
    autoUnlockUseCase: AutoUnlockUseCase = AutoUnlockUseCase(pdfRepository, decryptPdfUseCase, passwordVaultUseCase, ioDispatcher),
    batchProcessUseCase: BatchProcessUseCase = BatchProcessUseCase(pdfRepository, decryptPdfUseCase, repository, ioDispatcher),
    exportPlainTextUseCase: ExportPlainTextUseCase = ExportPlainTextUseCase(pdfRepository, ioDispatcher),
    appUpdateRepository: com.max97k.pddf.domain.repository.AppUpdateRepository = FakeAppUpdateRepository(),
    checkAppUpdateUseCase: com.max97k.pddf.domain.usecase.CheckAppUpdateUseCase = com.max97k.pddf.domain.usecase.CheckAppUpdateUseCase(appUpdateRepository),
    stampPageNumbersUseCase: com.max97k.pddf.domain.usecase.StampPageNumbersUseCase = com.max97k.pddf.domain.usecase.StampPageNumbersUseCase(pdfRepository, ioDispatcher),
    extractAttachmentsUseCase: com.max97k.pddf.domain.usecase.ExtractAttachmentsUseCase = com.max97k.pddf.domain.usecase.ExtractAttachmentsUseCase(pdfRepository, ioDispatcher)
): MainViewModel {
    return MainViewModel(
        application = application,
        repository = repository,
        themePreferences = themePreferences,
        securityPreferences = securityPreferences,
        ioDispatcher = ioDispatcher,
        decryptPdfUseCase = decryptPdfUseCase,
        passwordVaultUseCase = passwordVaultUseCase,
        exportPlainTextUseCase = exportPlainTextUseCase,
        autoUnlockUseCase = autoUnlockUseCase,
        batchProcessUseCase = batchProcessUseCase,
        checkAppUpdateUseCase = checkAppUpdateUseCase,
        pdfRepository = pdfRepository,
        reversePdfPagesUseCase = com.max97k.pddf.domain.usecase.ReversePdfPagesUseCase(pdfRepository, ioDispatcher),
        stampPageNumbersUseCase = stampPageNumbersUseCase,
        extractAttachmentsUseCase = extractAttachmentsUseCase,
        exportMetadataReportUseCase = com.max97k.pddf.domain.usecase.ExportMetadataReportUseCase(ioDispatcher)
    )
}

class FakeAppUpdateRepository(
    initialStatus: com.max97k.pddf.domain.model.AppUpdateStatus = com.max97k.pddf.domain.model.AppUpdateStatus.Idle
) : com.max97k.pddf.domain.repository.AppUpdateRepository {
    private val _status = kotlinx.coroutines.flow.MutableStateFlow(initialStatus)
    override val updateStatus: kotlinx.coroutines.flow.StateFlow<com.max97k.pddf.domain.model.AppUpdateStatus> = _status

    var checkForUpdateCalled = false
    var lastCheckUserInitiated: Boolean? = null
    var completeUpdateCalled = false
    var startFlexibleUpdateCalled = false

    override suspend fun checkForUpdate(userInitiated: Boolean) {
        checkForUpdateCalled = true
        lastCheckUserInitiated = userInitiated
        if (userInitiated) {
            _status.value = com.max97k.pddf.domain.model.AppUpdateStatus.UpToDate
        }
    }

    override suspend fun completeUpdate() {
        completeUpdateCalled = true
        _status.value = com.max97k.pddf.domain.model.AppUpdateStatus.Idle
    }

    override fun resetStatus() {
        _status.value = com.max97k.pddf.domain.model.AppUpdateStatus.Idle
    }

    override fun startFlexibleUpdate(launcher: Any): Boolean {
        startFlexibleUpdateCalled = true
        return true
    }

    fun setStatus(status: com.max97k.pddf.domain.model.AppUpdateStatus) {
        _status.value = status
    }
}
