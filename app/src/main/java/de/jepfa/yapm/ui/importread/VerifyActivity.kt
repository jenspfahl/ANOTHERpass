package de.jepfa.yapm.ui.importread

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import com.google.gson.JsonParser
import de.jepfa.yapm.R
import de.jepfa.yapm.model.encrypted.Encrypted
import de.jepfa.yapm.model.encrypted.EncryptedType.Types.*
import de.jepfa.yapm.model.export.DecryptedExportableCredential
import de.jepfa.yapm.model.export.EncExportableCredential
import de.jepfa.yapm.model.export.ExportContainer
import de.jepfa.yapm.model.export.PlainShareableCredential
import de.jepfa.yapm.model.otp.OtpConfig
import de.jepfa.yapm.model.passkey.PasskeyConfig
import de.jepfa.yapm.model.secret.Password
import de.jepfa.yapm.service.PreferenceService
import de.jepfa.yapm.service.secret.AndroidKey
import de.jepfa.yapm.service.secret.MasterPasswordService
import de.jepfa.yapm.service.secret.MasterPasswordService.generateEncMasterPasswdSKForExport
import de.jepfa.yapm.service.secret.MasterPasswordService.getMasterPasswordFromSession
import de.jepfa.yapm.service.secret.SaltService
import de.jepfa.yapm.service.secret.SecretService
import de.jepfa.yapm.ui.credential.DeobfuscationDialog
import de.jepfa.yapm.usecase.vault.ImportVaultUseCase
import de.jepfa.yapm.util.Constants.LOG_PREFIX
import de.jepfa.yapm.util.DebugInfo


class VerifyActivity : ReadQrCodeOrNfcActivityBase() {

    private lateinit var verifyResultText :TextView

    init {
        readPlainTextFromNfc = true
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        verifyResultText = findViewById(R.id.verify_status_text_result)

    }

    override fun getLayoutId(): Int = R.layout.activity_verify

    override fun getRootViewId() = R.id.verify_screen

    override fun handleScannedData(scanned: String) {
        verifyResultText.text = getString(R.string.unknown_qr_code_or_nfc_tag)
        val encrypted = Encrypted.fromEncryptedBase64StringWithCheck(scanned)
        if (encrypted != null) {
            checkEncrypted(encrypted)
        }
        else if (!checkContainer(scanned)) {
            checkOtpOrPasskey(scanned)
        }

    }

    private fun checkEncrypted(encrypted: Encrypted) {
        when (encrypted.type?.type) {
            ENC_MASTER_KEY -> checkEMK(encrypted)
            ENC_MASTER_PASSWD -> checkEMP(encrypted)
            MASTER_PASSWD_TOKEN -> checkMPT(encrypted)
            else -> {}
        }
    }

    private fun checkEMK(emk: Encrypted) {
        verifyResultText.text = getString(R.string.unknown_emk_scanned)

        val encStoredMasterKey =
            PreferenceService.getEncrypted(PreferenceService.DATA_ENCRYPTED_MASTER_KEY, this)
        val key = masterSecretKey
        if (key != null && encStoredMasterKey != null) {
            val mkKey = SecretService.getAndroidSecretKey(AndroidKey.ALIAS_KEY_MK, this)
            val encMasterKey = SecretService.decryptEncrypted(mkKey, encStoredMasterKey)
            if (encMasterKey == emk) {
                verifyResultText.text = getString(R.string.well_known_emk_scanned)
            }
        }
    }

    private fun checkEMP(emp: Encrypted) {
        verifyResultText.text = getString(R.string.unknown_emp_scanned)

        val empSK = generateEncMasterPasswdSKForExport(this)
        val scannedMasterPassword = SecretService.decryptPassword(empSK, emp)

        if (scannedMasterPassword.isValid()) {
            if (MasterPasswordService.isProtectedEMP(emp)) {
                DeobfuscationDialog.openDeobfuscationDialogForMasterPassword(this) { deobfuscationKey ->
                    deobfuscationKey?.let { scannedMasterPassword.deobfuscate(it) }
                    verifyScannedEMP(scannedMasterPassword)
                }
            } else {
                verifyScannedEMP(scannedMasterPassword)
            }
        }
    }

    private fun verifyScannedEMP(scannedMasterPassword: Password) {
        val masterPassword = getMasterPasswordFromSession(this)
        if (masterPassword != null
            && scannedMasterPassword.isEqual(masterPassword)) {
            verifyResultText.text = getString(R.string.well_known_emp_scanned)
        }
        masterPassword?.clear()
        scannedMasterPassword.clear()
    }

