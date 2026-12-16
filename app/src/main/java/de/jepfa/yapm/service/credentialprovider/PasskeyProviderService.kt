package de.jepfa.yapm.service.credentialprovider


import android.annotation.SuppressLint
import android.os.Build
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.provider.AuthenticationAction
import androidx.credentials.provider.BeginCreateCredentialRequest
import androidx.credentials.provider.BeginCreateCredentialResponse
import androidx.credentials.provider.BeginCreatePublicKeyCredentialRequest
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.CreateEntry
import androidx.credentials.provider.CredentialProviderService
import androidx.credentials.provider.ProviderClearCredentialStateRequest
import androidx.credentials.provider.PublicKeyCredentialEntry
import androidx.credentials.webauthn.PublicKeyCredentialCreationOptions
import androidx.credentials.webauthn.PublicKeyCredentialRequestOptions
import de.jepfa.yapm.R
import de.jepfa.yapm.model.session.Session
import de.jepfa.yapm.service.PreferenceService
import de.jepfa.yapm.ui.passkey.PasskeyAuthActivity
import de.jepfa.yapm.ui.passkey.PasskeyListCredentialsActivity
import de.jepfa.yapm.util.Constants
import de.jepfa.yapm.util.Constants.LOG_PREFIX
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch


@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class PasskeyProviderService: CredentialProviderService() {
    override fun onClearCredentialStateRequest(
        request: ProviderClearCredentialStateRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<Void?, ClearCredentialException>
    ) {
        callback.onResult(null)
    }

    @SuppressLint("RestrictedApi")
    override fun onBeginGetCredentialRequest(
        request: BeginGetCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginGetCredentialResponse, GetCredentialException>
    ) {
        val publicKeyOption = request.beginGetCredentialOptions
            .firstOrNull { it is BeginGetPublicKeyCredentialOption } as? BeginGetPublicKeyCredentialOption
        if (publicKeyOption == null) {
            callback.onResult(BeginGetCredentialResponse())
            return
        }

        val directSelection = PreferenceService.getAsBool(
            PreferenceService.PREF_PASSKEY_DIRECT_SELECTION,
            true,
            this,
        )
        if (!directSelection) {
            val rpId = try {
                PublicKeyCredentialRequestOptions(publicKeyOption.requestJson).rpId.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            }
            val listPendingIntent = PasskeyService.createPasskeyPendingIntent(
                context = this,
                activityClass = PasskeyListCredentialsActivity::class.java,
                action = Constants.ACTION_GET_PASSKEY_FROM_LIST,
                requestCode = PasskeyService.REQ_CODE_FOR_GET_PASSKEY_FROM_LIST,
            )
            callback.onResult(
                BeginGetCredentialResponse(
                    credentialEntries = listOf(
                        PublicKeyCredentialEntry(
                            context = this,
                            username = getString(R.string.action_select_passkey_title),
                            pendingIntent = listPendingIntent,
                            beginGetPublicKeyCredentialOption = publicKeyOption,
                            displayName = rpId ?: getString(R.string.app_name),
                        )
                    )
                )
            )
            return
        }

        val job = CoroutineScope(Dispatchers.IO).launch {
            try {
                val masterKey = if (Session.isDenied()) null else Session.getMasterKeySK()
                val response = if (masterKey == null) {
                    val unlockPendingIntent = PasskeyService.createPasskeyPendingIntent(
                        context = this@PasskeyProviderService,
                        activityClass = PasskeyAuthActivity::class.java,
                        action = Constants.ACTION_UNLOCK_FOR_PASSKEY,
                        requestCode = PasskeyService.REQ_CODE_FOR_UNLOCK_PASSKEY,
                    )
                    BeginGetCredentialResponse(
                        authenticationActions = listOf(
                            AuthenticationAction(
                                title = getString(R.string.login_required_first),
                                pendingIntent = unlockPendingIntent,
                            )
                        )
                    )
                } else {
                    val entries = PasskeyService.buildPasskeyCredentialEntries(
                        context = this@PasskeyProviderService,
                        request = request,
                        key = masterKey,
                    )
                    BeginGetCredentialResponse(credentialEntries = entries)
                }
                callback.onResult(response)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(LOG_PREFIX + "PK", "Failed to process BeginGetCredentialRequest", e)
                callback.onError(GetCredentialUnknownException(e.message))
            }
        }
        cancellationSignal.setOnCancelListener {
            job.cancel()
        }
    }

    override fun onBeginCreateCredentialRequest(
        request: BeginCreateCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginCreateCredentialResponse, CreateCredentialException>,
    ) {
        val response = processCreateCredentialRequest(request)
        if (response != null) {
            callback.onResult(response)
        } else {
            callback.onError(CreateCredentialUnknownException())
        }
    }

    private fun processCreateCredentialRequest(request: BeginCreateCredentialRequest): BeginCreateCredentialResponse? {
        when (request) {
            is BeginCreatePublicKeyCredentialRequest -> {
                // Request is passkey type
                return handleCreatePasskeyQuery(request)
            }
            else -> Log.w("PK", "Unknown request: $request")
        }
        // Request not supported
        return null
    }

    @SuppressLint("RestrictedApi")
    private fun handleCreatePasskeyQuery(
        request: BeginCreatePublicKeyCredentialRequest
    ): BeginCreateCredentialResponse {

        val creationOptions = PublicKeyCredentialCreationOptions(request.requestJson)

        val createEntries: MutableList<CreateEntry> = mutableListOf()
        createEntries.add(
            CreateEntry(
                 creationOptions.rp.name, // or getAppNameFromPackage(request.callingAppInfo?.packageName, this)
                PasskeyService.createPasskeyPendingIntent(
                    context = this,
                    activityClass = PasskeyListCredentialsActivity::class.java,
                    action = Constants.ACTION_CREATE_PASSKEY,
                    requestCode = PasskeyService.REQ_CODE_FOR_CREATE_PASSKEY,
                )
            )
        )

        return BeginCreateCredentialResponse(createEntries)
    }

}
