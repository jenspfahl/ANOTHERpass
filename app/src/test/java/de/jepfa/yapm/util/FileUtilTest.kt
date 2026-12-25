package de.jepfa.yapm.util

import org.junit.Assert.assertEquals
import org.junit.Test

class FileUtilTest {

    @Test
    fun testFormatDocumentDisplayPath_fileUri() {
        val result = FileUtil.formatDocumentDisplayPath(
            scheme = "file",
            authority = null,
            uriPath = "/storage/emulated/0/Documents/backup.json",
            documentId = null,
            fileName = "backup.json",
            providerLabelProvider = { null },
            unknownFallback = "Unknown",
        )
        assertEquals("/storage/emulated/0/Documents/backup.json", result)
    }

    @Test
    fun testFormatDocumentDisplayPath_externalStoragePrimary() {
        val result = FileUtil.formatDocumentDisplayPath(
            scheme = "content",
            authority = "com.android.externalstorage.documents",
            uriPath = "/document/primary:Documents/anotherpass.json",
            documentId = "primary:Documents/anotherpass.json",
            fileName = "anotherpass.json",
            providerLabelProvider = { "Internal shared storage" },
            unknownFallback = "Unknown",
        )
        assertEquals("Documents/anotherpass.json", result)
    }

    @Test
    fun testFormatDocumentDisplayPath_externalStorageHome() {
        val result = FileUtil.formatDocumentDisplayPath(
            scheme = "content",
            authority = "com.android.externalstorage.documents",
            uriPath = "/document/home:Backups/anotherpass.json",
            documentId = "home:Backups/anotherpass.json",
            fileName = "anotherpass.json",
            providerLabelProvider = { "Internal shared storage" },
            unknownFallback = "Unknown",
        )
        assertEquals("Documents/Backups/anotherpass.json", result)
    }

    @Test
    fun testFormatDocumentDisplayPath_externalStorageSdVolume() {
        val result = FileUtil.formatDocumentDisplayPath(
            scheme = "content",
            authority = "com.android.externalstorage.documents",
            uriPath = "/document/1A2B-3C4D:Vault/anotherpass.json",
            documentId = "1A2B-3C4D:Vault/anotherpass.json",
            fileName = "anotherpass.json",
            providerLabelProvider = { "SD card" },
            unknownFallback = "Unknown",
        )
        assertEquals("1A2B-3C4D/Vault/anotherpass.json", result)
    }

    @Test
    fun testFormatDocumentDisplayPath_downloadsRawPath() {
        val result = FileUtil.formatDocumentDisplayPath(
            scheme = "content",
            authority = "com.android.providers.downloads.documents",
            uriPath = "/document/raw:/storage/emulated/0/Download/anotherpass.json",
            documentId = "raw:/storage/emulated/0/Download/anotherpass.json",
            fileName = "anotherpass.json",
            providerLabelProvider = { "Downloads" },
            unknownFallback = "Unknown",
        )
        assertEquals("/storage/emulated/0/Download/anotherpass.json", result)
    }

    @Test
    fun testFormatDocumentDisplayPath_downloadsOpaqueMsfId() {
        val result = FileUtil.formatDocumentDisplayPath(
            scheme = "content",
            authority = "com.android.providers.downloads.documents",
            uriPath = "/document/msf:10000042",
            documentId = "msf:10000042",
            fileName = "anotherpass.json",
            providerLabelProvider = { "Downloads" },
            unknownFallback = "Unknown",
        )
        assertEquals("Downloads: anotherpass.json", result)
    }

    @Test
    fun testFormatDocumentDisplayPath_downloadsNumericId() {
        val result = FileUtil.formatDocumentDisplayPath(
            scheme = "content",
            authority = "com.android.providers.downloads.documents",
            uriPath = "/document/1234",
            documentId = "1234",
            fileName = "anotherpass.json",
            providerLabelProvider = { "Downloads" },
            unknownFallback = "Unknown",
        )
        assertEquals("Downloads: anotherpass.json", result)
    }

    @Test
    fun testFormatDocumentDisplayPath_mediaOpaqueId() {
        val result = FileUtil.formatDocumentDisplayPath(
            scheme = "content",
            authority = "com.android.providers.media.documents",
            uriPath = "/document/document:9876",
            documentId = "document:9876",
            fileName = "anotherpass.json",
            providerLabelProvider = { "Media Storage" },
            unknownFallback = "Unknown",
        )
        assertEquals("Media Storage: anotherpass.json", result)
    }

    @Test
    fun testFormatDocumentDisplayPath_cloudProviderOpaqueId() {
        val result = FileUtil.formatDocumentDisplayPath(
            scheme = "content",
            authority = "org.nextcloud.documents",
            uriPath = "/document/3874923847",
            documentId = "3874923847",
            fileName = "anotherpass.json",
            providerLabelProvider = { "Nextcloud" },
            unknownFallback = "Unknown",
        )
        assertEquals("Nextcloud: anotherpass.json", result)
    }

    @Test
    fun testFormatDocumentDisplayPath_deletedFileOnPrimaryStorage() {
        val result = FileUtil.formatDocumentDisplayPath(
            scheme = "content",
            authority = "com.android.externalstorage.documents",
            uriPath = "/document/primary:Documents/anotherpass.json",
            documentId = "primary:Documents/anotherpass.json",
            fileName = null,
            providerLabelProvider = { "Internal shared storage" },
            unknownFallback = "Unknown",
        )
        assertEquals("Documents/anotherpass.json", result)
    }

    @Test
    fun testFormatDocumentDisplayPath_unknownFallback() {
        val result = FileUtil.formatDocumentDisplayPath(
            scheme = "content",
            authority = null,
            uriPath = null,
            documentId = null,
            fileName = null,
            providerLabelProvider = { null },
            unknownFallback = "Unknown",
        )
        assertEquals("Unknown", result)
    }
}