    @SuppressLint("SetTextI18n")
    private fun checkMPT(mpt: Encrypted) {
        verifyResultText.text = getString(R.string.unknown_mpt_scanned)
        val tagId = ndefTag?.tagId
        val storedTagId = PreferenceService.getAsString(PreferenceService.DATA_MASTER_PASSWORD_TOKEN_NFC_TAG_ID, this)
        if (isFromQRScan && storedTagId != null) {
            Log.i(LOG_PREFIX + "nfc", "mpt qr code scan not allowed for copy-protected nfc tokens")
            verifyResultText.text = getString(R.string.mpt_qr_scan_forbidden)

            return
        }
        if (tagId != null && storedTagId != null && tagId != storedTagId) {
            Log.i(LOG_PREFIX + "nfc", "mpt tag id mismatch: tagId = $tagId <> storedTagId=$storedTagId")
            verifyResultText.text = "\u274C " + getString(R.string.not_a_original_mpt_nfc_token)

            return
        }
        val encMasterPasswordTokenKey = PreferenceService.getEncrypted(
            PreferenceService.DATA_MASTER_PASSWORD_TOKEN_KEY,
            this
        )
        encMasterPasswordTokenKey?.let {
            val masterPasswordTokenSK =
                SecretService.getAndroidSecretKey(AndroidKey.ALIAS_KEY_MP_TOKEN, this)
            val masterPasswordTokenKey =
                SecretService.decryptKey(masterPasswordTokenSK, encMasterPasswordTokenKey)
            val cipherAlgorithm = SecretService.getCipherAlgorithm(this)
            val mptSK = SecretService.generateSecretKeyForMPT(
                masterPasswordTokenKey,
                SaltService.getSalt(this),
                cipherAlgorithm,
                this,
            )

            val decMPT =
                SecretService.decryptPassword(mptSK, mpt)
            val masterPassword = getMasterPasswordFromSession(this)
            if (masterPassword != null && decMPT.isValid() && decMPT.isEqual(
                    masterPassword
                )
            ) {
                verifyResultText.text = getString(R.string.well_known_mpt_scanned, mpt.type?.payload ?: "")
            }
            masterPassword?.clear()
            masterPasswordTokenKey.clear()
        }
    }

    private fun checkContainer(scanned: String): Boolean {
        val parsedVault = ImportVaultUseCase.parseVaultFileContent(scanned, this)
        if (parsedVault.content != null) {
            ExportContainer.fromJson(parsedVault.content)?.let { exportContainer ->
                val content = exportContainer.c
                when (content) {
                    is EncExportableCredential -> {
                        verifyResultText.text = getString(R.string.unknown_ecr_scanned)
                        val ecr = content
                        getNameFromECR(ecr)?.let { name ->
                            verifyResultText.text = getString(R.string.well_known_ecr_scanned, name)
                        }
                        return true
                    }
                    is Encrypted -> {
                        verifyResultText.text = getString(R.string.unknown_ecr_scanned)
                        masterSecretKey?.let { key ->
                            val decryptedExportableCredential = try {
                                val decryptedExportedCredentialJsonString = SecretService.decryptCommonString(key, content)
                                val decryptedExportedCredentialJson = JsonParser.parseString(decryptedExportedCredentialJsonString)
                                DecryptedExportableCredential.fromJson(decryptedExportedCredentialJson)
                            } catch (e: Exception) {
                                DebugInfo.logException("ECR", "Cannot parse exported credential", e)
                                null
                            }
                            if (decryptedExportableCredential != null) {
                                verifyResultText.text =
                                    getString(R.string.well_known_ecr_scanned, decryptedExportableCredential.n)
                            }
                        }
                        return true
                    }
                    is PlainShareableCredential -> {
                        val pcr = content
                        verifyResultText.text = getString(R.string.pcr_scanned, pcr.n)
                        return true
                    }
                    else -> return false
                }
            }
        }
        return false
    }

    private fun checkOtpOrPasskey(scanned: String) {
        val trimmed = scanned.trim()
        if (trimmed.startsWith("otpauth://", ignoreCase = true)) {
            val otpConfig = runCatching { OtpConfig.fromUri(Uri.parse(trimmed)) }.getOrNull()
            if (otpConfig != null && otpConfig.secret.isValid()) {
                val label = otpConfig.getLabel().trimStart(':').ifBlank { "?" }
                verifyResultText.text = getString(R.string.otp_config_scanned, label)
                return
            }
        }

        val parsedPasskey = PasskeyConfig.fromCxfJsonString(trimmed)
        if (parsedPasskey != null) {
            val (config, passkeyKeyPair) = parsedPasskey
            passkeyKeyPair.clear()
            verifyResultText.text = getString(R.string.passkey_cxf_scanned, config.rpId)
        }
    }

}