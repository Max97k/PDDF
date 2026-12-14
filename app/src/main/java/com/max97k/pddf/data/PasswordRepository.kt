// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf.data

import com.max97k.pddf.util.CryptoManager
import com.max97k.pddf.util.MemoryUtils
import com.max97k.pddf.util.Result
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

open class PasswordRepository(
    private val passwordDao: PasswordDao,
    private val cryptoManager: CryptoManager = CryptoManager(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : com.max97k.pddf.domain.repository.PasswordRepository {
    override val allPasswords: Flow<Result<List<PasswordEntity>>> = passwordDao.getAllPasswords()
        .map { list ->
            Result.Success(decryptListSafely(list)) as Result<List<PasswordEntity>>
        }
        .catch { e -> emit(Result.Error(e)) }
        .flowOn(ioDispatcher)

    override suspend fun getAllDecryptedPasswords(): List<PasswordEntity> = withContext(ioDispatcher) {
        try {
            decryptListSafely(passwordDao.getAllPasswordsList())
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun decryptListSafely(list: List<PasswordEntity>): List<PasswordEntity> =
        list.mapNotNull { entity ->
            try {
                val chars = cryptoManager.decryptToChars(entity.passwordValue)
                val decrypted = String(chars)
                MemoryUtils.wipe(chars)
                entity.copy(passwordValue = decrypted)
            } catch (_: Exception) {
                null
            }
        }

    override suspend fun insert(password: PasswordEntity): Result<Unit> = withContext(ioDispatcher) {
        try {
            val encryptedPassword = password.usePasswordChars { chars ->
                cryptoManager.encrypt(chars)
            }
            passwordDao.insertPassword(password.copy(passwordValue = encryptedPassword))
            Result.Success(Unit)
        } catch (e: Exception) {
            Result.Error(e)
        }
    }

    override suspend fun insert(name: String, passwordChars: CharArray): Result<Unit> = withContext(ioDispatcher) {
        try {
            val encryptedPassword = cryptoManager.encrypt(passwordChars)
            passwordDao.insertPassword(
                PasswordEntity(
                    name = name.ifBlank { "PDF Password" },
                    passwordValue = encryptedPassword
                )
            )
            Result.Success(Unit)
        } catch (e: Exception) {
            Result.Error(e)
        }
    }

    override suspend fun deleteById(id: Int): Result<Unit> = withContext(ioDispatcher) {
        try {
            passwordDao.deletePasswordById(id)
            Result.Success(Unit)
        } catch (e: Exception) {
            Result.Error(e)
        }
    }

    override suspend fun recordPasswordHit(id: Int): Result<Unit> = withContext(ioDispatcher) {
        try {
            passwordDao.incrementUsage(id, System.currentTimeMillis())
            Result.Success(Unit)
        } catch (e: Exception) {
            Result.Error(e)
        }
    }

    override suspend fun exportEncryptedVault(outputStream: java.io.OutputStream): Result<Unit> = withContext(ioDispatcher) {
        try {
            val list = passwordDao.getAllPasswordsList()
            // To ensure we can wipe plaintext memory effectively and avoid org.json Stub! errors in tests,
            // we'll serialize to a simple CSV-like format using a CharArray manually, without using String or StringBuilder.
            // Format: name|password\n

            // First, calculate total length needed
            var totalLength = 0
            for (entity in list) {
                totalLength += entity.name.length + 1 + entity.passwordValue.length + 1
            }

            val chars = CharArray(totalLength)
            var idx = 0
            for (entity in list) {
                for (c in entity.name) {
                    chars[idx++] = if (c == '|' || c == '\n' || c == '\r') '_' else c
                }
                chars[idx++] = '|'
                entity.usePasswordChars { passChars ->
                    for (c in passChars) {
                        chars[idx++] = c
                    }
                }
                chars[idx++] = '\n'
            }

            val encryptedString = cryptoManager.encrypt(chars)
            com.max97k.pddf.util.MemoryUtils.wipe(chars)

            val bytes = encryptedString.toByteArray(kotlin.text.Charsets.UTF_8)
            outputStream.use { it.write(bytes) }
            Result.Success(Unit)
        } catch (e: Exception) {
            Result.Error(e)
        }
    }

    override suspend fun importEncryptedVault(inputStream: java.io.InputStream): Result<Int> = withContext(ioDispatcher) {
        try {
            val bytes = inputStream.use { it.readBytes() }
            val encryptedString = String(bytes, kotlin.text.Charsets.UTF_8)

            val chars = cryptoManager.decryptToChars(encryptedString)
            var count = 0

            var i = 0
            while (i < chars.size) {
                var sepIdx = i
                while (sepIdx < chars.size && chars[sepIdx] != '|' && chars[sepIdx] != '\n') {
                    sepIdx++
                }
                if (sepIdx >= chars.size || chars[sepIdx] != '|') {
                    // Malformed line without separator — skip to next line
                    i = if (sepIdx < chars.size) sepIdx + 1 else chars.size
                    continue
                }
                var lineEnd = sepIdx + 1
                while (lineEnd < chars.size && chars[lineEnd] != '\n') {
                    lineEnd++
                }

                val nameLen = sepIdx - i
                val passLen = lineEnd - (sepIdx + 1)
                if (nameLen > 0 || passLen > 0) {
                    val nameStr = String(chars, i, nameLen).ifBlank { "PDF Password" }
                    val passChars = chars.copyOfRange(sepIdx + 1, lineEnd)
                    val storedValue = if (passChars.size >= 4 &&
                        passChars[0] == 'E' && passChars[1] == 'N' && passChars[2] == 'C' && passChars[3] == '_'
                    ) {
                        String(passChars)
                    } else {
                        cryptoManager.encrypt(passChars)
                    }
                    MemoryUtils.wipe(passChars)
                    passwordDao.insertPassword(PasswordEntity(name = nameStr, passwordValue = storedValue))
                    count++
                }
                i = if (lineEnd < chars.size) lineEnd + 1 else chars.size
            }

            MemoryUtils.wipe(chars)
            Result.Success(count)
        } catch (e: Exception) {
            Result.Error(e)
        }
    }
}
