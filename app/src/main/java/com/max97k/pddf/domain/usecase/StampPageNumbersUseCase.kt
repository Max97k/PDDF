// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf.domain.usecase

import com.max97k.pddf.di.IoDispatcher
import com.max97k.pddf.domain.repository.PdfRepository
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

class StampPageNumbersUseCase(
    private val pdfRepository: PdfRepository,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun stamp(
        sourceUri: String,
        destUri: String,
        format: String,
        position: String,
        fontSize: Float,
        margin: Float,
        passwordValue: String = ""
    ): Boolean = withContext(ioDispatcher) {
        val inputStream = pdfRepository.openSafeInputStream(sourceUri) ?: return@withContext false
        var tempPath: String? = null
        try {
            val loaded = inputStream.use { input ->
                PDDocument.load(input.buffered(), passwordValue).use { document ->
                    val font = PDType1Font.HELVETICA
                    val totalPages = document.numberOfPages

                    for (i in 0 until totalPages) {
                        val page = document.getPage(i)
                        val pageNum = i + 1

                        val rawText = try {
                            String.format(Locale.US, format, pageNum, totalPages)
                        } catch (_: Exception) {
                            format.replace("%d", pageNum.toString())
                        }
                        val formattedText = rawText.map { ch ->
                            if (ch.code in 0x20..0x7E) ch else '?'
                        }.joinToString("")

                        val textWidth = font.getStringWidth(formattedText) / 1000f * fontSize
                        val mediaBox = page.mediaBox

                        val rotation = ((page.rotation % 360) + 360) % 360
                        val isLandscape = rotation == 90 || rotation == 270
                        val width = if (isLandscape) mediaBox.height else mediaBox.width

                        val x = if (position.equals("bottom-right", ignoreCase = true)) {
                            width - textWidth - margin
                        } else {
                            (width - textWidth) / 2f
                        }
                        val y = margin

                        PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                            cs.beginText()
                            cs.setFont(font, fontSize)
                            when (rotation) {
                                90 -> cs.setTextMatrix(
                                    Matrix.getRotateInstance(Math.toRadians(90.0), mediaBox.upperRightX, mediaBox.lowerLeftY).apply { translate(y, -x) }
                                )
                                180 -> cs.setTextMatrix(
                                    Matrix.getRotateInstance(Math.toRadians(180.0), mediaBox.upperRightX, mediaBox.upperRightY).apply { translate(-x, -y) }
                                )
                                270 -> cs.setTextMatrix(
                                    Matrix.getRotateInstance(Math.toRadians(270.0), mediaBox.lowerLeftX, mediaBox.upperRightY).apply { translate(-y, x) }
                                )
                                else -> cs.newLineAtOffset(x + mediaBox.lowerLeftX, y + mediaBox.lowerLeftY)
                            }
                            cs.showText(formattedText)
                            cs.endText()
                        }
                    }

                    // Save to temp before opening destUri so in-place stamping never truncates source
                    tempPath = pdfRepository.createTempFile("stamp_tmp_", ".pdf")
                    if (tempPath.isNotEmpty()) {
                        val tempOut = pdfRepository.openSafeOutputStream("file://$tempPath")
                        if (tempOut != null) {
                            tempOut.use { document.save(it) }
                            true
                        } else {
                            val directOut = pdfRepository.openSafeOutputStream(destUri) ?: return@use false
                            directOut.use { document.save(it) }
                            return@withContext true
                        }
                    } else {
                        val directOut = pdfRepository.openSafeOutputStream(destUri) ?: return@use false
                        directOut.use { document.save(it) }
                        return@withContext true
                    }
                }
            }
            if (!loaded || tempPath == null) return@withContext false
            pdfRepository.copy("file://$tempPath", destUri)
        } catch (_: Exception) {
            false
        } finally {
            tempPath?.let { pdfRepository.deleteFile(it) }
        }
    }
}
