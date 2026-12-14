// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf.domain.repository

import com.max97k.pddf.DecryptStatus
import com.max97k.pddf.PdfMetadata
import java.io.InputStream
import java.io.OutputStream

sealed interface PdfEncryptionCheck {
    data object NotEncrypted : PdfEncryptionCheck
    data object Encrypted : PdfEncryptionCheck
    data class Error(val message: String) : PdfEncryptionCheck
}

interface PdfRepository {
    suspend fun checkEncryption(sourceUri: String): PdfEncryptionCheck

    suspend fun decrypt(
        sourceUri: String,
        destUri: String,
        passwordChars: CharArray
    ): DecryptStatus

    suspend fun decrypt(
        sourceUri: String,
        destUri: String,
        passwordValue: String
    ): DecryptStatus

    /**
     * Single-load multi-password candidate decryption.
     * Returns Pair(status, matchedIndex) where matchedIndex is the 0-based index in [candidates], or -1.
     */
    suspend fun decryptWithCandidates(
        sourceUri: String,
        destUri: String,
        candidates: List<CharArray>
    ): Pair<DecryptStatus, Int> {
        for ((index, chars) in candidates.withIndex()) {
            val status = decrypt(sourceUri, destUri, chars)
            if (status == DecryptStatus.SUCCESS) return status to index
            if (status != DecryptStatus.WRONG_PASSWORD) return status to -1
        }
        return DecryptStatus.WRONG_PASSWORD to -1
    }

    suspend fun reEncrypt(
        sourceUri: String,
        destUri: String,
        newPasswordChars: CharArray,
        keyLength: Int = 256
    ): Result<Unit> = Result.success(Unit)

    suspend fun extractMetadata(
        sourceUri: String,
        passwordValue: String = ""
    ): PdfMetadata?

    suspend fun getOutline(
        sourceUri: String,
        passwordValue: String = ""
    ): List<com.max97k.pddf.feature.viewer.OutlineItem> = emptyList()

    suspend fun copy(
        sourceUri: String,
        destUri: String
    ): Boolean

    suspend fun createTempFile(
        prefix: String,
        suffix: String = ".pdf"
    ): String

    suspend fun addWatermark(
        sourceUri: String,
        destUri: String,
        text: String,
        opacity: Float = 0.3f,
        fontSize: Float = 48f
    ): Boolean

    suspend fun getShareableUri(fileUri: String): String

    suspend fun deleteFile(filePathOrUri: String): Boolean

    suspend fun getFileName(uriString: String): String

    suspend fun extractPages(sourceUri: String, destUri: String, pageRange: String): kotlin.Result<Int>

    suspend fun createDocumentInDirectory(
        directoryUriString: String,
        displayName: String,
        mimeType: String = "application/pdf"
    ): String?

    suspend fun findDocumentInDirectory(
        directoryUriString: String,
        displayName: String
    ): String?

    suspend fun listDocumentNamesInDirectory(directoryUriString: String): Set<String>? = null

    suspend fun deleteDocumentInDirectory(
        directoryUriString: String,
        displayName: String
    ): Boolean

    fun openSafeInputStream(uriString: String): InputStream?

    suspend fun packageToZip(fileUris: List<String>, outputZipUri: String, onProgress: (Int, Int) -> Unit): Boolean

    fun openSafeOutputStream(uriString: String): OutputStream?
    suspend fun rotatePages(
        sourceUri: String,
        destUri: String,
        pageIndices: List<Int>?,
        rotationDegrees: Int
    ): Boolean

    suspend fun extractPageText(sourceUri: String, page: Int): String? = null

    suspend fun extractAllPagesText(sourceUri: String): List<String>? = null

    suspend fun getPageCount(sourceUri: String): Int = 0
}
