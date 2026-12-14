// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom

object FileUtils {

    fun getFileSize(context: Context, uri: Uri): Long {
        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIndex != -1) {
                            return cursor.getLong(sizeIndex)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        if (uri.scheme == "file" && uri.path != null) {
            val file = File(uri.path!!)
            if (file.exists()) {
                return file.length()
            }
        }

        return -1L
    }

    fun getFileName(context: Context, uri: Uri): String {
        var result: String? = null
        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index != -1) {
                            result = cursor.getString(index)
                        }
                    }
                }
            } catch (_: Exception) {
                // Return fallback on permission or cursor failure
            }
        }
        if (result == null) {
            result = uri.path
            val cut = result?.lastIndexOf('/') ?: -1
            if (cut != -1) {
                result = result?.substring(cut + 1)
            }
        }
        var finalName = result ?: "Unknown"
        finalName = finalName.substringAfterLast("/")
        finalName = finalName.substringAfterLast("\\")
        return finalName
    }

    private val secureRandom = ThreadLocal.withInitial { SecureRandom() }

    /**
     * Implements DoD 5220.22-M 3-pass file shredding (0x00, 0xFF, CSPRNG) using
     * buffered sequential I/O with one hardware fd.sync() per pass.
     */
    fun secureDelete(file: File?): Boolean {
        if (file == null || !file.exists()) return true
        return try {
            if (file.isFile && file.length() > 0) {
                val length = file.length()
                RandomAccessFile(file, "rw").use { raf ->
                    val bufferSize = minOf(256L * 1024L, length).toInt().coerceAtLeast(1)
                    val buffer = ByteArray(bufferSize)
                    val random = secureRandom.get()!!

                    fun overwritePass(fillRandom: Boolean, fillByte: Byte = 0) {
                        raf.seek(0)
                        if (!fillRandom) buffer.fill(fillByte)
                        var written = 0L
                        while (written < length) {
                            if (fillRandom) random.nextBytes(buffer)
                            val toWrite = minOf(buffer.size.toLong(), length - written).toInt()
                            raf.write(buffer, 0, toWrite)
                            written += toWrite
                        }
                        try { raf.fd.sync() } catch (_: Exception) {}
                    }

                    overwritePass(fillRandom = false, fillByte = 0x00)
                    overwritePass(fillRandom = false, fillByte = 0xFF.toByte())
                    overwritePass(fillRandom = true)
                }
            }
            file.delete()
        } catch (_: Exception) {
            file.delete()
        }
    }

    /**
     * Efficiently queries child documents in SAF tree without heavy reflection of DocumentFile.listFiles()
     */
    /**
     * Resolves a human-readable display name for SAF persisted URIs.
     * Uses DocumentsContract to determine if it is a tree or file URI.
     */
    fun getSafDisplayName(context: Context, uri: Uri): String {
        try {
            val isTree = DocumentsContract.isTreeUri(uri)
            val docId = if (isTree) DocumentsContract.getTreeDocumentId(uri) else DocumentsContract.getDocumentId(uri)
            val buildUri = if (isTree) DocumentsContract.buildDocumentUriUsingTree(uri, docId) else uri

            context.contentResolver.query(buildUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (index != -1) {
                        return cursor.getString(index) ?: getFileName(context, uri)
                    }
                }
            }
        } catch (_: Exception) {
            // Fallback
        }
        return getFileName(context, uri)
    }

    fun findChildUriInTree(context: Context, treeUri: Uri, targetDisplayName: String): Uri? {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIndex)
                    if (name.equals(targetDisplayName, ignoreCase = true)) {
                        val childDocId = cursor.getString(idIndex)
                        return DocumentsContract.buildDocumentUriUsingTree(treeUri, childDocId)
                    }
                }
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun listDocumentNamesInTree(context: Context, treeUri: Uri): Set<String>? {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val projection = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                if (nameIndex == -1) return null
                val names = HashSet<String>()
                while (cursor.moveToNext()) {
                    cursor.getString(nameIndex)?.let { names.add(it.lowercase()) }
                }
                names
            }
        } catch (_: Exception) {
            null
        }
    }

    const val MAX_PERSISTABLE_URI_PERMISSIONS = 128

    fun takePersistableUriPermissionSafely(
        context: Context,
        uri: Uri,
        modeFlags: Int,
        maxLimit: Int = MAX_PERSISTABLE_URI_PERMISSIONS
    ): Boolean {
        return try {
            val resolver = context.contentResolver
            val persisted = resolver.persistedUriPermissions
            if (persisted.any { it.uri == uri }) return true

            if (persisted.size >= maxLimit) {
                // Prune oldest permissions to prevent system quota exhaustion
                val toRelease = persisted.take(persisted.size - maxLimit + 5)
                for (p in toRelease) {
                    try {
                        resolver.releasePersistableUriPermission(
                            p.uri,
                            (if (p.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                            (if (p.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                        )
                    } catch (_: Exception) {}
                }
            }
            @Suppress("WrongConstant")
            resolver.takePersistableUriPermission(uri, modeFlags)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun releasePersistableUriPermissionSafely(
        context: Context,
        uri: Uri,
        modeFlags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    ): Boolean {
        return try {
            val resolver = context.contentResolver
            if (resolver.persistedUriPermissions.any { it.uri == uri }) {
                resolver.releasePersistableUriPermission(uri, modeFlags)
                true
            } else false
        } catch (_: Exception) {
            false
        }
    }

    fun pruneStalePersistedUriPermissions(
        context: Context,
        activeUris: Collection<Uri> = emptyList(),
        maxRetained: Int = 64
    ) {
        try {
            val resolver = context.contentResolver
            val persisted = resolver.persistedUriPermissions
            val stale = persisted.filter { !activeUris.contains(it.uri) }
            for (p in stale) {
                try {
                    resolver.releasePersistableUriPermission(
                        p.uri,
                        (if (p.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                        (if (p.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                    )
                } catch (_: Exception) {}
            }
            val remaining = resolver.persistedUriPermissions
            if (remaining.size > maxRetained) {
                val overflow = remaining.take(remaining.size - maxRetained)
                for (p in overflow) {
                    try {
                        resolver.releasePersistableUriPermission(
                            p.uri,
                            (if (p.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                            (if (p.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                        )
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
    }

    /**
     * Shreds and removes any temporary decrypted PDF files remaining in the cache directory.
     * Prevents unencrypted sensitive documents from lingering on storage across app restarts.
     */
    fun cleanUpDecryptedCache(context: Context, preserveIncomingSession: String? = null) {
        try {
            val cacheDir = context.cacheDir ?: return
            cleanUpCacheDirectory(cacheDir, preserveIncomingSession)
        } catch (_: Exception) {}
    }

    /**
     * Shreds and removes staged external PDFs under `cacheDir/incoming`, optionally keeping
     * one active [preserveSessionId] directory.
     */
    fun cleanUpIncomingCache(context: Context, preserveSessionId: String? = null) {
        try {
            val cacheDir = context.cacheDir ?: return
            val incomingRoot = File(cacheDir, "incoming")
            if (incomingRoot.isDirectory) {
                cleanUpIncomingDirectory(incomingRoot, preserveSessionId)
            }
        } catch (_: Exception) {}
    }

    private fun cleanUpCacheDirectory(dir: File, preserveIncomingSession: String?) {
        val entries = dir.listFiles() ?: return
        for (entry in entries) {
            if (entry.isDirectory) {
                if (entry.name.equals("decrypted", ignoreCase = true)) {
                    cleanUpCacheDirectory(entry, preserveIncomingSession)
                    entry.delete()
                } else if (entry.name.equals("incoming", ignoreCase = true)) {
                    cleanUpIncomingDirectory(entry, preserveIncomingSession)
                }
            } else if (
                entry.isFile && (
                    entry.name.startsWith("auto_decrypted_") ||
                    entry.name.startsWith("decrypted_") ||
                    entry.name.startsWith("watermarked_temp_") ||
                    entry.name.startsWith("extracted_") ||
                    entry.name.startsWith("reversed_") ||
                    entry.name.endsWith(".pdf", ignoreCase = true)
                )
            ) {
                secureDelete(entry)
            }
        }
    }

    private fun cleanUpIncomingDirectory(incomingRoot: File, preserveSessionId: String?) {
        val entries = incomingRoot.listFiles() ?: return
        for (entry in entries) {
            if (preserveSessionId != null && entry.name == preserveSessionId) {
                continue
            }
            if (entry.isDirectory) {
                secureDeleteRecursively(entry)
            } else if (entry.isFile) {
                secureDelete(entry)
            }
        }
        if (incomingRoot.listFiles()?.isEmpty() == true) {
            incomingRoot.delete()
        }
    }

    private fun secureDeleteRecursively(target: File) {
        if (target.isDirectory) {
            target.listFiles()?.forEach { child ->
                secureDeleteRecursively(child)
            }
            target.delete()
        } else if (target.isFile) {
            secureDelete(target)
        }
    }
}
