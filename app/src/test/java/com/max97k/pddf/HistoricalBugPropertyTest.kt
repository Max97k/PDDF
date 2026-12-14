// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.fragment.app.commitNow
import androidx.test.core.app.ApplicationProvider
import com.max97k.pddf.data.repository.PdfRepositoryImpl
import com.max97k.pddf.feature.viewer.InkPdfViewerFragment
import com.max97k.pddf.util.CryptoManager
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.crypto.KeyGenerator
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.random.Random

/**
 * Property-based tests encoding every historical bug class fixed in git history.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HistoricalBugPropertyTest {

    private lateinit var application: Application
    private lateinit var pdfRepository: PdfRepositoryImpl
    private val rng = Random(0x50444446L)

    @Before
    fun setup() {
        application = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(application)
        pdfRepository = PdfRepositoryImpl(application, Dispatchers.IO)
        val keyGen = KeyGenerator.getInstance("AES").apply { init(256) }
        CryptoManager.testKeyOverride = keyGen.generateKey()
    }

    // -------------------------------------------------------------------------
    // Commit 1a3abc7: External VIEW/SEND Intent Isolation & Filename Sanitization
    // -------------------------------------------------------------------------
    @Test
    fun prop_1a3abc7_sanitizeFileName_preventsPathTraversalAndControlChars() {
        val alphabet = listOf("a", "b", ".", "..", "/", "\\", "\u0000", "\u0007", "\n", "\r", "\t", " ", "_", "-", "文件", ".pdf")
        val sessionDir = File(application.cacheDir, "incoming/prop_session").apply { mkdirs() }
        val explicitAdversarial = listOf("", " ", ".", "..", "...", "././..", ".\\..\\", ".\u0000.", "../../etc/passwd", "/a/b/c.pdf")

        val inputs = explicitAdversarial + List(300) {
            buildString {
                repeat(rng.nextInt(1, 14)) { append(alphabet[rng.nextInt(alphabet.size)]) }
            }
        }

        for (raw in inputs) {
            val sanitized = ExternalIntentActivity.sanitizeFileName(raw)
            assertTrue("Sanitized must not be blank for '$raw'", sanitized.isNotBlank())
            assertNotEquals(".", sanitized)
            assertNotEquals("..", sanitized)
            assertFalse("Must not start with '.' for '$raw': $sanitized", sanitized.startsWith("."))
            assertFalse("Must not contain '..' for '$raw': $sanitized", sanitized.contains(".."))
            assertFalse("Must not contain '/' for '$raw': $sanitized", sanitized.contains('/'))
            assertFalse("Must not contain '\\' for '$raw': $sanitized", sanitized.contains('\\'))
            assertTrue("Must not contain control chars: $sanitized", sanitized.none { it.isISOControl() })

            val resolved = File(sessionDir, sanitized)
            assertTrue(
                "Canonical path escaped sessionDir: ${resolved.canonicalPath}",
                resolved.canonicalPath.startsWith(sessionDir.canonicalPath + File.separator)
            )
        }
    }

    @Test
    fun prop_1a3abc7_extractIncomingUrisAndRelaunchIntent_isolateExternalFlags() {
        val schemes = listOf("content", "file", "http", "https", "javascript")
        repeat(200) { trial ->
            val uris = List(rng.nextInt(1, 6)) { idx ->
                val scheme = schemes[rng.nextInt(schemes.size)]
                Uri.parse("$scheme://auth.$trial/doc_${idx % 3}.pdf")
            }
            val action = listOf(Intent.ACTION_VIEW, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)[trial % 3]
            val intent = Intent(action).apply {
                flags = Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_NEW_TASK
                when (action) {
                    Intent.ACTION_VIEW -> data = uris.first()
                    Intent.ACTION_SEND -> putExtra(Intent.EXTRA_STREAM, uris.first())
                    Intent.ACTION_SEND_MULTIPLE -> putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                }
                clipData = ClipData.newRawUri("pdf", uris.first())
            }

            val extracted = ExternalIntentActivity.extractIncomingUris(intent)
            assertTrue("Only content:// URIs allowed: $extracted", extracted.all { it.scheme.equals("content", ignoreCase = true) })
            assertEquals("Extracted URIs must be distinct", extracted.size, extracted.distinct().size)

            val relaunched = ExternalIntentActivity.buildSafeMainRelaunchIntent(application, intent)
            assertEquals(0, relaunched.flags and Intent.FLAG_ACTIVITY_NO_HISTORY)
        }
    }

    // -------------------------------------------------------------------------
    // Commits da16836 & 84cb405: SAF "wt" Truncation & 0-byte Preview Save Prevention
    // -------------------------------------------------------------------------
    @Test
    fun prop_da16836_84cb405_overwriteTruncatesTrailingBytes() = runBlocking {
        val destFile = File.createTempFile("prop_wt_", ".bin", application.cacheDir)
        val srcFile = File.createTempFile("prop_src_", ".bin", application.cacheDir)
        try {
            repeat(100) {
                val largeSize = rng.nextInt(512, 4096)
                val smallSize = rng.nextInt(1, largeSize)
                val initialBytes = rng.nextBytes(largeSize)
                val replacementBytes = rng.nextBytes(smallSize)

                destFile.writeBytes(initialBytes)
                srcFile.writeBytes(replacementBytes)

                val ok = pdfRepository.copy(Uri.fromFile(srcFile).toString(), Uri.fromFile(destFile).toString())
                assertTrue(ok)
                val actual = destFile.readBytes()
                assertEquals("Trailing bytes leaked after overwrite!", replacementBytes.size, actual.size)
                assertTrue("Content mismatch after overwrite", replacementBytes.contentEquals(actual))
            }
        } finally {
            destFile.delete()
            srcFile.delete()
        }
    }

    // -------------------------------------------------------------------------
    // Commit a6424a0: i18n Format Specifier Parity Across ALL Supported Locales
    // -------------------------------------------------------------------------
    @Test
    fun prop_a6424a0_allLocalesFormatSpecifiersAreCompatible() {
        val resDir = File("src/main/res")
        val defaultStrings = parseXmlStrings(File(resDir, "values/strings.xml"))
        val specifierRegex = Regex("%(\\d+\\$)?[-#+ 0,(<]*[0-9]*(\\.[0-9]+)?([a-zA-Z])")
        val localeDirs = resDir.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("values-") && it.name != "values-night" }
            .orEmpty()
        assertTrue("Expected localized values-* directories", localeDirs.size >= 9)

        for (dir in localeDirs) {
            val localized = parseXmlStrings(File(dir, "strings.xml"))
            for ((key, defaultVal) in defaultStrings) {
                val locVal = localized[key]
                assertTrue("${dir.name} missing key '$key'", locVal != null)
                val expectedTypes = specifierRegex.findAll(defaultVal).map { it.groupValues[3] }.sorted().toList()
                val actualTypes = specifierRegex.findAll(locVal!!).map { it.groupValues[3] }.sorted().toList()
                assertEquals("Format specifier mismatch in ${dir.name} for '$key'", expectedTypes, actualTypes)
            }
        }
    }

    private fun parseXmlStrings(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val map = mutableMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            map[el.getAttribute("name")] = el.textContent
        }
        return map
    }

    // -------------------------------------------------------------------------
    // Commit ac8f841: PDF Page Rotation Group Laws
    // -------------------------------------------------------------------------
    @Test
    fun prop_ac8f841_pdfPageRotationGroupLaws() = runBlocking {
        val pdfA = File.createTempFile("prop_rot_a_", ".pdf", application.cacheDir)
        val pdfB = File.createTempFile("prop_rot_b_", ".pdf", application.cacheDir)
        val validRotations = setOf(0, 90, 180, 270)
        try {
            repeat(30) {
                val initialRot = listOf(0, 90, 180, 270)[rng.nextInt(4)]
                val delta = rng.nextInt(-8, 9) * 90
                PDDocument().use { doc ->
                    doc.addPage(PDPage().apply { rotation = initialRot })
                    doc.save(pdfA)
                }

                val uriA = Uri.fromFile(pdfA).toString()
                val uriB = Uri.fromFile(pdfB).toString()
                assertTrue(pdfRepository.rotatePages(uriA, uriB, null, delta))
                val afterForward = PDDocument.load(pdfB).use { it.getPage(0).rotation }
                assertTrue("Rotation $afterForward not normalized in {0,90,180,270}", afterForward in validRotations)

                assertTrue(pdfRepository.rotatePages(uriB, uriA, null, -delta))
                val afterInverse = PDDocument.load(pdfA).use { it.getPage(0).rotation }
                assertEquals("Inverse rotation R(d) o R(-d) != id", initialRot, afterInverse)
            }
        } finally {
            pdfA.delete()
            pdfB.delete()
        }
    }

    // -------------------------------------------------------------------------
    // Commit 1341841: CryptoManager Round-Trip, Non-Determinism & Tamper Rejection
    // -------------------------------------------------------------------------
    @Test
    fun prop_1341841_cryptoManagerRoundTripNonDeterminismAndTamperRejection() {
        val crypto = CryptoManager(application)
        val tokens = (('a'..'z') + ('A'..'Z') + ('0'..'9')).map { it.toString() } +
            listOf("!", "@", "#", "$", "%", "^", "&", "*", "(", ")", "_", "+", "-", "=", "中", "文", "密", "碼", "🔑", "🔒")
        repeat(150) {
            val len = rng.nextInt(0, 48)
            val plain = buildString {
                repeat(len) { append(tokens[rng.nextInt(tokens.size)]) }
            }
            val enc1 = crypto.encrypt(plain)
            val enc2 = crypto.encrypt(plain)
            assertTrue(enc1.startsWith("ENC_"))
            assertNotEquals("Randomized IV violated: identical ciphertexts", enc1, enc2)
            assertEquals(plain, crypto.decrypt(enc1))
            assertEquals(plain, crypto.decrypt(enc2))

            // Single-bit flip tamper must be rejected by GCM tag verification
            val raw = android.util.Base64.decode(enc1.removePrefix("ENC_"), android.util.Base64.NO_WRAP)
            val flipPos = rng.nextInt(raw.size)
            raw[flipPos] = (raw[flipPos].toInt() xor (1 shl rng.nextInt(8))).toByte()
            val tampered = "ENC_" + android.util.Base64.encodeToString(raw, android.util.Base64.NO_WRAP)
            assertThrows(IllegalStateException::class.java) { crypto.decryptToChars(tampered) }
        }

        // Truncated payloads < 28 bytes (12 IV + 16 GCM tag) must fail
        for (size in listOf(0, 1, 11, 12, 27)) {
            val shortPayload = "ENC_" + android.util.Base64.encodeToString(ByteArray(size), android.util.Base64.NO_WRAP)
            assertThrows(IllegalStateException::class.java) { crypto.decryptToChars(shortPayload) }
        }
    }

    // -------------------------------------------------------------------------
    // Commit 3f78d29: ProGuard Keeps Serialization Routes & Reflection Targets
    // -------------------------------------------------------------------------
    @Test
    fun prop_3f78d29_proguardRulesKeepSerializationRoutesAndPdfViewer() {
        val rules = File("proguard-rules.pro").readText()
        assertTrue(rules.contains("com.max97k.pddf.ui.navigation.**"))
        assertTrue(rules.contains("kotlinx.serialization.KSerializer"))
        assertTrue(rules.contains("androidx.pdf.viewer.fragment.PdfViewerFragment"))
        assertTrue(rules.contains("androidx.pdf.view.PdfView"))
        assertTrue(rules.contains("com.max97k.pddf.util.CryptoManager"))
    }

    // -------------------------------------------------------------------------
    // Commits 46ce129, 74c38fe, 0a8cfb6, c9a3ff7: Manifest, Backup & Theme Security
    // -------------------------------------------------------------------------
    @Test
    fun prop_manifestBackupAndThemeInvariants() {
        val mainManifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(mainManifest.contains("android:allowBackup=\"false\""))
        assertFalse(mainManifest.contains("androidx.work.WorkManagerInitializer"))
        assertFalse(File("build.gradle.kts").readText().contains("androidx.work.runtime"))

        val debugManifest = File("src/debug/AndroidManifest.xml").readText()
        assertFalse("Debug manifest must not add duplicate LAUNCHER", debugManifest.contains("android.intent.category.LAUNCHER"))

        val extractionRules = File("src/main/res/xml/data_extraction_rules.xml").readText()
        assertFalse("Database must not be included in extraction rules", extractionRules.contains("domain=\"database\""))

        val backupRules = File("src/main/res/xml/backup_rules.xml").readText()
        assertTrue(backupRules.contains("<exclude domain=\"database\""))

        val themes = File("src/main/res/values/themes.xml").readText()
        assertTrue(themes.contains("Theme.Material3.DayNight.NoActionBar"))
    }

    // -------------------------------------------------------------------------
    // Commit eb22f38: InkPdfViewerFragment Immersive & Search State Machine
    // -------------------------------------------------------------------------
    @Test
    fun prop_eb22f38_inkPdfViewerFragment_stateTransitionsHold() {
        com.max97k.pddf.feature.viewer.PdfTestUtils.registerFakePdfService()
        val controller = org.robolectric.Robolectric.buildActivity(androidx.fragment.app.FragmentActivity::class.java).setup()
        val activity = controller.get()
        val container = android.widget.FrameLayout(activity).apply { id = android.view.View.generateViewId() }
        activity.setContentView(container)

        val fragment = InkPdfViewerFragment()
        var lastImmersive: Boolean? = null
        fragment.onImmersiveModeRequest = { lastImmersive = it }
        activity.supportFragmentManager.commitNow {
            add(container.id, fragment, "prop_viewer")
        }

        repeat(50) {
            val active = rng.nextBoolean()
            fragment.setSearchActive(active)
            assertEquals(active, fragment.pendingSearchActive)

            val enterImmersive = rng.nextBoolean()
            fragment.onRequestImmersiveMode(enterImmersive)
            assertEquals(enterImmersive, lastImmersive)
        }
        controller.pause().stop().destroy()
    }
}
