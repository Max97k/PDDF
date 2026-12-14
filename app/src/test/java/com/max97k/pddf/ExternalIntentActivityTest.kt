// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.max97k.pddf.util.FileUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExternalIntentActivityTest {

    @Test
    fun extractIncomingUris_viewSendSendMultiple_filtersAndDeduplicatesContentUris() {
        val u1 = Uri.parse("content://example.provider/doc/1.pdf")
        val u2 = Uri.parse("content://example.provider/doc/2.pdf")
        val fileUri = Uri.parse("file:///sdcard/secret.pdf")

        val viewIntent = Intent(Intent.ACTION_VIEW).apply { data = u1 }
        assertEquals(listOf(u1), ExternalIntentActivity.extractIncomingUris(viewIntent))

        val sendExtraIntent = Intent(Intent.ACTION_SEND).apply {
            putExtra(Intent.EXTRA_STREAM, u1)
        }
        assertEquals(listOf(u1), ExternalIntentActivity.extractIncomingUris(sendExtraIntent))

        val sendClipIntent = Intent(Intent.ACTION_SEND).apply {
            clipData = ClipData.newRawUri("pdf", u2)
        }
        assertEquals(listOf(u2), ExternalIntentActivity.extractIncomingUris(sendClipIntent))

        val sendMultipleIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(u1, fileUri, u2, u1))
        }
        assertEquals(listOf(u1, u2), ExternalIntentActivity.extractIncomingUris(sendMultipleIntent))

        val fileOnlyIntent = Intent(Intent.ACTION_VIEW).apply { data = fileUri }
        assertTrue(ExternalIntentActivity.extractIncomingUris(fileOnlyIntent).isEmpty())
    }

    @Test
    fun sanitizeFileName_stripsTraversalAndControlChars() {
        assertEquals("statement.pdf", ExternalIntentActivity.sanitizeFileName("../../statement.pdf"))
        assertEquals("report.pdf", ExternalIntentActivity.sanitizeFileName("C:\\temp\\report.pdf"))
        assertEquals("document.pdf", ExternalIntentActivity.sanitizeFileName(".."))
        assertEquals("document.pdf", ExternalIntentActivity.sanitizeFileName("   \u0000\n "))
        assertEquals("a_b.pdf", ExternalIntentActivity.sanitizeFileName("a..b\u0007.pdf"))
    }

    @Test
    fun buildForwardIntent_setsExplicitMainActivityAndCleanFlags() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val u1 = Uri.parse("content://${context.packageName}.fileprovider/cached_pdfs/incoming/s1/a.pdf")
        val u2 = Uri.parse("content://${context.packageName}.fileprovider/cached_pdfs/incoming/s1/b.pdf")

        val forward = ExternalIntentActivity.buildForwardIntent(context, listOf(u1, u2), "s1")

        assertEquals(MainActivity::class.java.name, forward.component?.className)
        assertEquals(MainActivity.ACTION_OPEN_STAGED_URIS, forward.action)
        assertEquals(
            arrayListOf(u1, u2),
            forward.getParcelableArrayListExtra(MainActivity.EXTRA_STAGED_URIS, Uri::class.java)
        )
        assertEquals("s1", forward.getStringExtra(MainActivity.EXTRA_INCOMING_SESSION_ID))
        assertNotNull(forward.clipData)
        assertEquals(2, forward.clipData?.itemCount)

        assertTrue((forward.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertTrue((forward.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0)
        assertTrue((forward.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0)
        assertTrue((forward.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

        assertEquals(0, forward.flags and Intent.FLAG_ACTIVITY_NO_HISTORY)
        assertEquals(0, forward.flags and Intent.FLAG_ACTIVITY_FORWARD_RESULT)
        assertEquals(0, forward.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    }

    @Test
    fun stageIncomingUris_copiesContentToPrivateCacheAndFallsBackWhenUnreadable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val readableUri = Uri.parse("content://test.external.provider/docs/2026-11.pdf")
        val unreadableUri = Uri.parse("content://test.external.provider/docs/missing.pdf")
        val pdfBytes = "%PDF-1.4\nhello".toByteArray()

        Shadows.shadowOf(context.contentResolver).registerInputStream(
            readableUri,
            ByteArrayInputStream(pdfBytes)
        )

        val uriForFile: (File) -> Uri = { file ->
            Uri.parse(
                "content://${context.packageName}.fileprovider/cached_pdfs/" +
                    file.relativeTo(context.cacheDir).invariantSeparatorsPath
            )
        }

        val result = ExternalIntentActivity.stageIncomingUris(
            context = context,
            uris = listOf(readableUri, unreadableUri),
            sessionId = "test-session-1",
            uriForFile = uriForFile
        )

        assertEquals("test-session-1", result.sessionId)
        assertEquals(2, result.uris.size)
        assertTrue(result.uris[0].toString().startsWith("content://${context.packageName}.fileprovider/"))
        assertEquals(unreadableUri, result.uris[1])

        val stagedFile = File(context.cacheDir, "incoming/test-session-1/2026-11.pdf")
        assertTrue(stagedFile.exists())
        assertEquals(pdfBytes.toList(), stagedFile.readBytes().toList())

        val unreadableOnly = ExternalIntentActivity.stageIncomingUris(
            context = context,
            uris = listOf(unreadableUri),
            sessionId = "test-session-empty",
            uriForFile = uriForFile
        )
        assertNull(unreadableOnly.sessionId)
        assertEquals(listOf(unreadableUri), unreadableOnly.uris)
        assertFalse(File(context.cacheDir, "incoming/test-session-empty").exists())

        FileUtils.cleanUpIncomingCache(context, preserveSessionId = null)
    }
}
