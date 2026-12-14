// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.max97k.pddf.data.PasswordDao
import com.max97k.pddf.data.PasswordEntity
import com.max97k.pddf.data.PasswordRepository
import com.max97k.pddf.data.repository.PdfRepositoryImpl
import com.max97k.pddf.domain.repository.PdfEncryptionCheck
import com.max97k.pddf.domain.repository.PdfRepository
import com.max97k.pddf.domain.usecase.BatchProcessUseCase
import com.max97k.pddf.domain.usecase.DecryptPdfUseCase
import com.max97k.pddf.domain.usecase.ExportMetadataReportUseCase
import com.max97k.pddf.domain.usecase.ReversePdfPagesUseCase
import com.max97k.pddf.domain.usecase.StampPageNumbersUseCase
import com.max97k.pddf.util.CryptoManager
import com.max97k.pddf.util.PageRangeParser
import com.max97k.pddf.util.PasswordStrengthEvaluator
import com.max97k.pddf.util.Result
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipFile
import javax.crypto.KeyGenerator
import kotlin.random.Random

/**
 * Property-based tests for implicit system invariants and regressions for every
 * discovered counterexample.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ImplicitInvariantPropertyTest {

    private lateinit var application: Application
    private lateinit var pdfRepository: PdfRepositoryImpl
    private val rng = Random(0x494E5641L)

    @Before
    fun setup() {
        application = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(application)
        pdfRepository = PdfRepositoryImpl(application, Dispatchers.IO)
        val keyGen = KeyGenerator.getInstance("AES").apply { init(256) }
        CryptoManager.testKeyOverride = keyGen.generateKey()
    }

    // 1. PageRangeParser: sorted, distinct, bounded in 1..totalPages, canonical round-trip
    @Test
    fun prop_pageRangeParser_sortedDistinctBoundedAndCanonicalRoundTrip() {
        repeat(200) {
            val totalPages = rng.nextInt(1, 100)
            val segments = rng.nextInt(0, 6)
            val expr = (0 until segments).joinToString(",") {
                when (rng.nextInt(4)) {
                    0 -> rng.nextInt(1, totalPages + 1).toString()
                    1 -> {
                        val a = rng.nextInt(1, totalPages + 1)
                        val b = rng.nextInt(a, totalPages + 1)
                        "$a-$b"
                    }
                    2 -> rng.nextInt(-5, totalPages + 15).toString()
                    else -> listOf("abc", "5-2", "1-2-3", "", "0").random(rng)
                }
            }

            val parsed = PageRangeParser.parse(expr, totalPages)
            assertEquals(parsed.distinct().sorted(), parsed)
            assertTrue(parsed.all { it in 1..totalPages })

            if (parsed.isNotEmpty()) {
                val canonical = parsed.joinToString(",")
                assertEquals(parsed, PageRangeParser.parse(canonical, totalPages))
            }
        }
    }

    // 2. PasswordStrengthEvaluator: total, empty -> NONE, common -> WEAK, monotonic on adding classes
    @Test
    fun prop_passwordStrengthEvaluator_totalAndMonotonic() {
        assertEquals(PasswordStrengthEvaluator.Strength.NONE, PasswordStrengthEvaluator.evaluate(""))
        for (weak in listOf("123456", "PASSWORD", "Admin", "0000")) {
            assertEquals(PasswordStrengthEvaluator.Strength.WEAK, PasswordStrengthEvaluator.evaluate(weak))
        }
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789!@#"
        repeat(200) {
            val base = buildString { repeat(rng.nextInt(1, 20)) { append(chars[rng.nextInt(chars.length)]) } }
            val s1 = PasswordStrengthEvaluator.evaluate(base)
            if (s1 != PasswordStrengthEvaluator.Strength.NONE) {
                val strengthened = base + "Az9!"
                val s2 = PasswordStrengthEvaluator.evaluate(strengthened)
                assertTrue("Adding entropy shrank strength: $base ($s1) -> $strengthened ($s2)", s2.ordinal >= s1.ordinal)
            }
        }
    }

    // 3. Counterexample Fix: sanitizePdf MUST inspect COSObject.`object` and reject Zip Bombs
    @Test
    fun counterexample_sanitizePdf_rejectsZipBombCosStream() {
        val bombBytes = ByteArrayOutputStream().use { out ->
            PDDocument().use { doc ->
                doc.addPage(PDPage())
                val bombStream = COSStream().apply {
                    setItem(COSName.FILTER, COSName.FLATE_DECODE)
                    setLong(COSName.DL, 200L * 1024L * 1024L)
                    createRawOutputStream().use { it.write(byteArrayOf(0x78, 0x9C.toByte(), 0x03, 0x00, 0x00, 0x00, 0x00, 0x01)) }
                }
                doc.documentCatalog.cosObject.setItem(COSName.getPDFName("TestBomb"), bombStream)
                doc.save(out)
            }
            out.toByteArray()
        }

        PDDocument.load(ByteArrayInputStream(bombBytes)).use { loadedBomb ->
            assertThrows(IOException::class.java) {
                pdfRepository.sanitizePdf(loadedBomb)
            }
        }

        val safeBytes = ByteArrayOutputStream().use { out ->
            PDDocument().use { safeDoc ->
                safeDoc.addPage(PDPage())
                val safeStream = COSStream().apply {
                    setItem(COSName.FILTER, COSName.FLATE_DECODE)
                    setLong(COSName.DL, 100L)
                    createRawOutputStream().use { it.write(ByteArray(50)) }
                }
                safeDoc.documentCatalog.cosObject.setItem(COSName.getPDFName("SafeStream"), safeStream)
                safeDoc.save(out)
            }
            out.toByteArray()
        }

        PDDocument.load(ByteArrayInputStream(safeBytes)).use { loadedSafe ->
            pdfRepository.sanitizePdf(loadedSafe)
        }
    }

    // 4. Counterexample Fix: packageToZip deduplicates colliding filenames without ZipException
    @Test
    fun prop_packageToZip_handlesCollidingFilenamesWithoutZipException() = runBlocking {
        val dirA = File(application.cacheDir, "zip_a").apply { mkdirs() }
        val dirB = File(application.cacheDir, "zip_b").apply { mkdirs() }
        val dirC = File(application.cacheDir, "zip_c").apply { mkdirs() }
        val zipFile = File.createTempFile("prop_zip_", ".zip", application.cacheDir)
        try {
            val f1 = File(dirA, "report.pdf").apply { writeText("content-1") }
            val f2 = File(dirB, "report.pdf").apply { writeText("content-2") }
            val f3 = File(dirC, "report.pdf").apply { writeText("content-3") }

            val ok = pdfRepository.packageToZip(
                listOf(Uri.fromFile(f1).toString(), Uri.fromFile(f2).toString(), Uri.fromFile(f3).toString()),
                Uri.fromFile(zipFile).toString()
            ) { _, _ -> }

            assertTrue(ok)
            ZipFile(zipFile).use { zf ->
                val entries = zf.entries().toList()
                assertEquals(3, entries.size)
                assertEquals(3, entries.map { it.name.lowercase() }.distinct().size)
            }
        } finally {
            dirA.deleteRecursively()
            dirB.deleteRecursively()
            dirC.deleteRecursively()
            zipFile.delete()
        }
    }

    // 5. Counterexample Fix: In-place (source == dest) & non-WinAnsi glyphs never corrupt or crash
    @Test
    fun counterexample_inPlaceTransformations_neverTruncateSourceOnInvalidInputOrNonAscii() = runBlocking {
        val pdfFile = File.createTempFile("prop_inplace_", ".pdf", application.cacheDir)
        try {
            PDDocument().use { doc ->
                doc.addPage(PDPage())
                doc.addPage(PDPage())
                doc.save(pdfFile)
            }
            val originalBytes = pdfFile.readBytes()
            val uriStr = Uri.fromFile(pdfFile).toString()

            // Invalid page range in-place must fail WITHOUT truncating source
            val badExtract = pdfRepository.extractPages(uriStr, uriStr, "99-100")
            assertTrue(badExtract.isFailure)
            assertTrue("Source file was corrupted by failed in-place extractPages!", originalBytes.contentEquals(pdfFile.readBytes()))

            // In-place watermark with non-ASCII text must succeed and leave a valid 2-page PDF
            assertTrue(pdfRepository.addWatermark(uriStr, uriStr, "CONFIDENTIAL 機密 🔒"))
            PDDocument.load(pdfFile).use { assertEquals(2, it.numberOfPages) }

            // In-place stamp with non-WinAnsi format must succeed and leave a valid 2-page PDF
            val stampUseCase = StampPageNumbersUseCase(pdfRepository, Dispatchers.IO)
            assertTrue(stampUseCase.stamp(uriStr, uriStr, "第 %d / %d 頁", "bottom-center", 12f, 20f))
            PDDocument.load(pdfFile).use { assertEquals(2, it.numberOfPages) }
        } finally {
            pdfFile.delete()
        }
    }

    // 6. BatchProcessUseCase Conservation Law & Copy-Failure Accounting
    @Test
    fun prop_batchProcess_conservationLawAndCopyFailureAccounting() = runBlocking {
        val statuses = DecryptStatus.entries.toList()
        repeat(60) {
            val count = rng.nextInt(1, 15)
            val uris = List(count) { "content://batch/$it.pdf" }
            val outcomeByUri = uris.associateWith { statuses[rng.nextInt(statuses.size)] }
            val copyFailsFor = uris.filter { rng.nextDouble() < 0.25 }.toSet()

            val fakeRepo = object : PdfRepository {
                override suspend fun checkEncryption(sourceUri: String) = PdfEncryptionCheck.Encrypted
                override suspend fun decrypt(sourceUri: String, destUri: String, passwordChars: CharArray) =
                    outcomeByUri[sourceUri] ?: DecryptStatus.ERROR
                override suspend fun decrypt(sourceUri: String, destUri: String, passwordValue: String) =
                    outcomeByUri[sourceUri] ?: DecryptStatus.ERROR
                override suspend fun extractMetadata(sourceUri: String, passwordValue: String) = null
                override suspend fun copy(sourceUri: String, destUri: String): Boolean = destUri !in copyFailsFor
                override suspend fun createTempFile(prefix: String, suffix: String) = "file:///tmp/${prefix}${suffix}"
                override suspend fun getShareableUri(fileUri: String) = fileUri
                override suspend fun deleteFile(filePathOrUri: String) = true
                override suspend fun getFileName(uriString: String) = uriString.substringAfterLast("/")
                override suspend fun createDocumentInDirectory(directoryUriString: String, displayName: String, mimeType: String) =
                    "$directoryUriString/$displayName"
                override suspend fun findDocumentInDirectory(directoryUriString: String, displayName: String): String? = null
                override suspend fun deleteDocumentInDirectory(directoryUriString: String, displayName: String) = true
                override fun openSafeInputStream(uriString: String): InputStream? = null
                override fun openSafeOutputStream(uriString: String): OutputStream? = null
                override suspend fun addWatermark(sourceUri: String, destUri: String, text: String, opacity: Float, fontSize: Float) = true
                override suspend fun extractPages(sourceUri: String, destUri: String, pageRange: String) = kotlin.Result.success(1)
                override suspend fun packageToZip(fileUris: List<String>, outputZipUri: String, onProgress: (Int, Int) -> Unit) = true
                override suspend fun rotatePages(sourceUri: String, destUri: String, pageIndices: List<Int>?, rotationDegrees: Int) = true
            }

            val emptyVault = object : com.max97k.pddf.domain.repository.PasswordRepository {
                override val allPasswords: Flow<Result<List<PasswordEntity>>> = MutableStateFlow(Result.Success(emptyList()))
                override suspend fun getAllDecryptedPasswords() = emptyList<PasswordEntity>()
                override suspend fun insert(password: PasswordEntity) = Result.Success(Unit)
                override suspend fun insert(name: String, passwordChars: CharArray) = Result.Success(Unit)
                override suspend fun deleteById(id: Int) = Result.Success(Unit)
                override suspend fun recordPasswordHit(id: Int) = Result.Success(Unit)
                override suspend fun exportEncryptedVault(outputStream: OutputStream) = Result.Success(Unit)
                override suspend fun importEncryptedVault(inputStream: InputStream) = Result.Success(0)
            }

            val useCase = BatchProcessUseCase(fakeRepo, DecryptPdfUseCase(fakeRepo, Dispatchers.Unconfined), emptyVault, Dispatchers.Unconfined)
            val result = useCase.processInPlace(uris, "pwd") { _, _ -> }

            val accounted = result.successCount + result.notEncryptedCount + result.wrongPasswordCount +
                result.unsupportedCount + result.errorCount + result.cancelledCount
            assertEquals("Conservation law violated", uris.size, accounted)
            assertEquals(
                result.notEncryptedCount + result.wrongPasswordCount + result.unsupportedCount + result.errorCount,
                result.failedFiles.size
            )
            // Verify copy() == false never increments successCount
            val expectedSuccesses = uris.count { outcomeByUri[it] == DecryptStatus.SUCCESS && it !in copyFailsFor }
            assertEquals(expectedSuccesses, result.successCount)
        }
    }

    // 7. Counterexample Fix: PasswordRepository isolates corrupted row & handles malformed vault lines
    @Test
    fun counterexample_passwordRepository_isolatesCorruptedRowAndSafeImport() = runBlocking {
        val rows = MutableStateFlow<List<PasswordEntity>>(emptyList())
        var nextId = 1
        val fakeDao = object : PasswordDao {
            override fun getAllPasswords(): Flow<List<PasswordEntity>> = rows
            override suspend fun getAllPasswordsList(): List<PasswordEntity> = rows.value
            override suspend fun insertPassword(password: PasswordEntity) {
                rows.value = rows.value + password.copy(id = nextId++)
            }
            override suspend fun incrementUsage(id: Int, timestamp: Long) {}
            override suspend fun clearAllPasswords() { rows.value = emptyList() }
            override suspend fun deletePasswordById(id: Int) { rows.value = rows.value.filterNot { it.id == id } }
            override suspend fun deletePassword(password: PasswordEntity) { deletePasswordById(password.id) }
        }

        val crypto = CryptoManager(application)
        val repo = PasswordRepository(fakeDao, crypto, Dispatchers.Unconfined)
        repo.insert("Valid", "goodPass123".toCharArray())
        fakeDao.insertPassword(PasswordEntity(name = "Corrupted", passwordValue = "ENC_invalid_base64_@@@"))

        val decrypted = repo.getAllDecryptedPasswords()
        assertEquals(1, decrypted.size)
        assertEquals("Valid", decrypted.first().name)
        assertEquals("goodPass123", decrypted.first().passwordValue)

        val flowResult = repo.allPasswords.first()
        assertTrue(flowResult is Result.Success)
        assertEquals(1, (flowResult as Result.Success).data.size)

        // Malformed import line without '|' must not crash or inject garbage; plaintext entry gets encrypted
        val payload = crypto.encrypt("malformed_no_pipe\nBank|secret99\n")
        val importRes = repo.importEncryptedVault(ByteArrayInputStream(payload.toByteArray(Charsets.UTF_8)))
        assertTrue(importRes is Result.Success && importRes.data == 1)
        assertTrue("Imported password must be stored encrypted in DAO", rows.value.last().passwordValue.startsWith("ENC_"))
    }

    // 8. ExportMetadataReportUseCase CSV RFC 4180 + formula injection neutralization
    @Test
    fun prop_exportMetadata_csvEscapingAndFormulaNeutralization() {
        val useCase = ExportMetadataReportUseCase(Dispatchers.Unconfined)
        val specials = listOf("=", "+", "-", "@", ",", "\"", "\n", "\r", "a", " ")
        repeat(100) {
            val raw = buildString { repeat(rng.nextInt(1, 10)) { append(specials[rng.nextInt(specials.size)]) } }
            val escaped = useCase.escapeCsv(raw)
            val unwrapped = if (escaped.startsWith("\"") && escaped.endsWith("\"")) {
                escaped.substring(1, escaped.length - 1).replace("\"\"", "\"")
            } else {
                escaped
            }
            assertFalse(
                "Unescaped formula prefix in $escaped",
                unwrapped.isNotEmpty() && unwrapped[0] in charArrayOf('=', '+', '-', '@', '\t', '\r')
            )
            if (unwrapped.contains(',') || unwrapped.contains('\n') || unwrapped.contains('\r') || unwrapped.contains('"')) {
                assertTrue("Special chars must be quoted: $escaped", escaped.startsWith("\"") && escaped.endsWith("\""))
            }
        }
    }

    // 9. ReversePdfPagesUseCase involution: reverse(reverse(doc)) == doc page dimensions
    @Test
    fun prop_reversePdfPages_isInvolution() = runBlocking {
        val reverseUseCase = ReversePdfPagesUseCase(pdfRepository, Dispatchers.IO)
        val srcFile = File.createTempFile("prop_rev_", ".pdf", application.cacheDir)
        try {
            for (pageCount in listOf(1, 2, 5)) {
                val widths = List(pageCount) { 100f + it * 50f }
                PDDocument().use { doc ->
                    widths.forEach { w -> doc.addPage(PDPage(PDRectangle(w, 400f))) }
                    doc.save(srcFile)
                }

                val onceRes = reverseUseCase.reversePages(Uri.fromFile(srcFile).toString())
                assertTrue(onceRes.isSuccess)
                val twiceRes = reverseUseCase.reversePages(onceRes.getOrThrow())
                assertTrue(twiceRes.isSuccess)

                pdfRepository.openSafeInputStream(twiceRes.getOrThrow())!!.use { stream ->
                    PDDocument.load(stream).use { finalDoc ->
                        assertEquals(pageCount, finalDoc.numberOfPages)
                        for (i in 0 until pageCount) {
                            assertEquals(widths[i], finalDoc.getPage(i).mediaBox.width, 0.01f)
                        }
                    }
                }
            }
        } finally {
            srcFile.delete()
        }
    }

    // 10. MainUiState algebraic invariants
    @Test
    fun prop_mainUiState_partitionAndSecurityInvariants() {
        val dummyUri = Uri.parse("content://test/doc.pdf")
        repeat(200) {
            val count = rng.nextInt(0, 5)
            val uris = persistentListOf<Uri>().builder().apply { repeat(count) { add(dummyUri) } }.build()
            val total = rng.nextInt(0, 20)
            val progress = if (total == 0) 0 else rng.nextInt(0, total + 1)
            val state = MainUiState(
                selectedUris = uris,
                password = if (rng.nextBoolean()) "pwd" else "",
                isProcessing = rng.nextBoolean(),
                batchState = BatchState(isProcessing = rng.nextBoolean(), progress = progress, total = total),
                screenshotProtectionEnabled = rng.nextBoolean(),
                showPasswordListDialog = rng.nextBoolean(),
                showSavePasswordDialog = rng.nextBoolean(),
                showAutoUnlockPasswordPrompt = rng.nextBoolean(),
                showReEncryptDialog = rng.nextBoolean()
            )

            // Exact 3-way partition of file count
            val flagsTrue = listOf(!state.hasSelectedFiles, state.isSingleFile, state.isBatch).count { it }
            assertEquals("File count partition violated for size=$count", 1, flagsTrue)
            assertEquals(state.screenshotProtectionEnabled || state.isDialogSecureModeActive, state.isSecureModeActive)
            assertTrue(state.batchState.progressFraction in 0f..1f)
            if (state.canDecrypt) {
                assertTrue(state.hasSelectedFiles && state.password.isNotBlank() && !state.isProcessing && !state.batchState.isProcessing)
            }
        }
    }
}
