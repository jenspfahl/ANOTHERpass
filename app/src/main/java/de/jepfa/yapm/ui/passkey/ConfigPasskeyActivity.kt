package de.jepfa.yapm.ui.passkey

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.Button
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import de.jepfa.yapm.R
import de.jepfa.yapm.model.encrypted.EncCredential
import de.jepfa.yapm.model.encrypted.EncCredential.Companion.EXTRA_CREDENTIAL_PASSKEY_DATA
import de.jepfa.yapm.model.encrypted.Encrypted
import de.jepfa.yapm.model.passkey.PasskeyConfig
import de.jepfa.yapm.model.passkey.PasskeyKeyPair
import de.jepfa.yapm.model.secret.SecretKeyHolder
import de.jepfa.yapm.model.session.Session
import de.jepfa.yapm.service.credentialprovider.PasskeyService
import de.jepfa.yapm.service.secret.SecretService
import de.jepfa.yapm.ui.SecureActivity
import de.jepfa.yapm.usecase.vault.LockVaultUseCase
import de.jepfa.yapm.util.ClipboardUtil
import de.jepfa.yapm.util.putEncryptedExtra
import de.jepfa.yapm.util.toastText

class ConfigPasskeyActivity : SecureActivity() {

    private lateinit var rpIdEditText: EditText
    private lateinit var userNameEditText: EditText
    private lateinit var userDisplayNameEditText: EditText
    private lateinit var userIdEditText: EditText
    private lateinit var credentialIdEditText: EditText
    private lateinit var publicKeyEditText: EditText
    private lateinit var privateKeyEditText: EditText
    private lateinit var saveButton: Button

    private var currentCredential: EncCredential? = null
    private var passkeyConfig: PasskeyConfig? = null
    private var isPrivateKeyRevealed = false

