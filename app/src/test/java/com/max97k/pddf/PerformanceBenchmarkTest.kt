// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.max97k.pddf.data.repository.PdfRepositoryImpl
import com.max97k.pddf.util.FileUtils
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PerformanceBenchmarkTest {

    private lateinit var application: Application
    private lateinit var pdfRepository: PdfRepositoryImpl

    @Before
    fun setup() {
        application = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(application)
        pdfRepository = PdfRepositoryImpl(application, Dispatchers.IO)
    }

    private fun legacySecureDeleteRws4Kb(file: File): Boolean {
        val length = file.length()
        RandomAccessFile(file, "rws").use { raf ->
            val buffer = ByteArray(4096.coerceAtMost(length.toInt()).coerceAtLeast(1))
            val random = SecureRandom()

            raf.seek(0)
            buffer.fill(0x00)
            var written = 0L
            while (written < length) {
                val n = (length - written).coerceAtMost(buffer.size.toLong()).toInt()
                raf.write(buffer, 0, n)
                written += n
            }

            raf.seek(0)
            buffer.fill(0xFF.toByte())
            written = 0L
            while (written < length) {
                val n = (length - written).coerceAtMost(buffer.size.toLong()).toInt()
                raf.write(buffer, 0, n)
                written += n
            }

            raf.seek(0)
            written = 0L
            while (written < length) {
                val n = (length - written).coerceAtMost(buffer.size.toLong()).toInt()
                random.nextBytes(buffer)
                raf.write(buffer, 0, n)
                written += n
            }
        }
        return file.delete()
    }

    @Test
    fun benchmark_secureDelete_dramaticSpeedupOverLegacyRws4Kb() {
        val payloadSize = 512 * 1024
        val payload = ByteArray(payloadSize) { (it * 31).toByte() }
        val legacyFile = File.createTempFile("bench_legacy_", ".bin", application.cacheDir).apply { writeBytes(payload) }
        val fastFile = File.createTempFile("bench_fast_", ".bin", application.cacheDir).apply { writeBytes(payload) }

        val legacyNs = measureNanoTime { assertTrue(legacySecureDeleteRws4Kb(legacyFile)) }
        val fastNs = measureNanoTime { assertTrue(FileUtils.secureDelete(fastFile)) }

        assertFalse(legacyFile.exists())
        assertFalse(fastFile.exists())

        val legacyMs = legacyNs / 1_000_000.0
        val fastMs = fastNs / 1_000_000.0
        val speedup = legacyNs.toDouble() / fastNs.coerceAtLeast(1L).toDouble()
        println(
            "BENCHMARK secureDelete (512KB): legacy=${"%.2f".format(legacyMs)}ms, " +
                "optimized=${"%.2f".format(fastMs)}ms, speedup=${"%.1f".format(speedup)}x"
        )
        assertTrue("Expected optimized secureDelete (${fastMs}ms) to beat legacy (${legacyMs}ms)", fastNs < legacyNs)
    }

    @Test
    fun benchmark_decryptWithCandidates_fasterThanSequentialDecrypt() = runBlocking {
        val srcFile = File.createTempFile("bench_enc_", ".pdf", application.cacheDir)
        val outSeq = File.createTempFile("bench_out_seq_", ".pdf", application.cacheDir)
        val outBatch = File.createTempFile("bench_out_batch_", ".pdf", application.cacheDir)
        try {
            PDDocument().use { doc ->
                repeat(5) { doc.addPage(PDPage()) }
                val spp = StandardProtectionPolicy("owner_key", "secret_20", AccessPermission()).apply {
                    encryptionKeyLength = 128
                }
                doc.protect(spp)
                doc.save(srcFile)
            }

            val candidates = (0 until 20).map { "wrong_$it".toCharArray() } + listOf("secret_20".toCharArray())
            val srcUri = Uri.fromFile(srcFile).toString()

            val seqNs = measureNanoTime {
                var matched = -1
                for ((idx, chars) in candidates.withIndex()) {
                    val status = pdfRepository.decrypt(srcUri, Uri.fromFile(outSeq).toString(), chars)
                    if (status == DecryptStatus.SUCCESS) {
                        matched = idx
                        break
                    }
                }
                assertEquals(20, matched)
            }

            val batchNs = measureNanoTime {
                val (status, idx) = pdfRepository.decryptWithCandidates(srcUri, Uri.fromFile(outBatch).toString(), candidates)
                assertEquals(DecryptStatus.SUCCESS, status)
                assertEquals(20, idx)
            }

            val seqMs = seqNs / 1_000_000.0
            val batchMs = batchNs / 1_000_000.0
            val speedup = seqNs.toDouble() / batchNs.coerceAtLeast(1L).toDouble()
            println(
                "BENCHMARK decryptWithCandidates (21 candidates): sequential=${"%.2f".format(seqMs)}ms, " +
                    "singleLoad=${"%.2f".format(batchMs)}ms, speedup=${"%.1f".format(speedup)}x"
            )
            assertTrue("Expected single-load candidate decryption to beat sequential loads", batchNs <= seqNs)
        } finally {
            candidatesCleanup(srcFile, outSeq, outBatch)
        }
    }

    private fun candidatesCleanup(vararg files: File) {
        files.forEach { if (it.exists()) it.delete() }
    }

    @Test
    fun benchmark_getOutline_linearScale60Pages() = runBlocking {
        val pdfFile = File.createTempFile("bench_outline_", ".pdf", application.cacheDir)
        try {
            PDDocument().use { doc ->
                val pages = List(60) { PDPage().also { doc.addPage(it) } }
                val outline = PDDocumentOutline()
                doc.documentCatalog.documentOutline = outline
                pages.forEachIndexed { idx, page ->
                    val item = PDOutlineItem().apply {
                        title = "Chapter ${idx + 1}"
                        setDestination(page)
                    }
                    outline.addLast(item)
                }
                doc.save(pdfFile)
            }

            var items: List<com.max97k.pddf.feature.viewer.OutlineItem> = emptyList()
            val ns = measureNanoTime {
                items = pdfRepository.getOutline(Uri.fromFile(pdfFile).toString())
            }
            assertEquals(60, items.size)
            for (i in 0 until 60) {
                assertEquals(i, items[i].pageIndex)
            }
            println("BENCHMARK getOutline (60 pages / 60 items): ${"%.2f".format(ns / 1_000_000.0)}ms")
        } finally {
            pdfFile.delete()
        }
    }

    @Test
    fun benchmark_onUserInteraction_throttlesRapidEvents() {
        val vm = createTestMainViewModel(application)
        val ns = measureNanoTime {
            repeat(10_000) {
                vm.onUserInteraction()
            }
        }
        val ms = ns / 1_000_000.0
        println("BENCHMARK onUserInteraction (10,000 events): ${"%.2f".format(ms)}ms")
        assertTrue("Throttled 10,000 events took too long: ${ms}ms", ms < 500.0)
    }
}
