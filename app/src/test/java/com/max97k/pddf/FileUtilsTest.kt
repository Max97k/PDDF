// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.max97k.pddf.util.FileUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FileUtilsTest {

    @Test
    fun testGetFileName_fileScheme() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = Uri.parse("file:///storage/emulated/0/Download/sample_document.pdf")

        val fileName = FileUtils.getFileName(context, uri)
        assertEquals("sample_document.pdf", fileName)
    }

    @Test
    fun testGetFileName_unknownPath() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = Uri.parse("content://com.max97k.pddf.provider/docs/report.pdf")

        val fileName = FileUtils.getFileName(context, uri)
        assertEquals("report.pdf", fileName)
    }

    @Test
    fun testSecureDelete() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testFile = File(context.cacheDir, "test_shred.pdf")
        testFile.writeText("sensitive pdf content to be shredded")
        assertTrue(testFile.exists())

        val deleted = FileUtils.secureDelete(testFile)
        assertTrue(deleted)
        assertFalse(testFile.exists())
    }

    @Test
    fun testSecureDelete_nullAndNonExistent() {
        assertTrue(FileUtils.secureDelete(null))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val nonExistent = File(context.cacheDir, "non_existent_file.pdf")
        assertTrue(FileUtils.secureDelete(nonExistent))
    }

    @Test
    fun testSecureDelete_largeMultiBlockFile() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testFile = File(context.cacheDir, "large_test_shred.pdf")
        // Create 16KB file to test multiple buffer write passes
        val largeBytes = ByteArray(16384) { (it % 256).toByte() }
        testFile.writeBytes(largeBytes)
        assertTrue(testFile.exists())
        assertEquals(16384L, testFile.length())

        val deleted = FileUtils.secureDelete(testFile)
        assertTrue(deleted)
        assertFalse(testFile.exists())
    }

    @Test
    fun testCleanUpDecryptedCache() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file1 = File(context.cacheDir, "auto_decrypted_12345.pdf").apply { writeText("dummy pdf 1") }
        val file2 = File(context.cacheDir, "decrypted_99999_0.pdf").apply { writeText("dummy pdf 2") }
        val subDir = File(context.cacheDir, "decrypted").apply { mkdirs() }
        val watermarkedFile = File(subDir, "watermarked_temp_12345.pdf").apply { writeText("dummy watermarked pdf") }
        val nonPdf = File(context.cacheDir, "other_cache.txt").apply { writeText("keep me") }

        assertTrue(file1.exists())
        assertTrue(file2.exists())
        assertTrue(watermarkedFile.exists())
        assertTrue(nonPdf.exists())

        FileUtils.cleanUpDecryptedCache(context)

        assertFalse(file1.exists())
        assertFalse(file2.exists())
        assertFalse(watermarkedFile.exists())
        assertTrue(nonPdf.exists())

        // Cleanup
        nonPdf.delete()
    }

    @Test
    fun testCleanUpDecryptedCache_preservesActiveIncomingSessionOnly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val decryptedDir = File(context.cacheDir, "decrypted").apply { mkdirs() }
        val decryptedFile = File(decryptedDir, "temp.pdf").apply { writeText("temp") }
        val keepSessionDir = File(context.cacheDir, "incoming/keep").apply { mkdirs() }
        val keepFile = File(keepSessionDir, "doc.pdf").apply { writeText("keep") }
        val staleSessionDir = File(context.cacheDir, "incoming/stale").apply { mkdirs() }
        val staleFile = File(staleSessionDir, "old.pdf").apply { writeText("stale") }

        FileUtils.cleanUpDecryptedCache(context, preserveIncomingSession = "keep")

        assertFalse(decryptedFile.exists())
        assertFalse(staleFile.exists())
        assertFalse(staleSessionDir.exists())
        assertTrue(keepFile.exists())

        FileUtils.cleanUpDecryptedCache(context)

        assertFalse(keepFile.exists())
        assertFalse(keepSessionDir.exists())
    }

    @Test
    fun testGetSafDisplayName() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val treeUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADownload")

        // Under Robolectric, the provider may not resolve accurately, falling back to getFileName
        val name = FileUtils.getSafDisplayName(context, treeUri)
        // With basic parsing it falls back to last segment "primary:Download"
        assertEquals("primary:Download", name)
    }

    @Test
    fun testReleasePersistableUriPermissionSafely_invalid() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = Uri.parse("content://invalid/path")
        val result = FileUtils.releasePersistableUriPermissionSafely(context, uri)
        assertFalse(result) // Since it's not in the persisted permissions list
    }
}