    private val createCxfDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            writeCxfToUri(uri)
        }
    }

    init {
        enableBack = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_config_passkey)
        correctInsetsAndStatusBar(findViewById(R.id.config_passkey_screen))

        rpIdEditText = findViewById(R.id.edit_passkey_rp_id)
        userNameEditText = findViewById(R.id.edit_passkey_user_name)
        userDisplayNameEditText = findViewById(R.id.edit_passkey_user_display_name)
        userIdEditText = findViewById(R.id.edit_passkey_user_id)
        credentialIdEditText = findViewById(R.id.edit_passkey_credential_id)
        publicKeyEditText = findViewById(R.id.edit_passkey_public_key)
        privateKeyEditText = findViewById(R.id.edit_passkey_private_key)
        saveButton = findViewById(R.id.button_save)

        configureReadOnlySelectableField(rpIdEditText)
        configureReadOnlySelectableField(userIdEditText)
        configureReadOnlySelectableField(credentialIdEditText)
        configureReadOnlySelectableField(publicKeyEditText)

        privateKeyEditText.setOnClickListener {
            if (!isPrivateKeyRevealed) {
                revealPrivateKey()
            }
        }

        saveButton.setOnClickListener {
            saveChanges()
        }

        loadPasskeyFromIntent(populateEditableFields = savedInstanceState == null)
    }

    override fun onStop() {
        super.onStop()
        hidePrivateKey()
    }

    private fun loadPasskeyFromIntent(populateEditableFields: Boolean) {
        val credential = EncCredential.fromIntent(intent)
        currentCredential = credential
        val key = masterSecretKey
        if (key == null) {
            toastText(this, R.string.passkey_cannot_load_config)
            return
        }

        val config = PasskeyService.decryptPasskeyConfig(key, credential)
        if (config == null) {
            toastText(this, R.string.passkey_cannot_load_config)
            return
        }

        passkeyConfig = config
        rpIdEditText.setText(config.rpId)
        if (populateEditableFields) {
            userNameEditText.setText(config.userName)
            userDisplayNameEditText.setText(config.userDisplayName)
        }
        userIdEditText.setText(config.userId)
        credentialIdEditText.setText(config.credentialId)

        val passkeyKeyPair = PasskeyService.decryptPasskeyKeyPair(key, credential)
        try {
            if (passkeyKeyPair != null) {
                val publicKeyPem = PasskeyConfig.formatPublicKeyPem(passkeyKeyPair.keyPair.public)
                publicKeyEditText.setText(publicKeyPem)
            } else {
                toastText(this, R.string.passkey_cannot_load_config)
            }
        } finally {
            passkeyKeyPair?.clear()
        }

        hidePrivateKey()
    }

    private fun configureReadOnlySelectableField(editText: EditText) {
        editText.keyListener = null
        editText.showSoftInputOnFocus = false
        editText.setTextIsSelectable(true)
    }

    private fun revealPrivateKey() {
        val credential = currentCredential ?: return
        val key = masterSecretKey ?: return

        val passkeyKeyPair = PasskeyService.decryptPasskeyKeyPair(key, credential)
        try {
            if (passkeyKeyPair == null) {
                toastText(this, R.string.passkey_cannot_load_config)
                return
            }
            val privateKeyPem = PasskeyConfig.formatPrivateKeyPem(passkeyKeyPair.keyPair.private)
            privateKeyEditText.setText(privateKeyPem)
            configureReadOnlySelectableField(privateKeyEditText)
            isPrivateKeyRevealed = true
        } finally {
            passkeyKeyPair?.clear()
        }
    }

    private fun hidePrivateKey() {
        isPrivateKeyRevealed = false
        if (::privateKeyEditText.isInitialized) {
            privateKeyEditText.setTextIsSelectable(false)
            privateKeyEditText.isFocusable = false
            privateKeyEditText.isFocusableInTouchMode = false
            privateKeyEditText.isLongClickable = false
            privateKeyEditText.setText(R.string.passkey_private_key_masked)
        }
    }

    private fun saveChanges() {
        withValidatedPasskeyKeyPair { _, key, updatedConfig, passkeyKeyPair ->
            val json = updatedConfig.toJsonString(passkeyKeyPair.keyPair)
            val encPasskeyData = SecretService.encryptCommonString(key, json)

            val data = Intent()
            data.putEncryptedExtra(EXTRA_CREDENTIAL_PASSKEY_DATA, encPasskeyData)
            setResult(RESULT_OK, data)
            finish()
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (Session.isDenied()) {
            return false
        }

        menuInflater.inflate(R.menu.menu_configure_passkey, menu)
        return super.onCreateOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val id = item.itemId

        if (Session.isDenied()) {
            LockVaultUseCase.execute(this)
            return false
        }

        if (id == R.id.menu_export_passkey) {
            exportAsCxfQrCode()
            return true
        }

        if (id == R.id.menu_export_passkey_cxf_file) {
            requestCxfFileExport()
            return true
        }

        if (id == R.id.menu_share_passkey_cxf) {
            confirmCxfExport(R.string.passkey_share_cxf) {
                shareCxfJson()
            }
            return true
        }

        if (id == R.id.menu_copy_passkey_cxf) {
            confirmCxfExport(R.string.passkey_copy_cxf) {
                copyCxfJson()
            }
            return true
        }

        if (id == R.id.menu_delete_passkey) {
            val credential = currentCredential
            val key = masterSecretKey
            if (credential == null || credential.passkeyData == null || key == null) {
                toastText(this, R.string.nothing_to_delete)
                return false
            }

            val credentialName = SecretService.decryptCommonString(key, credential.name)
            AlertDialog.Builder(this)
                .setTitle(R.string.passkey_remove_config_title)
                .setMessage(getString(R.string.passkey_remove_config_message, credentialName))
                .setIcon(android.R.drawable.ic_dialog_alert)
                .setPositiveButton(android.R.string.ok) { dialog, _ ->
                    dialog.dismiss()
                    val data = Intent()
                    data.putEncryptedExtra(EXTRA_CREDENTIAL_PASSKEY_DATA, Encrypted.empty())
                    setResult(RESULT_OK, data)
                    finish()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()

            return true
        }

        return super.onOptionsItemSelected(item)
    }

    private fun getValidatedEditedConfig(): Triple<EncCredential, SecretKeyHolder, PasskeyConfig>? {
        val userName = userNameEditText.text.toString().trim()
        if (userName.isBlank()) {
            userNameEditText.requestFocus()
            toastText(this, R.string.error_field_required)
            return null
        }
        val userDisplayName = userDisplayNameEditText.text.toString().trim()

        val credential = currentCredential
        val config = passkeyConfig
        val key = masterSecretKey
        if (credential == null || config == null || key == null) {
            toastText(this, R.string.passkey_cannot_load_config)
            return null
        }

        return Triple(
            credential,
            key,
            config.copy(
                userName = userName,
                userDisplayName = userDisplayName,
            ),
        )
    }

    private fun withValidatedPasskeyKeyPair(
        block: (EncCredential, SecretKeyHolder, PasskeyConfig, PasskeyKeyPair) -> Unit
    ) {
        val (credential, key, updatedConfig) = getValidatedEditedConfig() ?: return

        val passkeyKeyPair = PasskeyService.decryptPasskeyKeyPair(key, credential)
        try {
            if (passkeyKeyPair == null) {
                toastText(this, R.string.passkey_cannot_load_config)
                return
            }
            block(credential, key, updatedConfig, passkeyKeyPair)
        } finally {
            passkeyKeyPair?.clear()
        }
    }

    private fun withCxfExportPayload(
        block: (PasskeyConfig, String) -> Unit
    ) {
        val (credential, key, updatedConfig) = getValidatedEditedConfig() ?: return
        val result = PasskeyService.buildCxfJson(key, credential, updatedConfig)
        if (result == null) {
            toastText(this, R.string.passkey_cannot_load_config)
            return
        }
        block(result.first, result.second)
    }

    private fun exportAsCxfQrCode() {
        val (credential, key, updatedConfig) = getValidatedEditedConfig() ?: return
        val qrIntent = PasskeyService.createCxfQrCodeIntent(this, key, credential, updatedConfig)
        if (qrIntent == null) {
            toastText(this, R.string.passkey_cannot_load_config)
            return
        }
        startActivity(qrIntent)
    }

    private fun confirmCxfExport(titleResId: Int, onConfirmed: (PasskeyConfig) -> Unit) {
        val userName = userNameEditText.text.toString().trim()
        if (userName.isBlank()) {
            userNameEditText.requestFocus()
            toastText(this, R.string.error_field_required)
            return
        }
        val config = passkeyConfig
        if (config == null) {
            toastText(this, R.string.passkey_cannot_load_config)
            return
        }

        AlertDialog.Builder(this)
            .setTitle(titleResId)
            .setMessage(R.string.passkey_export_cxf_file_warning)
            .setIcon(android.R.drawable.ic_dialog_alert)
            .setPositiveButton(R.string.button_continue) { dialog, _ ->
                dialog.dismiss()
                onConfirmed(config)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun requestCxfFileExport() {
        confirmCxfExport(R.string.passkey_export_cxf_file) { config ->
            val safeRp = config.rpId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val fileName = "${safeRp}_passkey_cxf.json"
            createCxfDocumentLauncher.launch(fileName)
        }
    }

    private fun writeCxfToUri(uri: Uri) {
        withCxfExportPayload { _, cxfJson ->
            val bytes = cxfJson.toByteArray(Charsets.UTF_8)
            val saved = try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                } != null
            } catch (_: Exception) {
                false
            } finally {
                bytes.fill(0)
            }
            toastText(this, if (saved) R.string.passkey_cxf_file_saved else R.string.passkey_cxf_file_save_failed)
        }
    }

    private fun shareCxfJson() {
        withCxfExportPayload { updatedConfig, cxfJson ->
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "${updatedConfig.rpId} (${updatedConfig.userName})")
                putExtra(Intent.EXTRA_TEXT, cxfJson)
            }
            startActivity(Intent.createChooser(shareIntent, getString(R.string.passkey_share_cxf)))
        }
    }

    private fun copyCxfJson() {
        withCxfExportPayload { _, cxfJson ->
            ClipboardUtil.copy("Passkey CXF", cxfJson, this, isSensible = true)
            toastText(this, R.string.copied_to_clipboard)
        }
    }

    override fun lock() {
        hidePrivateKey()
        finish()
    }
}
