// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf.domain.usecase

import com.max97k.pddf.ConflictMode
import com.max97k.pddf.DecryptStatus
import com.max97k.pddf.data.PasswordEntity
import com.max97k.pddf.di.IoDispatcher
import com.max97k.pddf.domain.model.FailedFileRecord
import com.max97k.pddf.domain.repository.PasswordRepository
import com.max97k.pddf.domain.repository.PdfRepository
import com.max97k.pddf.util.MemoryUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class BatchProcessUseCase(
    private val pdfRepository: PdfRepository,
    private val decryptPdfUseCase: DecryptPdfUseCase,
    private val passwordRepository: PasswordRepository,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    data class BatchResult(
        val successCount: Int = 0,
        val notEncryptedCount: Int = 0,
        val wrongPasswordCount: Int = 0,
        val unsupportedCount: Int = 0,
        val errorCount: Int = 0,
        val cancelledCount: Int = 0,
        val lastDecryptedUri: String? = null,
        val errorOutputDir: Boolean = false,
        val failedFiles: List<FailedFileRecord> = emptyList()
    )

    private suspend fun tryDecrypt(
        inputUriString: String,
        outputUriString: String,
        manualPasswordValue: String,
        orderedVaultPasswords: List<PasswordEntity>
    ): Pair<DecryptStatus, Int?> {
        val candidateEntries = ArrayList<Pair<Int?, CharArray>>(orderedVaultPasswords.size + 1)
        candidateEntries.add(null to manualPasswordValue.toCharArray())
        for (password in orderedVaultPasswords) {
            candidateEntries.add(password.id to password.getPasswordChars())
        }

        var status = DecryptStatus.WRONG_PASSWORD
        var matchedVaultId: Int? = null
        try {
            if (candidateEntries.size > 1 && decryptPdfUseCase.javaClass == DecryptPdfUseCase::class.java) {
                val (batchStatus, matchedIdx) = pdfRepository.decryptWithCandidates(
                    sourceUri = inputUriString,
                    destUri = outputUriString,
                    candidates = candidateEntries.map { it.second }
                )
                status = batchStatus
                if (batchStatus == DecryptStatus.SUCCESS && matchedIdx in candidateEntries.indices) {
                    matchedVaultId = candidateEntries[matchedIdx].first
                }
            } else {
                for ((vaultId, chars) in candidateEntries) {
                    currentCoroutineContext().ensureActive()
                    val currentStatus = decryptPdfUseCase.decrypt(
                        inputUriString = inputUriString,
                        outputUriString = outputUriString,
                        passwordChars = chars
                    )
                    if (currentStatus != DecryptStatus.WRONG_PASSWORD) {
                        status = currentStatus
                        if (currentStatus == DecryptStatus.SUCCESS && vaultId != null) {
                            matchedVaultId = vaultId
                        }
                        break
                    }
                }
            }
        } finally {
            for ((_, chars) in candidateEntries) {
                MemoryUtils.wipe(chars)
            }
        }

        if (matchedVaultId != null) {
            passwordRepository.recordPasswordHit(matchedVaultId)
        }
        return status to matchedVaultId
    }

    suspend fun processInPlace(
        inputUriStrings: List<String>,
        passwordValue: String,
        onProgress: (current: Int, total: Int) -> Unit
    ): BatchResult = processBatch(inputUriStrings, passwordValue, onProgress) { tempUri, inputUri ->
        if (pdfRepository.copy(tempUri, inputUri)) inputUri else null
    }

    suspend fun processToDirectory(
        inputUriStrings: List<String>,
        outputDirectoryUriString: String,
        passwordValue: String,
        conflictMode: ConflictMode,
        onProgress: (current: Int, total: Int) -> Unit
    ): BatchResult = withContext(ioDispatcher) {
        val cachedDirNames = if (conflictMode != ConflictMode.OVERWRITE) {
            pdfRepository.listDocumentNamesInDirectory(outputDirectoryUriString)?.toMutableSet()
        } else null

        processBatch(inputUriStrings, passwordValue, onProgress) { tempUri, inputUri ->
            val originalName = pdfRepository.getFileName(inputUri)
            if (conflictMode == ConflictMode.OVERWRITE) {
                val existingUri = pdfRepository.findDocumentInDirectory(outputDirectoryUriString, originalName)
                if (existingUri != null) {
                    if (pdfRepository.copy(tempUri, existingUri)) existingUri else null
                } else {
                    val destDocUri = pdfRepository.createDocumentInDirectory(
                        directoryUriString = outputDirectoryUriString,
                        displayName = originalName,
                        mimeType = "application/pdf"
                    )
                    if (destDocUri != null && pdfRepository.copy(tempUri, destDocUri)) destDocUri else null
                }
            } else {
                val targetName = resolveUniqueName(outputDirectoryUriString, originalName, cachedDirNames)
                val destDocUri = pdfRepository.createDocumentInDirectory(
                    directoryUriString = outputDirectoryUriString,
                    displayName = targetName,
                    mimeType = "application/pdf"
                )
                if (destDocUri != null && pdfRepository.copy(tempUri, destDocUri)) {
                    cachedDirNames?.add(targetName.lowercase())
                    destDocUri
                } else {
                    null
                }
            }
        }
    }

    private suspend fun processBatch(
        inputUriStrings: List<String>,
        passwordValue: String,
        onProgress: (current: Int, total: Int) -> Unit,
        commitDecrypted: suspend (tempUri: String, inputUri: String) -> String?
    ): BatchResult = withContext(ioDispatcher) {
        var successCount = 0
        var notEncryptedCount = 0
        var wrongPasswordCount = 0
        var unsupportedCount = 0
        var errorCount = 0
        var cancelledCount = 0
        var lastUri: String? = null
        val failedRecords = mutableListOf<FailedFileRecord>()

        val vaultPasswords = passwordRepository.getAllDecryptedPasswords()
        var lastMatchedVaultId: Int? = null

        try {
            for ((index, inputUri) in inputUriStrings.withIndex()) {
                currentCoroutineContext().ensureActive()
                var tempUri: String? = null
                try {
                    val orderedVault = if (lastMatchedVaultId != null && vaultPasswords.size > 1) {
                        val hit = vaultPasswords.firstOrNull { it.id == lastMatchedVaultId }
                        if (hit != null) listOf(hit) + vaultPasswords.filter { it.id != lastMatchedVaultId } else vaultPasswords
                    } else {
                        vaultPasswords
                    }

                    tempUri = pdfRepository.createTempFile("decrypted_${System.currentTimeMillis()}_$index", ".pdf")
                    val (status, matchedId) = tryDecrypt(inputUri, tempUri, passwordValue, orderedVault)
                    if (matchedId != null) lastMatchedVaultId = matchedId

                    when (status) {
                        DecryptStatus.SUCCESS -> {
                            val committedUri = commitDecrypted(tempUri, inputUri)
                            if (committedUri != null) {
                                lastUri = committedUri
                                successCount++
                            } else {
                                errorCount++
                                failedRecords.add(
                                    FailedFileRecord(inputUri, pdfRepository.getFileName(inputUri), DecryptStatus.ERROR, "Failed to write decrypted output")
                                )
                            }
                        }
                        DecryptStatus.NOT_ENCRYPTED -> {
                            notEncryptedCount++
                            failedRecords.add(FailedFileRecord(inputUri, pdfRepository.getFileName(inputUri), DecryptStatus.NOT_ENCRYPTED, "Not encrypted"))
                        }
                        DecryptStatus.WRONG_PASSWORD -> {
                            wrongPasswordCount++
                            failedRecords.add(FailedFileRecord(inputUri, pdfRepository.getFileName(inputUri), DecryptStatus.WRONG_PASSWORD, "Wrong password"))
                        }
                        DecryptStatus.UNSUPPORTED_ENCRYPTION -> {
                            unsupportedCount++
                            failedRecords.add(FailedFileRecord(inputUri, pdfRepository.getFileName(inputUri), DecryptStatus.UNSUPPORTED_ENCRYPTION, "Unsupported encryption"))
                        }
                        DecryptStatus.ERROR -> {
                            errorCount++
                            failedRecords.add(FailedFileRecord(inputUri, pdfRepository.getFileName(inputUri), DecryptStatus.ERROR, "Error decrypting"))
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    errorCount++
                    failedRecords.add(FailedFileRecord(inputUri, pdfRepository.getFileName(inputUri), DecryptStatus.ERROR, e.message ?: "Unknown error"))
                } finally {
                    if (tempUri != null) {
                        pdfRepository.deleteFile(tempUri)
                    }
                }
                onProgress(index + 1, inputUriStrings.size)
            }
        } catch (_: CancellationException) {
            cancelledCount = inputUriStrings.size - (successCount + notEncryptedCount + wrongPasswordCount + unsupportedCount + errorCount)
        }

        BatchResult(
            successCount = successCount,
            notEncryptedCount = notEncryptedCount,
            wrongPasswordCount = wrongPasswordCount,
            unsupportedCount = unsupportedCount,
            errorCount = errorCount,
            cancelledCount = cancelledCount,
            lastDecryptedUri = lastUri,
            failedFiles = failedRecords
        )
    }

    private suspend fun resolveUniqueName(
        directoryUriString: String,
        originalName: String,
        cachedNamesLower: MutableSet<String>?
    ): String {
        val baseName = originalName.substringBeforeLast(".")
        val extension = if (originalName.contains(".")) ".${originalName.substringAfterLast(".")}" else ""
        var candidateName = originalName
        var counter = 1
        while (
            if (cachedNamesLower != null) cachedNamesLower.contains(candidateName.lowercase())
            else pdfRepository.findDocumentInDirectory(directoryUriString, candidateName) != null
        ) {
            candidateName = "$baseName ($counter)$extension"
            counter++
        }
        return candidateName
    }
}
