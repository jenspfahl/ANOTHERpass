package de.jepfa.yapm.ui.passkey

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.credentials.GetCredentialResponse
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.PendingIntentHandler
import androidx.credentials.webauthn.PublicKeyCredentialRequestOptions
import androidx.lifecycle.lifecycleScope
import de.jepfa.yapm.model.encrypted.EncCredential
import de.jepfa.yapm.model.secret.SecretKeyHolder
import de.jepfa.yapm.model.session.Session
import de.jepfa.yapm.service.credentialprovider.PasskeyService
import de.jepfa.yapm.ui.SecureActivity
import de.jepfa.yapm.usecase.vault.LockVaultUseCase
import de.jepfa.yapm.util.Constants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import de.jepfa.yapm.util.Logger

/**
 * Headless Credential Provider activity handling passkey unlock and assertion signing flows
 * via [SecureActivity] so locked vaults prompt [de.jepfa.yapm.ui.login.LoginActivity] first.
 */
class PasskeyAuthActivity : SecureActivity() {

    private var isProcessing = false

    override fun lock() {
        // Nothing sensitive is rendered in this headless activity.
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SecretChecker.loginRequestCode && resultCode != SecretChecker.loginRequestCode) {
            setResult(RESULT_CANCELED)
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        if (waitingForLoginResult || Session.isDenied() || isFinishing || isProcessing) {
            return
        }
        processPasskeyIntent()
    }

    private fun processPasskeyIntent() {
        val action = intent?.action
        val key = Session.getMasterKeySK()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || action == null || key == null) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        isProcessing = true
        when {
            action.startsWith(Constants.ACTION_UNLOCK_FOR_PASSKEY) -> handleUnlockForPasskey(key)
            action.startsWith(Constants.ACTION_GET_PASSKEY) -> handleGetPasskey(key)
            else -> {
                setResult(RESULT_CANCELED)
                finish()
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun handleUnlockForPasskey(key: SecretKeyHolder) {
        val beginGetRequest = PendingIntentHandler.retrieveBeginGetCredentialRequest(intent)
        if (beginGetRequest == null) {
            Logger.w("PK", "Missing BeginGetCredentialRequest on unlock intent")
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        lifecycleScope.launch {
            try {
                val entries = withContext(Dispatchers.IO) {
                    PasskeyService.buildPasskeyCredentialEntries(
                        context = this@PasskeyAuthActivity,
                        request = beginGetRequest,
                        key = key,
                    )
                }
                if (entries.isEmpty()) {
                    setResult(RESULT_CANCELED)
                } else {
                    val resultIntent = Intent()
                    PendingIntentHandler.setBeginGetCredentialResponse(
                        resultIntent,
                        BeginGetCredentialResponse(credentialEntries = entries),
                    )
                    setResult(RESULT_OK, resultIntent)
                }
            } catch (e: Exception) {
                Logger.e("PK", "Failed to build unlocked passkey entries", e)
                setResult(RESULT_CANCELED)
            } finally {
                finish()
            }
        }
    }

    @SuppressLint("RestrictedApi")
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun handleGetPasskey(key: SecretKeyHolder) {
        val getRequest = PendingIntentHandler.retrieveProviderGetCredentialRequest(intent)
        val publicKeyOption = getRequest?.credentialOptions
            ?.firstOrNull { it is GetPublicKeyCredentialOption } as? GetPublicKeyCredentialOption
        val credentialId = intent.getIntExtra(EncCredential.EXTRA_CREDENTIAL_ID, -1)

        if (getRequest == null || publicKeyOption == null || credentialId == -1) {
            Logger.w("PK", "Invalid get passkey request: credId=$credentialId")
            finishWithGetException("Invalid passkey request")
            return
        }

        lifecycleScope.launch {
            try {
                val assertionJson = withContext(Dispatchers.IO) {
                    val credential = getApp().credentialRepository.findByIdSync(credentialId)
                        ?: throw IllegalStateException("Credential $credentialId not found")
                    val passkeyConfig = PasskeyService.decryptPasskeyConfig(key, credential)
                        ?: throw IllegalStateException("Credential $credentialId has no valid passkey")
                    val passkeyKeyPair = PasskeyService.decryptPasskeyKeyPair(key, credential)
                        ?: throw IllegalStateException("Credential $credentialId has no valid passkey key pair")
                    val requestOptions = PublicKeyCredentialRequestOptions(publicKeyOption.requestJson)
                    PasskeyService.authenticatePasskey(
                        passkeyConfig = passkeyConfig,
                        passkeyKeyPair = passkeyKeyPair,
                        requestOptions = requestOptions,
                        callingAppInfo = getRequest.callingAppInfo,
                        clientDataHash = publicKeyOption.clientDataHash,
                    )
                }

                val resultIntent = Intent()
                PendingIntentHandler.setGetCredentialResponse(
                    resultIntent,
                    GetCredentialResponse(PublicKeyCredential(assertionJson.toString())),
                )
                setResult(RESULT_OK, resultIntent)
                finish()
                LockVaultUseCase.lockAfterExternalInteractionIfEnabled(applicationContext)
            } catch (e: Exception) {
                Logger.e("PK", "Failed to authenticate passkey", e)
                finishWithGetException(e.message ?: "Passkey authentication failed")
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun finishWithGetException(message: String) {
        val resultIntent = Intent()
        PendingIntentHandler.setGetCredentialException(
            resultIntent,
            GetCredentialUnknownException(message),
        )
        LockVaultUseCase.lockAfterExternalInteractionIfEnabled(applicationContext, immediate = true)
        setResult(RESULT_OK, resultIntent)
        finish()
    }
}
