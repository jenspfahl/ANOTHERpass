package de.jepfa.yapm.service.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TempFileServiceTest {

    @Test
    fun testIsSupportedImportFileName() {
        assertTrue(TempFileService.isSupportedImportFileName("passwords.csv"))
        assertTrue(TempFileService.isSupportedImportFileName("KEEPASS.KDBX"))
        assertTrue(TempFileService.isSupportedImportFileName("My Passwords (1).kdbx"))
        assertTrue(TempFileService.isSupportedImportFileName("folder/export.csv"))
        assertTrue(TempFileService.isSupportedImportFileName("anotherpassvault_backup.json"))
        assertTrue(TempFileService.isVaultBackupFileName("anotherpassvault_backup.JSON"))

        assertFalse(TempFileService.isVaultBackupFileName("passwords.csv"))
        assertFalse(TempFileService.isSupportedImportFileName(null))
        assertFalse(TempFileService.isSupportedImportFileName(""))
        assertFalse(TempFileService.isSupportedImportFileName("backup.exe"))
        assertFalse(TempFileService.isSupportedImportFileName("noextension"))
        assertFalse(TempFileService.isSupportedImportFileName("csv"))
    }

    @Test
    fun testSanitizeImportFileName() {
        assertEquals("passwords.csv", TempFileService.sanitizeImportFileName("passwords.csv"))
        assertEquals("My_Passwords__1_.kdbx", TempFileService.sanitizeImportFileName("../../My Passwords (1).kdbx"))
        assertEquals("evil.json", TempFileService.sanitizeImportFileName("../evil.json"))
        assertEquals("import.csv", TempFileService.sanitizeImportFileName("../evil.exe"))
    }
}
