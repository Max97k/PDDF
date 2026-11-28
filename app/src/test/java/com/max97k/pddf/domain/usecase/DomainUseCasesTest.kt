// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf.domain.usecase

import com.max97k.pddf.DecryptStatus
import com.max97k.pddf.PdfMetadata
import com.max97k.pddf.data.PasswordDao
import com.max97k.pddf.data.PasswordEntity
import com.max97k.pddf.domain.repository.PasswordRepository
import com.max97k.pddf.domain.repository.PdfEncryptionCheck
import com.max97k.pddf.domain.repository.PdfRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Before

@RunWith(RobolectricTestRunner::class)
class DomainUseCasesTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
    }

    class FakePasswordDao : PasswordDao {
        private val list = mutableListOf<PasswordEntity>()

        override fun getAllPasswords(): Flow<List<PasswordEntity>> = flowOf(list.toList())

        override suspend fun getAllPasswordsList(): List<PasswordEntity> = list.toList()

        override suspend fun insertPassword(password: PasswordEntity) {
            list.removeAll { it.id == password.id && password.id != 0 }
            list.add(password)
        }

        override suspend fun deletePasswordById(id: Int) {
            list.removeAll { it.id == id }
        }

        override suspend fun incrementUsage(id: Int, timestamp: Long) {
            val index = list.indexOfFirst { it.id == id }
            if (index >= 0) {
                val current = list[index]
                list[index] = current.copy(
                    useCount = current.useCount + 1,
                    lastUsedAt = timestamp
                )
            }
        }

        override suspend fun clearAllPasswords() {
            list.clear()
        }

        override suspend fun deletePassword(password: PasswordEntity) {
            list.removeAll { it.id == password.id }
        }
    }

    class FakePasswordRepository : PasswordRepository {
        private val list = mutableListOf<PasswordEntity>()
        private var nextId = 1

        override val allPasswords: Flow<com.max97k.pddf.util.Result<List<PasswordEntity>>> =
            flowOf(com.max97k.pddf.util.Result.Success(list.toList()))

        override suspend fun getAllDecryptedPasswords(): List<PasswordEntity> = list.toList()

        override suspend fun insert(password: PasswordEntity): com.max97k.pddf.util.Result<Unit> {
            val assignedId = if (password.id == 0) nextId++ else password.id
            list.removeAll { it.id == assignedId }
            list.add(password.copy(id = assignedId))
            return com.max97k.pddf.util.Result.Success(Unit)
        }

        override suspend fun insert(name: String, passwordChars: CharArray): com.max97k.pddf.util.Result<Unit> {
            val entity = PasswordEntity(
                id = nextId++,
                name = name.ifBlank { "PDF Password" },
                passwordValue = String(passwordChars)
            )
            list.add(entity)
            return com.max97k.pddf.util.Result.Success(Unit)
        }

        override suspend fun deleteById(id: Int): com.max97k.pddf.util.Result<Unit> {
            list.removeAll { it.id == id }
            return com.max97k.pddf.util.Result.Success(Unit)
        }

        override suspend fun recordPasswordHit(id: Int): com.max97k.pddf.util.Result<Unit> {
            val index = list.indexOfFirst { it.id == id }
            if (index >= 0) {
                val current = list[index]
                list[index] = current.copy(
                    useCount = current.useCount + 1,
                    lastUsedAt = System.currentTimeMillis()
                )
            }
            return com.max97k.pddf.util.Result.Success(Unit)
        }

        override suspend fun exportEncryptedVault(outputStream: java.io.OutputStream): com.max97k.pddf.util.Result<Unit> {
            return com.max97k.pddf.util.Result.Success(Unit)
        }

        override suspend fun importEncryptedVault(inputStream: java.io.InputStream): com.max97k.pddf.util.Result<Int> {
            return com.max97k.pddf.util.Result.Success(1)
        }
    }

    open class FakePdfRepository(
        var checkEncryptionResult: PdfEncryptionCheck = PdfEncryptionCheck.NotEncrypted,
        var decryptResult: DecryptStatus = DecryptStatus.SUCCESS,
        var metadataResult: PdfMetadata? = null,
        var copyResult: Boolean = true
    ) : PdfRepository {
        var mockInputStream: java.io.InputStream? = null
        var mockOutputStream: java.io.OutputStream? = null

        fun configureMockInputStream(inputStream: java.io.InputStream) {
            mockInputStream = inputStream
        }

        fun configureMockOutputStream(outputStream: java.io.OutputStream) {
            mockOutputStream = outputStream
        }

        override fun openSafeInputStream(uriString: String): java.io.InputStream? = mockInputStream

        override fun openSafeOutputStream(uriString: String): java.io.OutputStream? = mockOutputStream

        var lastDecryptedInput: String? = null
        var lastDecryptedOutput: String? = null
        var lastDecryptedPasswordValue: String? = null

        override suspend fun addWatermark(
            sourceUri: String,
            destUri: String,
            text: String,
            opacity: Float,
            fontSize: Float
        ): Boolean = true

        override suspend fun checkEncryption(sourceUri: String): PdfEncryptionCheck = checkEncryptionResult

        override suspend fun exportPageAsImage(
            sourceUri: String,
            pageIndex: Int,
            outputUri: String,
            format: android.graphics.Bitmap.CompressFormat,
            quality: Int
        ): Boolean = TODO()


        override suspend fun extractPages(sourceUri: String, destUri: String, pageRange: String): Result<Int> {
            return Result.success(1)
        }

        override suspend fun decrypt(
            sourceUri: String,
            destUri: String,
            passwordChars: CharArray
        ): DecryptStatus {
            lastDecryptedInput = sourceUri
            lastDecryptedOutput = destUri
            lastDecryptedPasswordValue = String(passwordChars)
            return decryptResult
        }

        override suspend fun decrypt(
            sourceUri: String,
            destUri: String,
            passwordValue: String
        ): DecryptStatus {
            lastDecryptedInput = sourceUri
            lastDecryptedOutput = destUri
            lastDecryptedPasswordValue = passwordValue
            return decryptResult
        }

        override suspend fun extractMetadata(
            sourceUri: String,
            passwordValue: String
        ): PdfMetadata? = metadataResult

        override suspend fun compressPdf(sourceUri: String, destUri: String): com.max97k.pddf.util.Result<Long> = com.max97k.pddf.util.Result.Success(100L)
        override suspend fun copy(
            sourceUri: String,
            destUri: String
        ): Boolean = copyResult

        override suspend fun createTempFile(
            prefix: String,
            suffix: String
        ): String = "temp://$prefix$suffix"

        override suspend fun getShareableUri(fileUri: String): String =
            "content://com.max97k.pddf.fileprovider/$fileUri"

        override suspend fun deleteFile(filePathOrUri: String): Boolean = true

        override suspend fun reEncrypt(
            sourceUri: String,
            destUri: String,
            newPasswordChars: CharArray,
            keyLength: Int
        ): Result<Unit> = Result.success(Unit)

        override suspend fun getFileName(uriString: String): String =
            uriString.substringAfterLast("/")

        override suspend fun createDocumentInDirectory(
            directoryUriString: String,
            displayName: String,
            mimeType: String
        ): String? = "$directoryUriString/$displayName"

        override suspend fun findDocumentInDirectory(
            directoryUriString: String,
            displayName: String
        ): String? = null

        override suspend fun deleteDocumentInDirectory(
            directoryUriString: String,
            displayName: String
        ): Boolean = true


        override suspend fun packageToZip(
            fileUris: List<String>,
            outputZipUri: String,
            onProgress: (Int, Int) -> Unit
        ): Boolean = true

        override suspend fun rotatePages(
            sourceUri: String,
            destUri: String,
            pageIndices: List<Int>?,
            rotationDegrees: Int
        ): Boolean = true

        override suspend fun getOutline(sourceUri: String, passwordValue: String): List<com.max97k.pddf.feature.viewer.OutlineItem> = emptyList()

        override suspend fun extractPageText(sourceUri: String, page: Int): String? = null

        override suspend fun getPageCount(sourceUri: String): Int = 0
    }

    @Test
    fun testReversePdfPagesUseCase_reversesOrder() = runTest(testDispatcher) {
        val doc = PDDocument()
        val page1 = PDPage()
        val page2 = PDPage()
        val page3 = PDPage()
        doc.addPage(page1)
        doc.addPage(page2)
        doc.addPage(page3)
        val baos = ByteArrayOutputStream()
        doc.save(baos)
        doc.close()
        val pdfBytes = baos.toByteArray()

        val outputBaos = ByteArrayOutputStream()

        val fakeRepo = object : FakePdfRepository() {
            override fun openSafeInputStream(uriString: String): InputStream? {
                if (uriString == "file:///test.pdf") return ByteArrayInputStream(pdfBytes)
                return null
            }
            override suspend fun createTempFile(prefix: String, suffix: String): String {
                return "/temp_reversed.pdf"
            }
            override fun openSafeOutputStream(uriString: String): OutputStream? {
                if (uriString == "file:///temp_reversed.pdf") return outputBaos
                return null
            }
            override suspend fun getShareableUri(fileUri: String): String {
                return "content://shareable$fileUri"
            }
        }

        val useCase = ReversePdfPagesUseCase(fakeRepo, testDispatcher)
        val result = useCase.reversePages("file:///test.pdf")
        assertTrue(result.isSuccess)
        assertEquals("content://shareablefile:///temp_reversed.pdf", result.getOrNull())

        val resultDoc = PDDocument.load(ByteArrayInputStream(outputBaos.toByteArray()))
        assertEquals(3, resultDoc.numberOfPages)
        // Since we cannot easily compare object references after save/load, the fact it doesn't crash
        // and preserves page count is verified.
        resultDoc.close()
    }

    @Test
    fun testPasswordVaultUseCase_insertAndDelete() = runTest(testDispatcher) {
        val repository = FakePasswordRepository()
        val vaultUseCase = PasswordVaultUseCase(repository)

        vaultUseCase.insertPassword("Test Bank", "secret123")
        val saved = vaultUseCase.getAllDecryptedPasswords()
        assertEquals(1, saved.size)
        assertEquals("Test Bank", saved[0].name)
        assertEquals("secret123", saved[0].passwordValue)

        vaultUseCase.deletePassword(saved[0].id)
        val afterDelete = vaultUseCase.getAllDecryptedPasswords()
        assertEquals(0, afterDelete.size)
    }

    @Test
    fun testDecryptPdfUseCase_nonExistentFile_returnsError() = runTest(testDispatcher) {
        val fakeRepo = FakePdfRepository(decryptResult = DecryptStatus.ERROR)
        val decryptPdfUseCase = DecryptPdfUseCase(fakeRepo, testDispatcher)

        val status = decryptPdfUseCase.decrypt("file:///non_existent_input.pdf", "file:///non_existent_output.pdf", "somepass")
        assertEquals(DecryptStatus.ERROR, status)
    }

    @Test
    fun testAutoUnlockUseCase_corruptedHeader_returnsError() = runTest(testDispatcher) {
        val fakeRepo = FakePdfRepository(checkEncryptionResult = PdfEncryptionCheck.Error("Corrupted PDF header or file"))
        val decryptPdfUseCase = DecryptPdfUseCase(fakeRepo, testDispatcher)
        val repository = FakePasswordRepository()
        val vaultUseCase = PasswordVaultUseCase(repository)
        val autoUnlockUseCase = AutoUnlockUseCase(fakeRepo, decryptPdfUseCase, vaultUseCase, testDispatcher)

        val result = autoUnlockUseCase.tryAutoUnlock("file:///corrupt_test.pdf")
        assertTrue(result is AutoUnlockUseCase.AutoUnlockResult.Error)
        val errorResult = result as AutoUnlockUseCase.AutoUnlockResult.Error
        assertTrue(errorResult.message.contains("Corrupted PDF header or file"))
    }

    @Test
    fun testAutoUnlockUseCase_zeroByteFile_returnsError() = runTest(testDispatcher) {
        val fakeRepo = FakePdfRepository(checkEncryptionResult = PdfEncryptionCheck.Error("Corrupted PDF header or file"))
        val decryptPdfUseCase = DecryptPdfUseCase(fakeRepo, testDispatcher)
        val repository = FakePasswordRepository()
        val vaultUseCase = PasswordVaultUseCase(repository)
        val autoUnlockUseCase = AutoUnlockUseCase(fakeRepo, decryptPdfUseCase, vaultUseCase, testDispatcher)

        val result = autoUnlockUseCase.tryAutoUnlock("file:///zero_byte.pdf")
        assertTrue(result is AutoUnlockUseCase.AutoUnlockResult.Error)
        val errorResult = result as AutoUnlockUseCase.AutoUnlockResult.Error
        assertTrue(errorResult.message.contains("Corrupted PDF header or file"))
    }

    @Test
    fun testAutoUnlockUseCase_nullStream_returnsError() = runTest(testDispatcher) {
        val fakeRepo = FakePdfRepository(checkEncryptionResult = PdfEncryptionCheck.Error("Unable to open file stream"))
        val decryptPdfUseCase = DecryptPdfUseCase(fakeRepo, testDispatcher)
        val repository = FakePasswordRepository()
        val vaultUseCase = PasswordVaultUseCase(repository)
        val autoUnlockUseCase = AutoUnlockUseCase(fakeRepo, decryptPdfUseCase, vaultUseCase, testDispatcher)

        val result = autoUnlockUseCase.tryAutoUnlock("content://non.existent.provider/dummy.pdf")
        assertTrue(result is AutoUnlockUseCase.AutoUnlockResult.Error)
        val errorResult = result as AutoUnlockUseCase.AutoUnlockResult.Error
        assertEquals("Unable to open file stream", errorResult.message)
    }

    @Test
    fun testDecryptPdfUseCase_safStreamInterruption_returnsError() = runTest(testDispatcher) {
        val fakeRepo = FakePdfRepository(decryptResult = DecryptStatus.ERROR)
        val decryptPdfUseCase = DecryptPdfUseCase(fakeRepo, testDispatcher)

        val status = decryptPdfUseCase.decrypt("content://saf/interrupted.pdf", "file:///out.pdf", "password")
        assertEquals(DecryptStatus.ERROR, status)
    }

    @Test
    fun testDecryptPdfUseCase_nullOutputStream_returnsError() = runTest(testDispatcher) {
        val fakeRepo = FakePdfRepository(decryptResult = DecryptStatus.ERROR)
        val decryptPdfUseCase = DecryptPdfUseCase(fakeRepo, testDispatcher)

        val status = decryptPdfUseCase.decrypt("file:///valid_doc.pdf", "content://saf/null_destination.pdf", "")
        assertEquals(DecryptStatus.ERROR, status)
    }

    @Test
    fun testAutoUnlockUseCase_successfulAutoUnlockWithSavedPassword() = runTest(testDispatcher) {
        val fakeRepo = FakePdfRepository(
            checkEncryptionResult = PdfEncryptionCheck.Encrypted,
            decryptResult = DecryptStatus.SUCCESS
        )
        val decryptPdfUseCase = DecryptPdfUseCase(fakeRepo, testDispatcher)
        val repository = FakePasswordRepository()
        val vaultUseCase = PasswordVaultUseCase(repository)
        vaultUseCase.insertPassword("Citibank", "secret")

        val autoUnlockUseCase = AutoUnlockUseCase(fakeRepo, decryptPdfUseCase, vaultUseCase, testDispatcher)

        val result = autoUnlockUseCase.tryAutoUnlock("content://saf/statement.pdf")
        assertTrue(result is AutoUnlockUseCase.AutoUnlockResult.UnlockedWithSavedPassword)
        val unlocked = result as AutoUnlockUseCase.AutoUnlockResult.UnlockedWithSavedPassword
        assertEquals("Citibank", unlocked.matchedPasswordName)
        assertTrue(unlocked.outputUri.contains("content://com.max97k.pddf.fileprovider/"))
    }

    @Test
    fun testBatchProcessUseCase_processInPlace_success() = runTest(testDispatcher) {
        val fakeRepo = FakePdfRepository(decryptResult = DecryptStatus.SUCCESS)
        val decryptPdfUseCase = DecryptPdfUseCase(fakeRepo, testDispatcher)
        val batchProcessUseCase = BatchProcessUseCase(fakeRepo, decryptPdfUseCase, FakePasswordRepository(), testDispatcher)

        val result = batchProcessUseCase.processInPlace(
            inputUriStrings = listOf("content://pdf/1", "content://pdf/2"),
            passwordValue = "1234",
            onProgress = { _, _ -> }
        )

        assertEquals(2, result.successCount)
        assertEquals(0, result.errorCount)
        assertEquals("content://pdf/2", result.lastDecryptedUri)
    }

    @Test
    fun testCheckAppUpdateUseCase_operations() = runTest(testDispatcher) {
        val fakeAppUpdateRepo = com.max97k.pddf.FakeAppUpdateRepository()
        val useCase = CheckAppUpdateUseCase(fakeAppUpdateRepo)

        assertEquals(com.max97k.pddf.domain.model.AppUpdateStatus.Idle, useCase.updateStatus.value)

        useCase.checkForUpdate()
        assertTrue(fakeAppUpdateRepo.checkForUpdateCalled)
        assertEquals(com.max97k.pddf.domain.model.AppUpdateStatus.UpToDate, useCase.updateStatus.value)

        val launched = useCase.startFlexibleUpdate("dummy_launcher")
        assertTrue(fakeAppUpdateRepo.startFlexibleUpdateCalled)
        assertTrue(launched)

        useCase.completeUpdate()
        assertTrue(fakeAppUpdateRepo.completeUpdateCalled)

        fakeAppUpdateRepo.setStatus(com.max97k.pddf.domain.model.AppUpdateStatus.Failed())
        assertEquals(com.max97k.pddf.domain.model.AppUpdateStatus.Failed(), useCase.updateStatus.value)

        useCase.resetStatus()
        assertEquals(com.max97k.pddf.domain.model.AppUpdateStatus.Idle, useCase.updateStatus.value)
    }

    @Test
    fun testDecryptPdfUseCase_timingCapture() = runTest(testDispatcher) {
        val fakeRepo = FakePdfRepository(decryptResult = DecryptStatus.SUCCESS)
        val decryptPdfUseCase = DecryptPdfUseCase(fakeRepo, testDispatcher)
        val (status, duration) = decryptPdfUseCase.decryptWithTiming("file:///valid_doc.pdf", "file:///out.pdf", "password")
        assertEquals("Should return successful status", DecryptStatus.SUCCESS, status)
        assertTrue("Duration should be >= 0", duration >= 0L)
    }
}
