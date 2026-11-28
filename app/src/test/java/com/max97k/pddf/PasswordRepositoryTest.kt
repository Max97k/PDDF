// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.max97k.pddf.data.AppDatabase
import com.max97k.pddf.data.PasswordEntity
import com.max97k.pddf.data.PasswordRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PasswordRepositoryTest {

    private lateinit var database: AppDatabase
    private lateinit var repository: PasswordRepository

    @Before
    fun setUp() {
        val keyGen = javax.crypto.KeyGenerator.getInstance("AES")
        keyGen.init(128)
        com.max97k.pddf.util.CryptoManager.testKeyOverride = keyGen.generateKey()

        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PasswordRepository(database.passwordDao(), com.max97k.pddf.util.CryptoManager())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun insertAndGetAllPasswords() = runTest {
        val initialResult = repository.allPasswords.first()
        assertTrue(initialResult is com.max97k.pddf.util.Result.Success && initialResult.data.isEmpty())

        val pass1 = PasswordEntity(id = 1, name = "Bank", passwordValue = "123456", timestamp = 1000L)
        val pass2 = PasswordEntity(id = 2, name = "PDF Pass", passwordValue = "secret", timestamp = 2000L)

        repository.insert(pass1)
        repository.insert(pass2)

        val updatedResult = repository.allPasswords.first()
        assertTrue(updatedResult is com.max97k.pddf.util.Result.Success)
        val updatedPasswords = (updatedResult as com.max97k.pddf.util.Result.Success).data
        assertEquals(2, updatedPasswords.size)
        // Ordered by timestamp desc
        assertEquals("PDF Pass", updatedPasswords[0].name)
        assertEquals("Bank", updatedPasswords[1].name)
    }

    @Test
    fun deletePasswordById() = runTest {
        val pass = PasswordEntity(id = 10, name = "Work", passwordValue = "work123")
        repository.insert(pass)

        var result = repository.allPasswords.first()
        assertTrue(result is com.max97k.pddf.util.Result.Success && (result as com.max97k.pddf.util.Result.Success).data.size == 1)

        repository.deleteById(10)

        result = repository.allPasswords.first()
        assertTrue(result is com.max97k.pddf.util.Result.Success && (result as com.max97k.pddf.util.Result.Success).data.isEmpty())
    }

    @Test
    fun testGetAllDecryptedPasswords_andCustomDispatcher() = runTest {
        val customRepo = PasswordRepository(
            passwordDao = database.passwordDao(),
            cryptoManager = com.max97k.pddf.util.CryptoManager(),
            ioDispatcher = kotlinx.coroutines.Dispatchers.IO
        )
        val pass = PasswordEntity(id = 20, name = "Confidential", passwordValue = "pass999", timestamp = 5000L)
        customRepo.insert(pass)

        val decryptedList = customRepo.getAllDecryptedPasswords()
        assertEquals(1, decryptedList.size)
        assertEquals("Confidential", decryptedList[0].name)
        assertEquals("pass999", decryptedList[0].passwordValue)
    }

    @Test
    fun exportEncryptedVault_success() = runTest {
        val pass = PasswordEntity(id = 1, name = "ExportTest", passwordValue = "export123")
        repository.insert(pass)

        val outputStream = java.io.ByteArrayOutputStream()
        val result = repository.exportEncryptedVault(outputStream)

        assertTrue(result is com.max97k.pddf.util.Result.Success)
        assertTrue(outputStream.toByteArray().isNotEmpty())
    }

    @Test
    fun importEncryptedVault_success() = runTest {
        val pass = PasswordEntity(id = 1, name = "ImportTest", passwordValue = "import123")
        repository.insert(pass)

        val outputStream = java.io.ByteArrayOutputStream()
        repository.exportEncryptedVault(outputStream)

        repository.deleteById(1) // Ensure it's deleted

        val inputStream = java.io.ByteArrayInputStream(outputStream.toByteArray())
        val result = repository.importEncryptedVault(inputStream)

        assertTrue(result is com.max97k.pddf.util.Result.Success)
        assertEquals(1, (result as com.max97k.pddf.util.Result.Success).data)

        val passwords = repository.allPasswords.first()
        assertTrue(passwords is com.max97k.pddf.util.Result.Success)
        val data = (passwords as com.max97k.pddf.util.Result.Success).data
        assertEquals(1, data.size)
        assertEquals("ImportTest", data[0].name)
        assertEquals("import123", data[0].passwordValue)
    }

    @Test
    fun importEncryptedVault_failure() = runTest {
        val randomBytes = "ENC_invalid data".toByteArray(kotlin.text.Charsets.UTF_8)
        val inputStream = java.io.ByteArrayInputStream(randomBytes)
        val result = repository.importEncryptedVault(inputStream)

        assertTrue(result is com.max97k.pddf.util.Result.Error)
    }
}
