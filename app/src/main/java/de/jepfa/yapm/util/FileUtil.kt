package de.jepfa.yapm.util

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import de.jepfa.yapm.R
import de.jepfa.yapm.util.Constants.LOG_PREFIX
import java.io.*


/**
 * Utils to work with files.
 *
 * @author Jens Pfahl
 */
object FileUtil {

    private const val MAX_FILE_SIZE_MB = 1024 * 1024 * 50


    /** Checks if external storage is available for read and write  */
    fun isExternalStorageWritable(): Boolean  {
        val state = Environment.getExternalStorageState()
        return Environment.MEDIA_MOUNTED == state
    }

    /** Checks if external storage is available to at least read  */
    fun isExternalStorageReadable(): Boolean  {
        val state = Environment.getExternalStorageState()
        return Environment.MEDIA_MOUNTED == state || Environment.MEDIA_MOUNTED_READ_ONLY == state
    }

    fun openInputStreamFromFile(context: Context, uri: Uri): InputStream? {

        val size = getFileSize(context, uri)?:0
        if (size > MAX_FILE_SIZE_MB) {
            DebugInfo.logException("READFILE", "File too big for $uri")
            return null
        }

        try {
            return context.contentResolver.openInputStream(uri)
        } catch (e: Exception) {
            DebugInfo.logException("READFILE", "Cannot read $uri", e)
            return null
        }

    }

    fun readFile(context: Context, uri: Uri): String? {

        val size = getFileSize(context, uri)?:0
        if (size > MAX_FILE_SIZE_MB) {
            DebugInfo.logException("READFILE", "File too big for $uri")
            return null
        }

        //Read text from file
        val text = StringBuilder()

        try {
            context.contentResolver.openInputStream(uri)?.use { `is` ->
                InputStreamReader(`is`).use { isr ->
                    BufferedReader(isr).use { br ->
                        var line: String?

                        do {
                            line = br.readLine()
                            if (line == null)
                                break
                            text.append(line)
                            text.append('\n')
                        } while (true)
                    }
                }
            }
        } catch (e: Exception) {
            DebugInfo.logException("READFILE", "Cannot read $uri", e)
            return null
        }

        return text.toString()
    }

    fun getFileSize(context: Context, uri: Uri): Long? {
        val fileDescriptor = context.contentResolver.openAssetFileDescriptor(uri, "r")
        val fileSize = fileDescriptor?.length
        fileDescriptor?.close()
        return fileSize
    }


    fun getFileName(context: Context, uri: Uri): String? {
        val fileName: String?
        val cursor = context.contentResolver.query(uri, null, null, null, null)
        cursor?.moveToFirst()
        val idx = cursor?.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx == null || idx == -1) {
            return null
        }
        fileName = cursor.getString(idx)
        cursor.close()

        return fileName
    }

    fun readBinaryFile(context: Context, uri: Uri): ByteArray? {
        try {
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                val buffer = ByteArrayOutputStream()

                var nRead: Int
                val data = ByteArray(16384)

                while (inputStream.read(data, 0, data.size).also { nRead = it } != -1) {
                    buffer.write(data, 0, nRead)
                }

                return buffer.toByteArray()
            }
        } catch (e: Exception) {
            DebugInfo.logException("READFILE", "Cannot read $uri", e)
            return null
        }

        return null
    }

    fun writeFile(context: Context, uri: Uri, content: String): Boolean {

        try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { os ->
                OutputStreamWriter(os).use { osw ->
                    BufferedWriter(osw).use { bw -> bw.write(content) }
                }
            }
        } catch (e: Exception) {
            DebugInfo.logException("READFILE", "Cannot read $uri", e)
            return false
        }

        return true
    }

    fun writeFile(context: Context, uri: Uri, byteStream: ByteArrayOutputStream): Boolean {

        try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { os ->
                byteStream.writeTo(os)
            }
        } catch (e: Exception) {
            DebugInfo.logException("READFILE", "Cannot read $uri", e)
            return false
        }

        return true
    }

    /**
     * Resolves a human-navigable display path for a SAF [DocumentFile].
     * Uses real relative/filesystem paths when exposed by the provider (external storage, raw Downloads),
     * otherwise avoids opaque document IDs by showing "<Provider>: <filename>" (or filename).
     */
    fun getDocumentDisplayName(context: Context, documentFile: DocumentFile): String {
        val uri = documentFile.uri
        val fileName = documentFile.name?.takeIf { it.isNotBlank() }
        val documentId = if (DocumentsContract.isDocumentUri(context, uri)) {
            runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
        } else {
            null
        }
        val providerLabel by lazy { getProviderLabel(context, uri.authority) }

        return formatDocumentDisplayPath(
            scheme = uri.scheme,
            authority = uri.authority,
            uriPath = uri.path,
            documentId = documentId,
            fileName = fileName,
            providerLabelProvider = { providerLabel },
            unknownFallback = context.getString(R.string.unknown),
        )
    }

    internal fun formatDocumentDisplayPath(
        scheme: String?,
        authority: String?,
        uriPath: String?,
        documentId: String?,
        fileName: String?,
        providerLabelProvider: () -> String?,
        unknownFallback: String,
    ): String {
        if (scheme == "file" && !uriPath.isNullOrBlank()) {
            return uriPath
        }

        val resolvedPath = when (authority) {
            "com.android.externalstorage.documents" -> {
                resolveExternalStoragePath(documentId ?: uriPath?.substringAfterLast('/'), fileName)
            }
            "com.android.providers.downloads.documents" -> {
                val id = documentId ?: uriPath?.substringAfterLast('/')
                if (id != null && id.startsWith("raw:")) {
                    id.removePrefix("raw:").takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }
            else -> null
        }

        if (!resolvedPath.isNullOrBlank()) {
            return appendFileNameIfNeeded(resolvedPath, fileName)
        }

        val providerLabel = providerLabelProvider()?.takeIf { it.isNotBlank() }
        return when {
            providerLabel != null && fileName != null -> "$providerLabel: $fileName"
            fileName != null -> fileName
            providerLabel != null -> providerLabel
            else -> unknownFallback
        }
    }

    private fun resolveExternalStoragePath(idOrSegment: String?, fileName: String?): String? {
        if (idOrSegment.isNullOrBlank()) return null
        val colonIndex = idOrSegment.indexOf(':')
        if (colonIndex < 0) return null

        val volume = idOrSegment.substring(0, colonIndex)
        val relativePath = idOrSegment.substring(colonIndex + 1)
        return when {
            volume.equals("primary", ignoreCase = true) -> relativePath.ifBlank { fileName }
            volume.equals("home", ignoreCase = true) ->
                if (relativePath.isNotBlank()) "Documents/$relativePath" else "Documents"
            relativePath.isNotBlank() -> "$volume/$relativePath"
            else -> volume
        }
    }

    private fun appendFileNameIfNeeded(path: String, fileName: String?): String {
        if (fileName.isNullOrBlank()) return path
        if (path == fileName || path.endsWith("/$fileName")) return path
        return "${path.trimEnd('/')}/$fileName"
    }

    private fun getProviderLabel(context: Context, authority: String?): String? {
        if (authority.isNullOrBlank()) return null
        return try {
            val pm = context.packageManager
            val providerInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveContentProvider(authority, PackageManager.ComponentInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.resolveContentProvider(authority, 0)
            } ?: return null
            providerInfo.loadLabel(pm).toString().takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

}
