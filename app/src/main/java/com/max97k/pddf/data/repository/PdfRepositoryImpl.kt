// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.max97k.pddf.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import android.system.Os
import androidx.core.content.FileProvider
import com.max97k.pddf.DecryptStatus
import com.max97k.pddf.PdfMetadata
import com.max97k.pddf.SignatureInfo
import com.max97k.pddf.di.IoDispatcher
import com.max97k.pddf.domain.repository.PdfEncryptionCheck
import com.max97k.pddf.domain.repository.PdfRepository
import com.max97k.pddf.domain.usecase.AnalyzePdfFontsUseCase
import com.max97k.pddf.domain.usecase.PdfAttachment
import com.max97k.pddf.feature.viewer.OutlineItem
import com.max97k.pddf.util.FileUtils
import com.max97k.pddf.util.MemoryUtils
import com.max97k.pddf.util.PageRangeParser
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDNameTreeNode
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.bouncycastle.util.Selector
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
open class PdfRepositoryImpl @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val analyzePdfFontsUseCase: AnalyzePdfFontsUseCase = AnalyzePdfFontsUseCase()
) : PdfRepository {

    companion object {
        private const val IN_MEMORY_BATCH_LIMIT_BYTES = 25L * 1024L * 1024L
        private const val MAX_ZIP_BOMB_EXPANSION = 100L
        private const val MAX_ZIP_BOMB_DECODED_BYTES = 100L * 1024L * 1024L
        private const val MAX_SIG_VERIFY_BYTES = 50L * 1024L * 1024L
    }

    private fun parseUri(uriString: String): Uri = when {
        uriString.startsWith("content://") || uriString.startsWith("file:///") -> Uri.parse(uriString)
        uriString.startsWith("file://") -> Uri.fromFile(File(uriString.removePrefix("file://")))
        else -> Uri.fromFile(File(uriString))
    }

    private fun isUnsupportedCryptoError(msg: String): Boolean =
        msg.contains("security handler") ||
            msg.contains("cryptfilter") ||
            msg.contains("certificate") ||
            msg.contains("public key") ||
            msg.contains("unsupported") ||
            msg.contains("filter") ||
            msg.contains("drm") ||
            msg.contains("algorithm")

    private fun isPasswordError(e: Exception): Boolean {
        if (e is InvalidPasswordException) return true
        val msg = e.message?.lowercase() ?: return false
        return msg.contains("password") || msg.contains("incorrect password") || msg.contains("password is required")
    }

    private fun loadDocument(
        sourceUri: String,
        password: String? = null,
        fileSizeBytes: Long = FileUtils.getFileSize(context, parseUri(sourceUri))
    ): PDDocument? {
        val memSetting = MemoryUtils.getOptimalMemorySetting(fileSizeBytes)
        return try {
            openSafeInputStream(sourceUri)?.use { input ->
                if (password != null) PDDocument.load(input.buffered(), password, memSetting)
                else PDDocument.load(input.buffered(), memSetting)
            }
        } catch (e: Exception) {
            if (e.message?.contains("xref", ignoreCase = true) == true) {
                openSafeInputStream(sourceUri)?.use { fallback ->
                    val mainMem = MemoryUsageSetting.setupMainMemoryOnly()
                    if (password != null) PDDocument.load(fallback.buffered(), password, mainMem)
                    else PDDocument.load(fallback.buffered(), mainMem)
                }
            } else {
                throw e
            }
        }
    }

    private fun loadDocumentFromSource(
        cachedBytes: ByteArray?,
        cachedFile: File?,
        password: String,
        memSetting: MemoryUsageSetting
    ): PDDocument = when {
        cachedBytes != null -> PDDocument.load(ByteArrayInputStream(cachedBytes), password, memSetting)
        cachedFile != null -> PDDocument.load(cachedFile, password, memSetting)
        else -> throw IOException("No source available")
    }

    private inline fun saveAtomically(
        destUri: String,
        tempPrefix: String,
        writeAction: (OutputStream) -> Unit
    ): Boolean {
        val tempFile = File.createTempFile(tempPrefix, ".pdf", context.cacheDir).apply { deleteOnExit() }
        return try {
            tempFile.outputStream().buffered().use { writeAction(it) }
            atomicReplace(tempFile, destUri)
        } finally {
            if (tempFile.exists()) {
                FileUtils.secureDelete(tempFile)
            }
        }
    }

    override suspend fun checkEncryption(sourceUri: String): PdfEncryptionCheck = withContext(ioDispatcher) {
        try {
            val doc = loadDocument(sourceUri)
                ?: return@withContext PdfEncryptionCheck.Error("Unable to open file stream")
            var isEncrypted = false
            doc.use {
                sanitizePdf(it)
                isEncrypted = it.isEncrypted
            }
            if (isEncrypted) PdfEncryptionCheck.Encrypted else PdfEncryptionCheck.NotEncrypted
        } catch (e: Exception) {
            val msg = e.message?.lowercase() ?: ""
            when {
                isPasswordError(e) -> PdfEncryptionCheck.Encrypted
                isUnsupportedCryptoError(msg) -> PdfEncryptionCheck.Error("Unsupported encryption/DRM")
                else -> PdfEncryptionCheck.Error("Corrupted PDF header or file")
            }
        }
    }

    override suspend fun decrypt(
        sourceUri: String,
        destUri: String,
        passwordChars: CharArray
    ): DecryptStatus = withContext(ioDispatcher) {
        decrypt(sourceUri, destUri, String(passwordChars))
    }

    override suspend fun decrypt(
        sourceUri: String,
        destUri: String,
        passwordValue: String
    ): DecryptStatus = withContext(ioDispatcher) {
        val fileSizeBytes = FileUtils.getFileSize(context, parseUri(sourceUri))
        val candidates = if (passwordValue != passwordValue.uppercase()) {
            listOf(passwordValue, passwordValue.uppercase())
        } else {
            listOf(passwordValue)
        }

        var lastPasswordException: Exception? = null
        for (pwd in candidates) {
            try {
                val doc = loadDocument(sourceUri, password = pwd, fileSizeBytes = fileSizeBytes)
                    ?: return@withContext DecryptStatus.ERROR
                doc.use { document ->
                    sanitizePdf(document)
                    if (!document.isEncrypted) {
                        val copied = copy(sourceUri, destUri)
                        return@withContext if (copied) DecryptStatus.NOT_ENCRYPTED else DecryptStatus.ERROR
                    }
                    document.setAllSecurityToBeRemoved(true)
                    val saved = saveAtomically(destUri, "decrypt_tmp_") { document.save(it) }
                    return@withContext if (saved) DecryptStatus.SUCCESS else DecryptStatus.ERROR
                }
            } catch (e: Exception) {
                if (isPasswordError(e)) {
                    lastPasswordException = e
                    continue
                }
                val msg = e.message?.lowercase() ?: ""
                return@withContext if (isUnsupportedCryptoError(msg)) {
                    DecryptStatus.UNSUPPORTED_ENCRYPTION
                } else {
                    DecryptStatus.ERROR
                }
            }
        }

        if (lastPasswordException != null) DecryptStatus.WRONG_PASSWORD else DecryptStatus.ERROR
    }

    override suspend fun decryptWithCandidates(
        sourceUri: String,
        destUri: String,
        candidates: List<CharArray>
    ): Pair<DecryptStatus, Int> = withContext(ioDispatcher) {
        if (candidates.isEmpty()) return@withContext DecryptStatus.WRONG_PASSWORD to -1

        val fileSizeBytes = FileUtils.getFileSize(context, parseUri(sourceUri))
        val memSetting = MemoryUtils.getOptimalMemorySetting(fileSizeBytes)
        var cachedBytes: ByteArray? = null
        var cachedFile: File? = null

        try {
            val input = openSafeInputStream(sourceUri) ?: return@withContext DecryptStatus.ERROR to -1
            if (fileSizeBytes in 0..IN_MEMORY_BATCH_LIMIT_BYTES) {
                cachedBytes = input.use { it.readBytes() }
            } else {
                cachedFile = File.createTempFile("batch_src_", ".pdf", context.cacheDir)
                input.use { src ->
                    cachedFile!!.outputStream().buffered().use { dst -> src.copyTo(dst) }
                }
            }

            for ((candidateIndex, chars) in candidates.withIndex()) {
                ensureActive()
                val rawPwd = String(chars)
                val variants = if (rawPwd != rawPwd.uppercase()) listOf(rawPwd, rawPwd.uppercase()) else listOf(rawPwd)
                for (pwd in variants) {
                    try {
                        loadDocumentFromSource(cachedBytes, cachedFile, pwd, memSetting).use { document ->
                            sanitizePdf(document)
                            if (!document.isEncrypted) {
                                val copied = copy(sourceUri, destUri)
                                return@withContext (if (copied) DecryptStatus.NOT_ENCRYPTED else DecryptStatus.ERROR) to -1
                            }
                            document.setAllSecurityToBeRemoved(true)
                            val saved = saveAtomically(destUri, "decrypt_tmp_") { document.save(it) }
                            return@withContext (if (saved) DecryptStatus.SUCCESS else DecryptStatus.ERROR) to candidateIndex
                        }
                    } catch (e: Exception) {
                        if (isPasswordError(e)) continue
                        val msg = e.message?.lowercase() ?: ""
                        val status = if (isUnsupportedCryptoError(msg)) DecryptStatus.UNSUPPORTED_ENCRYPTION else DecryptStatus.ERROR
                        return@withContext status to -1
                    }
                }
            }
            DecryptStatus.WRONG_PASSWORD to -1
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            DecryptStatus.ERROR to -1
        } finally {
            cachedBytes?.fill(0)
            cachedFile?.let { if (it.exists()) FileUtils.secureDelete(it) }
        }
    }

    private fun atomicReplace(sourceFile: File, targetUriString: String): Boolean {
        return try {
            val targetUri = parseUri(targetUriString)
            if (targetUri.scheme != "file") {
                try {
                    context.contentResolver.openFileDescriptor(targetUri, "rw")?.use { pfd ->
                        Os.ftruncate(pfd.fileDescriptor, 0)
                    }
                } catch (_: Exception) {}
            }
            openSafeOutputStream(targetUriString)?.use { outputStream ->
                sourceFile.inputStream().use { it.copyTo(outputStream) }
                true
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun getOutline(
        sourceUri: String,
        passwordValue: String
    ): List<OutlineItem> = withContext(ioDispatcher) {
        val result = mutableListOf<OutlineItem>()
        try {
            loadDocument(sourceUri, password = passwordValue)?.use { document ->
                val documentOutline = document.documentCatalog.documentOutline ?: return@use
                val pageIndexMap = HashMap<COSDictionary, Int>(document.numberOfPages)
                for (i in 0 until document.numberOfPages) {
                    pageIndexMap[document.getPage(i).cosObject] = i
                }

                fun traverse(item: PDOutlineItem): OutlineItem {
                    val pageIndex = try {
                        item.findDestinationPage(document)?.let { pageIndexMap[it.cosObject] } ?: -1
                    } catch (_: Exception) {
                        -1
                    }
                    val children = mutableListOf<OutlineItem>()
                    var child = item.firstChild
                    while (child != null) {
                        children.add(traverse(child))
                        child = child.nextSibling
                    }
                    return OutlineItem(
                        title = item.title ?: "Untitled",
                        pageIndex = pageIndex,
                        children = children
                    )
                }

                var current = documentOutline.firstChild
                while (current != null) {
                    result.add(traverse(current))
                    current = current.nextSibling
                }
            }
        } catch (_: Exception) {}
        result
    }

    override suspend fun reEncrypt(
        sourceUri: String,
        destUri: String,
        newPasswordChars: CharArray,
        keyLength: Int
    ): Result<Unit> = withContext(ioDispatcher) {
        try {
            val doc = loadDocument(sourceUri)
                ?: return@withContext Result.failure(Exception("Unable to open source stream: $sourceUri"))
            val saved = doc.use { document ->
                val spp = StandardProtectionPolicy(String(newPasswordChars), String(newPasswordChars), AccessPermission()).apply {
                    encryptionKeyLength = keyLength
                }
                document.protect(spp)
                saveAtomically(destUri, "reencrypt_tmp_") { document.save(it) }
            }
            if (saved) Result.success(Unit)
            else Result.failure(Exception("Failed to write to destination: $destUri"))
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            MemoryUtils.wipe(newPasswordChars)
        }
    }

    override suspend fun extractMetadata(
        sourceUri: String,
        passwordValue: String
    ): PdfMetadata? = withContext(ioDispatcher) {
        val uri = parseUri(sourceUri)
        val fileSizeBytes = FileUtils.getFileSize(context, uri)
        val sizeMb = if (fileSizeBytes > 0) fileSizeBytes.toDouble() / (1024 * 1024) else 0.0

        try {
            val doc = loadDocument(sourceUri, password = passwordValue, fileSizeBytes = fileSizeBytes)
                ?: return@withContext null
            doc.use {
                sanitizePdf(it)
                val info = it.documentInformation
                val enc = it.encryption
                val encMethod = when {
                    enc != null -> "${enc.filter} ${enc.length}-bit"
                    it.isEncrypted -> "Standard Encrypted"
                    else -> "None"
                }
                val perm = it.currentAccessPermission

                val signatures = extractSignatures(it, sourceUri, fileSizeBytes)
                val attachments = extractAttachmentMetadata(it)
                val fontDiagnostics = analyzePdfFontsUseCase.analyze(it)

                PdfMetadata(
                    title = info?.title ?: "Unknown",
                    author = info?.author ?: "Unknown",
                    pageCount = it.numberOfPages,
                    fileSizeMb = sizeMb,
                    pdfVersion = it.version.toString(),
                    encryptionMethod = encMethod,
                    canPrint = perm?.canPrint() ?: true,
                    canCopy = perm?.canExtractContent() ?: true,
                    signatures = signatures,
                    attachments = attachments,
                    fonts = fontDiagnostics.fonts,
                    hasMissingNonEmbeddedSystemFonts = fontDiagnostics.hasMissingNonEmbeddedSystemFonts,
                    version = it.version
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractSignatures(doc: PDDocument, sourceUri: String, fileSizeBytes: Long): List<SignatureInfo> {
        val signatures = mutableListOf<SignatureInfo>()
        try {
            val sigDicts = doc.signatureDictionaries
            if (sigDicts.isEmpty()) return signatures
            val signedFileBytes = if (fileSizeBytes <= MAX_SIG_VERIFY_BYTES) {
                openSafeInputStream(sourceUri)?.use { it.readBytes() }
            } else null
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

            for (sig in sigDicts) {
                var isValid = false
                var certSubject = "Unknown"
                var certIssuer = "Unknown"
                try {
                    val contents = sig.contents
                    val signedContent = signedFileBytes?.let { sig.getSignedContent(it) }
                    if (contents != null && signedContent != null) {
                        val cms = CMSSignedData(CMSProcessableByteArray(signedContent), contents)
                        val certificates = cms.certificates
                        val certFactory = CertificateFactory.getInstance("X.509")
                        for (signer in cms.signerInfos.signers) {
                            @Suppress("UNCHECKED_CAST")
                            val selector = signer.sid as? Selector<X509CertificateHolder>
                            val matches = if (selector != null) certificates.getMatches(selector) else certificates.getMatches(null)
                            for (holder in matches) {
                                val x509Holder = holder as? X509CertificateHolder ?: continue
                                val cert = certFactory.generateCertificate(ByteArrayInputStream(x509Holder.encoded)) as X509Certificate
                                certSubject = cert.subjectDN?.name ?: "Unknown"
                                certIssuer = cert.issuerDN?.name ?: "Unknown"
                                if (signer.verify(JcaSimpleSignerInfoVerifierBuilder().build(cert))) {
                                    isValid = true
                                    break
                                }
                            }
                            if (isValid) break
                        }
                    }
                } catch (_: Exception) {}

                signatures.add(
                    SignatureInfo(
                        signerName = sig.name ?: "Unknown",
                        signingDate = sig.signDate?.let { sdf.format(it.time) } ?: "Unknown",
                        reason = sig.reason ?: "Unknown",
                        location = sig.location ?: "Unknown",
                        isValid = isValid,
                        certificateSubject = certSubject,
                        certificateIssuer = certIssuer
                    )
                )
            }
        } catch (_: Exception) {}
        return signatures
    }

    private fun extractAttachmentMetadata(doc: PDDocument): List<PdfAttachment> {
        val attachments = mutableListOf<PdfAttachment>()
        try {
            val embeddedFiles = doc.documentCatalog.names?.embeddedFiles ?: return attachments
            val namesMap = mutableMapOf<String, Any>()
            fun collect(node: PDNameTreeNode<*>) {
                node.names?.let { namesMap.putAll(it) }
                node.kids?.forEach { collect(it) }
            }
            collect(embeddedFiles)
            for ((name, fs) in namesMap) {
                if (fs is PDComplexFileSpecification) {
                    val ef = fs.embeddedFile ?: continue
                    attachments.add(PdfAttachment(fs.filename ?: name, ef.size.toLong(), ef.subtype ?: "application/octet-stream"))
                }
            }
        } catch (_: Exception) {}
        return attachments
    }

    override suspend fun copy(sourceUri: String, destUri: String): Boolean = withContext(ioDispatcher) {
        try {
            if (sourceUri == destUri) {
                return@withContext openSafeInputStream(sourceUri)?.use { true } ?: false
            }
            val src = openSafeInputStream(sourceUri) ?: return@withContext false
            val dst = openSafeOutputStream(destUri) ?: run {
                src.close()
                return@withContext false
            }
            src.use { input ->
                dst.buffered().use { output -> input.copyTo(output) }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun createTempFile(prefix: String, suffix: String): String = withContext(ioDispatcher) {
        File.createTempFile(prefix, suffix, context.cacheDir).apply { deleteOnExit() }.absolutePath
    }

    override suspend fun addWatermark(
        sourceUri: String,
        destUri: String,
        text: String,
        opacity: Float,
        fontSize: Float
    ): Boolean = withContext(ioDispatcher) {
        try {
            val doc = loadDocument(sourceUri) ?: return@withContext false
            doc.use { document ->
                val font = PDType1Font.HELVETICA_BOLD
                val safeText = text.map { if (it.code in 0x20..0x7E) it else '?' }.joinToString("")
                val gs = PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = opacity }
                val stringWidth = font.getStringWidth(safeText) / 1000f * fontSize

                for (page in document.pages) {
                    PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                        cs.setFont(font, fontSize)
                        cs.setGraphicsStateParameters(gs)
                        cs.setNonStrokingColor(0.5f, 0.5f, 0.5f)
                        val mediaBox = page.mediaBox
                        val cx = mediaBox.lowerLeftX + mediaBox.width / 2f
                        val cy = mediaBox.lowerLeftY + mediaBox.height / 2f
                        cs.transform(Matrix.getRotateInstance(Math.toRadians(45.0), cx, cy))
                        cs.beginText()
                        cs.newLineAtOffset(-stringWidth / 2f, 0f)
                        cs.showText(safeText)
                        cs.endText()
                    }
                }
                saveAtomically(destUri, "watermark_tmp_") { document.save(it) }
            }
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun getShareableUri(fileUri: String): String = withContext(ioDispatcher) {
        if (fileUri.startsWith("content://")) return@withContext fileUri
        val file = resolveLocalFile(fileUri)
        try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file).toString()
        } catch (_: Exception) {
            Uri.fromFile(file).toString()
        }
    }

    override suspend fun deleteFile(filePathOrUri: String): Boolean = withContext(ioDispatcher) {
        if (filePathOrUri.startsWith("content://")) {
            return@withContext try {
                context.contentResolver.delete(Uri.parse(filePathOrUri), null, null) > 0
            } catch (_: Exception) {
                false
            }
        }
        val file = resolveLocalFile(filePathOrUri)
        if (file.exists()) {
            FileUtils.secureDelete(file)
            true
        } else false
    }

    private fun resolveLocalFile(uriOrPath: String): File =
        if (uriOrPath.startsWith("file://")) File(parseUri(uriOrPath).path ?: uriOrPath) else File(uriOrPath)

    override suspend fun getFileName(uriString: String): String = withContext(ioDispatcher) {
        FileUtils.getFileName(context, parseUri(uriString))
    }

    override suspend fun extractPages(
        sourceUri: String,
        destUri: String,
        pageRange: String
    ): kotlin.Result<Int> = withContext(ioDispatcher) {
        try {
            val sourceDoc = loadDocument(sourceUri)
                ?: return@withContext kotlin.Result.failure(Exception("Cannot open source file"))
            sourceDoc.use { src ->
                val pagesToExtract = PageRangeParser.parse(pageRange, src.numberOfPages)
                if (pagesToExtract.isEmpty()) {
                    return@withContext kotlin.Result.failure(IllegalArgumentException("Invalid or empty page range"))
                }
                PDDocument().use { destDoc ->
                    for (pageNum in pagesToExtract) {
                        destDoc.importPage(src.getPage(pageNum - 1))
                    }
                    val saved = saveAtomically(destUri, "extract_tmp_") { destDoc.save(it) }
                    if (saved) kotlin.Result.success(pagesToExtract.size)
                    else kotlin.Result.failure(Exception("Cannot open destination file"))
                }
            }
        } catch (e: Exception) {
            kotlin.Result.failure(e)
        }
    }

    override suspend fun createDocumentInDirectory(
        directoryUriString: String,
        displayName: String,
        mimeType: String
    ): String? = withContext(ioDispatcher) {
        try {
            val treeUri = parseUri(directoryUriString)
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            DocumentsContract.createDocument(context.contentResolver, parentDocUri, mimeType, displayName)?.toString()
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun findDocumentInDirectory(
        directoryUriString: String,
        displayName: String
    ): String? = withContext(ioDispatcher) {
        try {
            FileUtils.findChildUriInTree(context, parseUri(directoryUriString), displayName)?.toString()
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun listDocumentNamesInDirectory(directoryUriString: String): Set<String>? = withContext(ioDispatcher) {
        FileUtils.listDocumentNamesInTree(context, parseUri(directoryUriString))
    }

    override suspend fun deleteDocumentInDirectory(
        directoryUriString: String,
        displayName: String
    ): Boolean = withContext(ioDispatcher) {
        try {
            val childUri = FileUtils.findChildUriInTree(context, parseUri(directoryUriString), displayName)
            if (childUri != null) DocumentsContract.deleteDocument(context.contentResolver, childUri) else false
        } catch (_: Exception) {
            false
        }
    }

    internal fun sanitizePdf(document: PDDocument) {
        val catalog = document.documentCatalog?.cosObject
        if (catalog != null) {
            catalog.removeItem(COSName.getPDFName("JS"))
            catalog.removeItem(COSName.getPDFName("JavaScript"))
            catalog.removeItem(COSName.getPDFName("Launch"))
            catalog.removeItem(COSName.getPDFName("EmbeddedFiles"))
        }

        for (page in document.pages) {
            val annotations = page.annotations ?: continue
            for (annotation in annotations) {
                annotation.cosObject.removeItem(COSName.A)
                annotation.cosObject.removeItem(COSName.AA)
            }
        }

        // Defend against decompression bombs (Zip Bombs) by inspecting resolved COSStream objects
        for (cosObj in document.document.objects) {
            val stream = cosObj.`object` as? COSStream ?: continue
            val filters = stream.filters
            if (filters != null && filters.toString().contains("FlateDecode")) {
                val rawLength = stream.length
                val decodedLength = stream.getLong(COSName.DL)
                if (decodedLength > MAX_ZIP_BOMB_DECODED_BYTES) {
                    throw IOException("Stream exceeded maximum allowed decoded size (Zip Bomb Protection)")
                }
                if (decodedLength > 0 && rawLength > 0 && (decodedLength / rawLength) > MAX_ZIP_BOMB_EXPANSION) {
                    throw IOException("Stream exceeded maximum allowed decoded expansion factor (Zip Bomb Protection)")
                }
            }
        }
    }

    override fun openSafeInputStream(uriString: String): InputStream? {
        val uri = parseUri(uriString)
        return try {
            context.contentResolver.openInputStream(uri)
        } catch (_: Exception) {
            try {
                val isWindowsFile = uri.scheme == "file" && uri.authority != null && uri.path != null &&
                    uri.authority!!.matches(Regex("[a-zA-Z]:.*"))
                when {
                    isWindowsFile -> File("${uri.authority}${uri.path}").takeIf { it.exists() }?.let(::FileInputStream)
                    uri.scheme == "file" && uri.path != null -> FileInputStream(File(uri.path!!))
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    override suspend fun rotatePages(
        sourceUri: String,
        destUri: String,
        pageIndices: List<Int>?,
        rotationDegrees: Int
    ): Boolean = withContext(ioDispatcher) {
        try {
            val doc = loadDocument(sourceUri) ?: return@withContext false
            doc.use { document ->
                val targets = pageIndices ?: (0 until document.numberOfPages).toList()
                for (index in targets) {
                    if (index in 0 until document.numberOfPages) {
                        val page = document.getPage(index)
                        val normalized = ((page.rotation + rotationDegrees) % 360 + 360) % 360
                        page.rotation = normalized
                    }
                }
                saveAtomically(destUri, "rotate_tmp_") { document.save(it) }
            }
        } catch (_: Exception) {
            false
        }
    }

    override fun openSafeOutputStream(uriString: String): OutputStream? {
        val uri = parseUri(uriString)
        return try {
            val isWindowsFile = uri.scheme == "file" && uri.authority != null && uri.path != null &&
                uri.authority!!.matches(Regex("[a-zA-Z]:.*"))
            when {
                isWindowsFile -> FileOutputStream(File("${uri.authority}${uri.path}"))
                uri.scheme == "file" && uri.path != null -> FileOutputStream(File(uri.path!!))
                else -> context.contentResolver.openOutputStream(uri, "wt")
            }
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun packageToZip(
        fileUris: List<String>,
        outputZipUri: String,
        onProgress: (Int, Int) -> Unit
    ): Boolean = withContext(ioDispatcher) {
        try {
            val total = fileUris.size
            val outStream = openSafeOutputStream(outputZipUri) ?: return@withContext false
            val usedEntryNames = mutableSetOf<String>()
            ZipOutputStream(outStream).use { zos ->
                val buffer = ByteArray(8192)
                fileUris.forEachIndexed { index, uriString ->
                    ensureActive()
                    openSafeInputStream(uriString)?.use { fis ->
                        val rawName = getFileName(uriString)
                        val entryName = deduplicateZipEntryName(rawName, usedEntryNames)
                        zos.putNextEntry(ZipEntry(entryName))
                        var length: Int
                        while (fis.read(buffer).also { length = it } > 0) {
                            zos.write(buffer, 0, length)
                        }
                        zos.closeEntry()
                    }
                    onProgress(index + 1, total)
                }
            }
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            false
        }
    }

    private fun deduplicateZipEntryName(rawName: String, usedLower: MutableSet<String>): String {
        val safeName = rawName.ifBlank { "document.pdf" }
        if (usedLower.add(safeName.lowercase())) return safeName
        val dot = safeName.lastIndexOf('.')
        val stem = if (dot > 0) safeName.substring(0, dot) else safeName
        val ext = if (dot > 0) safeName.substring(dot) else ""
        var counter = 1
        while (true) {
            val candidate = "$stem ($counter)$ext"
            if (usedLower.add(candidate.lowercase())) return candidate
            counter++
        }
    }

    override suspend fun extractPageText(sourceUri: String, page: Int): String? = withContext(ioDispatcher) {
        try {
            loadDocument(sourceUri)?.use { doc ->
                val stripper = PDFTextStripper().apply {
                    startPage = page
                    endPage = page
                }
                stripper.getText(doc)
            }
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun extractAllPagesText(sourceUri: String): List<String>? = withContext(ioDispatcher) {
        try {
            loadDocument(sourceUri)?.use { doc ->
                val stripper = PDFTextStripper()
                (1..doc.numberOfPages).map { pageNum ->
                    ensureActive()
                    stripper.startPage = pageNum
                    stripper.endPage = pageNum
                    stripper.getText(doc)
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
    }

    override suspend fun getPageCount(sourceUri: String): Int = withContext(ioDispatcher) {
        try {
            loadDocument(sourceUri)?.use { it.numberOfPages } ?: 0
        } catch (_: Exception) {
            0
        }
    }
}
