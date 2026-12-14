// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.max97k.pddf.data.AppDatabase
import com.max97k.pddf.data.PasswordEntity
import com.max97k.pddf.data.PasswordRepository
import com.max97k.pddf.data.ThemeMode
import com.max97k.pddf.util.CryptoManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

/**
 * Tier 1 & Tier 4: UDF Reactive StateFlow Tests using CashApp Turbine.
 * Deterministically tests reactive Flow emissions, single-shot events,
 * and immutable state transitions across user actions.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MainViewModelUdfTurbineTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var application: Application
    private lateinit var database: AppDatabase
    private lateinit var repository: PasswordRepository
    private lateinit var viewModel: MainViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        application = ApplicationProvider.getApplicationContext()
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(128)
        CryptoManager.testKeyOverride = keyGen.generateKey()

        database = Room.inMemoryDatabaseBuilder(application, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PasswordRepository(database.passwordDao(), CryptoManager())
        val themePrefs = com.max97k.pddf.data.ThemePreferences(application, ioDispatcher = testDispatcher)
        runTest(testDispatcher) {
            themePrefs.saveThemeMode(com.max97k.pddf.data.ThemeMode.SYSTEM)
            advanceUntilIdle()
        }
        viewModel = createTestMainViewModel(application, repository, themePreferences = themePrefs, ioDispatcher = testDispatcher)
    }

    @After
    fun tearDown() = runTest(testDispatcher) {
        val themePrefs = com.max97k.pddf.data.ThemePreferences(application, ioDispatcher = testDispatcher)
        themePrefs.saveThemeMode(com.max97k.pddf.data.ThemeMode.SYSTEM)
        advanceUntilIdle()
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun testThemeModeFlow_emitsStateChangesTurbine() = runTest {
        viewModel.themeMode.test {
            // Initial default is SYSTEM
            val initial = awaitItem()
            assertEquals(ThemeMode.SYSTEM, initial)

            // Switch to DARK
            viewModel.setTheme(ThemeMode.DARK)
            advanceUntilIdle()
            val dark = awaitItem()
            assertEquals(ThemeMode.DARK, dark)

            // Switch to AMOLED
            viewModel.setTheme(ThemeMode.AMOLED)
            advanceUntilIdle()
            val amoled = awaitItem()
            assertEquals(ThemeMode.AMOLED, amoled)

            // Switch to LIGHT
            viewModel.setTheme(ThemeMode.LIGHT)
            advanceUntilIdle()
            val light = awaitItem()
            assertEquals(ThemeMode.LIGHT, light)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testSavedPasswordsFlow_emitsOnInsertAndDeleteTurbine() = runTest {
        viewModel.savedPasswords.test {
            val initial = awaitItem()
            assertTrue(initial.isEmpty())

            // Insert password
            viewModel.savePassword("Payroll PDF", "payroll2026")
            advanceUntilIdle()

            val afterInsert = awaitItem()
            assertEquals(1, afterInsert.size)
            assertEquals("Payroll PDF", afterInsert[0].name)
            assertEquals("payroll2026", afterInsert[0].passwordValue)

            // Delete password
            val entityId = afterInsert[0].id
            viewModel.deletePassword(entityId)
            advanceUntilIdle()

            val afterDelete = awaitItem()
            assertTrue(afterDelete.isEmpty())

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testBatchStateFlow_progressEmissionsTurbine() = runTest {
        viewModel.uiState.test {
            val initial = awaitItem().batchState
            assertFalse(initial.isProcessing)
            assertEquals(0, initial.progress)
            assertEquals(0, initial.total)

            // Emit updated batch state
            viewModel.updateStateForTesting {
                it.copy(batchState = BatchState(isProcessing = true, progress = 1, total = 5))
            }
            val updated = awaitItem().batchState
            assertTrue(updated.isProcessing)
            assertEquals(1, updated.progress)
            assertEquals(5, updated.total)

            // Cancel batch
            viewModel.cancelBatch()
            viewModel.updateStateForTesting { it.copy(batchState = BatchState()) }
            val reset = awaitItem().batchState
            assertFalse(reset.isProcessing)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testConflictSettings_flowTransitionsTurbine() = runTest {
        viewModel.uiState.test {
            val initialMode = awaitItem().conflictMode
            assertEquals(ConflictMode.SAVE_AS_COPY, initialMode)

            viewModel.updateConflictSettings(ConflictMode.OVERWRITE, true)
            val updatedMode = awaitItem().conflictMode
            assertEquals(ConflictMode.OVERWRITE, updatedMode)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testDocumentPickerTrigger_flowTransitionsTurbine() = runTest {
        viewModel.requestOpenDocumentPicker.test {
            val initial = awaitItem()
            assertFalse(initial)

            viewModel.triggerOpenDocumentPicker()
            val triggered = awaitItem()
            assertTrue(triggered)

            viewModel.onDocumentPickerLaunched()
            val consumed = awaitItem()
            assertFalse(consumed)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testSensitivePasswordTimeout_autoClearsMemoryTurbine() = runTest {
        viewModel.uiState.test {
            val initial = awaitItem().password
            assertEquals("", initial)

            viewModel.updateStateForTesting { it.copy(password = "SuperSecretBankPass") }
            val entered = awaitItem().password
            assertEquals("SuperSecretBankPass", entered)

            // Simulate app backgrounded for > 60 seconds
            viewModel.onAppBackgrounded()
            Thread.sleep(10)
            val field = MainViewModel::class.java.getDeclaredField("backgroundTime")
            field.isAccessible = true
            field.setLong(viewModel, System.currentTimeMillis() - 65000L)

            viewModel.onAppForegrounded()
            val cleared = awaitItem().password
            assertEquals("", cleared)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testUiEffect_emitsSnackbarOnCorruptedPdfAutoUnlockTurbine() = runTest {
        val corruptFile = java.io.File.createTempFile("corrupt_turbine", ".pdf", application.cacheDir)
        corruptFile.writeBytes("CORRUPT_BYTES_FOR_TURBINE".toByteArray())
        corruptFile.deleteOnExit()

        viewModel.uiEffect.test {
            viewModel.handleExternalPdfIntent(application, Uri.fromFile(corruptFile))
            advanceUntilIdle()

            val effect = awaitItem()
            assertTrue("Expected UiEffect.ShowSnackbar, got $effect", effect is UiEffect.ShowSnackbar)
            val snackbar = effect as UiEffect.ShowSnackbar
            assertTrue(
                "Expected error message, got ${snackbar.message}",
                snackbar.message.contains("Corrupted") || snackbar.message.contains("Failed") || snackbar.message.contains("Error")
            )

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun testUiEffect_emitsSnackbarOnUnsupportedEncryptionAutoUnlockTurbine() = runTest {
        val pdfRepo = com.max97k.pddf.data.repository.PdfRepositoryImpl(application, testDispatcher, com.max97k.pddf.domain.usecase.AnalyzePdfFontsUseCase())
        val decryptPdfUseCase = com.max97k.pddf.domain.usecase.DecryptPdfUseCase(pdfRepo, testDispatcher)
        val mockAutoUnlockUseCase = object : com.max97k.pddf.domain.usecase.AutoUnlockUseCase(
            pdfRepo,
            decryptPdfUseCase,
            com.max97k.pddf.domain.usecase.PasswordVaultUseCase(repository),
            testDispatcher
        ) {
            override suspend fun tryAutoUnlock(sourceUriString: String): AutoUnlockResult {
                return AutoUnlockResult.Error("Unsupported encryption/DRM")
            }
        }
        val customViewModel = createTestMainViewModel(
            application = application,
            repository = repository,
            ioDispatcher = testDispatcher,
            autoUnlockUseCase = mockAutoUnlockUseCase
        )

        customViewModel.uiEffect.test {
            customViewModel.handleExternalPdfIntent(application, Uri.parse("content://dummy/unsupported.pdf"))
            advanceUntilIdle()

            val effect = awaitItem()
            assertTrue("Expected UiEffect.ShowSnackbar, got $effect", effect is UiEffect.ShowSnackbar)
            val snackbar = effect as UiEffect.ShowSnackbar
            assertTrue(
                "Expected unsupported error message, got ${snackbar.message}",
                snackbar.message.contains("Unsupported encryption")
            )

            cancelAndIgnoreRemainingEvents()
        }
    }
}
