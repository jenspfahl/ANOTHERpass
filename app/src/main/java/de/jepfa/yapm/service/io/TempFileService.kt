package de.jepfa.yapm.service.io

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import de.jepfa.yapm.util.DebugInfo
import java.io.File
import de.jepfa.yapm.util.Logger


object TempFileService {


    fun createTempImageContentUri(context: Context, bitmap: Bitmap, baseFileName: String): Uri? {
        try {
            val tempFile = createTempFile(context, "$baseFileName.jpeg")
            val success = FileIOService.bitmapToJpegFile(context.contentResolver, bitmap, tempFile.toUri())
            if (success) {
                return getContentUriFromFile(context, tempFile)
            }
        } catch (e: Exception) {
            DebugInfo.logException("TS", "cannot create file or content uri", e)
        }
        return null
    }

    fun getContentUriFromFile(context: Context, file: File): Uri? {
        try {
            return FileProvider.getUriForFile(context, "de.jepfa.yapm.fileprovider", file)
        } catch (e: Exception) {
            DebugInfo.logException("TS", "cannot create content uri", e)
        }
        return null
    }

    private var vaultTempFile: File? = null
    private const val SHARE_FOLDER = "shares"

    fun createTempFile(context: Context, fileName: String): File {
        val sharesPath = File(context.cacheDir, SHARE_FOLDER)
        sharesPath.mkdir()
        val tempFile = File(sharesPath, fileName)
        tempFile.deleteOnExit()
        return tempFile
    }

    fun clearSharesCache(context: Context) {
        try {
            val sharesPath = File(context.cacheDir, SHARE_FOLDER)
            sharesPath.deleteRecursively()
        } catch (e: Exception) {
            DebugInfo.logException("FS", "cannot clear shares cache", e)
        }
    }

    fun holdVaultBackupFile(tempFile: File) {
        Logger.d("HTTP", "holding ${tempFile.name}")
        vaultTempFile = tempFile
    }

    fun unholdVaultBackupFile(): File? {
        val tempFile = vaultTempFile
        vaultTempFile = null
        Logger.d("HTTP", "unholding ${tempFile?.name}")

        return tempFile
    }

    fun isSupportedImportFileName(fileName: String?): Boolean {
        if (fileName.isNullOrBlank()) {
            return false
        }
        val ext = File(fileName).name.substringAfterLast('.', "").lowercase()
        return ext == "csv" || ext == "kdbx" || ext == "json"
    }

    fun isVaultBackupFileName(fileName: String?): Boolean {
        if (fileName.isNullOrBlank()) {
            return false
        }
        return File(fileName).name.substringAfterLast('.', "").lowercase() == "json"
    }

    fun sanitizeImportFileName(fileName: String?): String {
        val baseName = fileName?.let { File(it).name } ?: ""
        val sanitized = baseName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return if (isSupportedImportFileName(sanitized)) sanitized else "import.csv"
    }

    fun createImportTempFile(context: Context, fileName: String, bytes: ByteArray): File {
        val sharesPath = File(context.cacheDir, SHARE_FOLDER)
        sharesPath.mkdirs()
        val safeName = sanitizeImportFileName(fileName)
        val ext = safeName.substringAfterLast('.', "csv").lowercase()
        val prefix = safeName.substringBeforeLast('.', "import").ifBlank { "import" }
        val tempFile = File.createTempFile("${prefix}_", ".$ext", sharesPath)
        tempFile.deleteOnExit()
        tempFile.writeBytes(bytes)
        return tempFile
    }

    fun isOwnedTempFile(context: Context, file: File): Boolean {
        return try {
            val sharesRoot = File(context.cacheDir, SHARE_FOLDER).canonicalPath + File.separator
            file.canonicalPath.startsWith(sharesRoot)
        } catch (e: Exception) {
            false
        }
    }

    fun deleteOwnedTempFile(context: Context, filePath: String?) {
        if (filePath.isNullOrBlank()) {
            return
        }
        val file = File(filePath)
        if (isOwnedTempFile(context, file) && file.exists()) {
            file.delete()
        }
    }


}