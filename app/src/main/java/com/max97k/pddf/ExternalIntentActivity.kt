// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.max97k.pddf.util.FileUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Boundary-isolated entry point for external VIEW / SEND / SEND_MULTIPLE intents.
 * Stages incoming `content://` documents into app-private cache when possible and
 * re-routes to [MainActivity] with a clean explicit Intent free of caller task/history flags.
 */
class ExternalIntentActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val incomingUris = extractIncomingUris(intent)
        if (incomingUris.isEmpty()) {
            finish()
            return
        }

        lifecycleScope.launch {
            var launchedMain = false
            var sessionId: String? = null
            try {
                val staged = withContext(Dispatchers.IO) {
                    stageIncomingUris(this@ExternalIntentActivity, incomingUris)
                }
                sessionId = staged.sessionId
                val forwardIntent = buildForwardIntent(
                    context = this@ExternalIntentActivity,
                    uris = staged.uris,
                    sessionId = sessionId
                )
                startActivity(forwardIntent)
                launchedMain = true
                finish()
            } catch (_: Exception) {
                finish()
            } finally {
                if (!launchedMain && sessionId != null) {
                    val failedSession = sessionId
                    withContext(NonCancellable + Dispatchers.IO) {
                        deleteIncomingSession(this@ExternalIntentActivity, failedSession)
                    }
                }
            }
        }
    }

    internal data class StagedResult(
        val uris: List<Uri>,
        val sessionId: String?
    )

    internal companion object {
        internal const val MAX_STAGE_BYTES = 150L * 1024L * 1024L
        private const val INCOMING_DIR_NAME = "incoming"
        private const val COPY_BUFFER_SIZE = 8192

        internal fun extractIncomingUris(intent: Intent?): List<Uri> {
            if (intent == null) return emptyList()
            val rawUris = mutableListOf<Uri>()
            when (intent.action) {
                Intent.ACTION_VIEW -> {
                    intent.data?.let { rawUris.add(it) }
                }
                Intent.ACTION_SEND -> {
                    val streamUri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    if (streamUri != null) {
                        rawUris.add(streamUri)
                    } else {
                        extractClipDataUris(intent.clipData, rawUris, singleOnly = true)
                    }
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    val streamUris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    if (!streamUris.isNullOrEmpty()) {
                        rawUris.addAll(streamUris)
                    } else {
                        extractClipDataUris(intent.clipData, rawUris, singleOnly = false)
                    }
                }
            }
            return rawUris
                .filter { it.scheme.equals("content", ignoreCase = true) }
                .distinct()
        }

        private fun extractClipDataUris(
            clipData: ClipData?,
            target: MutableList<Uri>,
            singleOnly: Boolean
        ) {
            if (clipData == null || clipData.itemCount <= 0) return
            val count = if (singleOnly) 1 else clipData.itemCount
            for (i in 0 until count) {
                clipData.getItemAt(i).uri?.let { target.add(it) }
            }
        }

        internal fun sanitizeFileName(rawName: String): String {
            var cleaned = rawName
                .replace(Regex("[\\p{Cntrl}]"), "")
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .trim()
            while (cleaned.contains("..")) {
                cleaned = cleaned.replace("..", "_")
            }
            cleaned = cleaned.trimStart('.')
            return if (cleaned.isBlank() || cleaned == "." || cleaned == "_") {
                "document.pdf"
            } else {
                cleaned
            }
        }

        private fun resolveUniqueFile(dir: File, fileName: String): File {
            val direct = File(dir, fileName)
            if (!direct.exists()) return direct
            val dotIndex = fileName.lastIndexOf('.')
            val stem = if (dotIndex > 0) fileName.substring(0, dotIndex) else fileName
            val ext = if (dotIndex > 0) fileName.substring(dotIndex) else ""
            var counter = 1
            while (true) {
                val candidate = File(dir, "${stem}_$counter$ext")
                if (!candidate.exists()) return candidate
                counter++
            }
        }

        internal fun stageIncomingUris(
            context: Context,
            uris: List<Uri>,
            sessionId: String = UUID.randomUUID().toString(),
            uriForFile: (File) -> Uri = { file ->
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }
        ): StagedResult {
            val incomingRoot = File(context.cacheDir, INCOMING_DIR_NAME)
            val sessionDir = File(incomingRoot, sessionId).apply { mkdirs() }
            val resultUris = mutableListOf<Uri>()
            var stagedCount = 0

            for (uri in uris) {
                val safeName = sanitizeFileName(FileUtils.getFileName(context, uri))
                val destFile = resolveUniqueFile(sessionDir, safeName)
                if (!destFile.canonicalPath.startsWith(sessionDir.canonicalPath + File.separator)) {
                    resultUris.add(uri)
                    continue
                }
                var copiedOk = false
                try {
                    val input = context.contentResolver.openInputStream(uri)
                    if (input != null) {
                        var totalBytes = 0L
                        var exceededLimit = false
                        input.use { src ->
                            destFile.outputStream().buffered().use { dst ->
                                val buffer = ByteArray(COPY_BUFFER_SIZE)
                                while (true) {
                                    val read = src.read(buffer)
                                    if (read == -1) break
                                    totalBytes += read
                                    if (totalBytes > MAX_STAGE_BYTES) {
                                        exceededLimit = true
                                        break
                                    }
                                    dst.write(buffer, 0, read)
                                }
                                if (!exceededLimit) {
                                    dst.flush()
                                }
                            }
                        }
                        if (!exceededLimit && totalBytes > 0L) {
                            val providerUri = uriForFile(destFile)
                            resultUris.add(providerUri)
                            stagedCount++
                            copiedOk = true
                        }
                    }
                } catch (_: Exception) {
                    copiedOk = false
                }

                if (!copiedOk) {
                    FileUtils.secureDelete(destFile)
                    resultUris.add(uri)
                }
            }

            return if (stagedCount == 0) {
                sessionDir.delete()
                StagedResult(uris = resultUris, sessionId = null)
            } else {
                StagedResult(uris = resultUris, sessionId = sessionId)
            }
        }

        internal fun buildForwardIntent(
            context: Context,
            uris: List<Uri>,
            sessionId: String?
        ): Intent {
            return Intent(context, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_STAGED_URIS
                putParcelableArrayListExtra(MainActivity.EXTRA_STAGED_URIS, ArrayList(uris))
                if (sessionId != null) {
                    putExtra(MainActivity.EXTRA_INCOMING_SESSION_ID, sessionId)
                }
                if (uris.isNotEmpty()) {
                    val clip = ClipData.newRawUri("PDF", uris.first())
                    for (i in 1 until uris.size) {
                        clip.addItem(ClipData.Item(uris[i]))
                    }
                    clipData = clip
                }
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
            }
        }

        internal fun buildSafeMainRelaunchIntent(
            context: Context,
            sourceIntent: Intent
        ): Intent {
            return when (sourceIntent.action) {
                MainActivity.ACTION_OPEN_STAGED_URIS -> {
                    val uris = sourceIntent
                        .getParcelableArrayListExtra(MainActivity.EXTRA_STAGED_URIS, Uri::class.java)
                        ?.filter { it.scheme.equals("content", ignoreCase = true) }
                        .orEmpty()
                    val sessionId = sourceIntent.getStringExtra(MainActivity.EXTRA_INCOMING_SESSION_ID)
                    buildForwardIntent(context, uris, sessionId)
                }
                Intent.ACTION_VIEW, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                    val uris = extractIncomingUris(sourceIntent)
                    buildForwardIntent(context, uris, sessionId = null)
                }
                MainActivity.ACTION_SHOW_SAVED_PASSWORDS,
                MainActivity.ACTION_SELECT_PDF,
                MainActivity.ACTION_BATCH_PROCESS -> {
                    Intent(context, MainActivity::class.java).apply {
                        action = sourceIntent.action
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    }
                }
                else -> {
                    Intent(context, MainActivity::class.java).apply {
                        action = Intent.ACTION_MAIN
                        addCategory(Intent.CATEGORY_LAUNCHER)
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    }
                }
            }
        }

        internal fun deleteIncomingSession(context: Context, sessionId: String) {
            val sessionDir = File(File(context.cacheDir, INCOMING_DIR_NAME), sessionId)
            if (sessionDir.isDirectory) {
                sessionDir.listFiles()?.forEach { child ->
                    if (child.isFile) {
                        FileUtils.secureDelete(child)
                    } else if (child.isDirectory) {
                        child.deleteRecursively()
                    }
                }
                sessionDir.delete()
            }
        }
    }
}
