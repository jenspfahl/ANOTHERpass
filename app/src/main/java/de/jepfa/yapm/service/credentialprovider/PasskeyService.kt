package de.jepfa.yapm.service.credentialprovider

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.CallingAppInfo
import androidx.credentials.provider.CredentialEntry
import androidx.credentials.provider.PublicKeyCredentialEntry
import androidx.credentials.webauthn.AuthenticatorAssertionResponse
import androidx.credentials.webauthn.AuthenticatorAttestationResponse
import androidx.credentials.webauthn.Cbor
import androidx.credentials.webauthn.FidoPublicKeyCredential
import androidx.credentials.webauthn.PublicKeyCredentialCreationOptions
import androidx.credentials.webauthn.PublicKeyCredentialRequestOptions
import com.google.gson.JsonParser
import de.jepfa.yapm.R
import de.jepfa.yapm.model.encrypted.EncCredential
import de.jepfa.yapm.model.encrypted.PasskeyData
import de.jepfa.yapm.model.passkey.PasskeyConfig
import de.jepfa.yapm.model.passkey.PasskeyKeyPair
import de.jepfa.yapm.model.secret.Key
import de.jepfa.yapm.model.secret.SecretKeyHolder
import de.jepfa.yapm.service.secret.AndroidKey
import de.jepfa.yapm.service.secret.SecretService
import de.jepfa.yapm.ui.SecureActivity
import de.jepfa.yapm.ui.YapmApp
import de.jepfa.yapm.ui.nfc.NfcActivity
import de.jepfa.yapm.ui.passkey.PasskeyAuthActivity
import de.jepfa.yapm.ui.qrcode.QrCodeActivity
import de.jepfa.yapm.util.Constants
import de.jepfa.yapm.util.coseEncode
import de.jepfa.yapm.util.putEncryptedExtra
import de.jepfa.yapm.util.sha256
import de.jepfa.yapm.util.toBase64StringUrlSafe
import org.json.JSONObject
import java.security.KeyPair
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import de.jepfa.yapm.util.Logger

object PasskeyService {

    const val REQ_CODE_FOR_CREATE_PASSKEY = 100_000_000
    const val REQ_CODE_FOR_UNLOCK_PASSKEY = 200_000_000
    const val REQ_CODE_FOR_GET_PASSKEY_BASE = 300_000_000
    const val REQ_CODE_FOR_GET_PASSKEY_FROM_LIST = 400_000_000

    @SuppressLint("RestrictedApi")
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun createPasskeyConfig(
        credentialId: Key,
        creationOptions: PublicKeyCredentialCreationOptions,
    ): PasskeyConfig {
        return PasskeyConfig.create(
            credentialId = credentialId,
            rpId = creationOptions.rp.id,
            userId = creationOptions.user.id,
        )
    }

    @SuppressLint("RestrictedApi")
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun registerPasskey(
        credentialId: Key,
        keyPair: KeyPair,
        creationOptions: PublicKeyCredentialCreationOptions,
        callingAppInfo: CallingAppInfo?,
        clientDataHash: ByteArray?,
    ): JSONObject {

        val attestationResponse = AuthenticatorAttestationResponse(
            requestOptions = creationOptions,
            credentialId = credentialId.data,
            credentialPublicKey = (keyPair.public as ECPublicKey).coseEncode(),
            origin = appInfoToOrigin(callingAppInfo!!),
            clientDataHash = clientDataHash,
            up = true,
            uv = true,
            be = true,
            bs = true,
            packageName = callingAppInfo.packageName,
        )

        val credential = FidoPublicKeyCredential(
            rawId = credentialId.data,
            response = attestationResponse,
            authenticatorAttachment = "platform",
        )

        val credentialJson = JSONObject(credential.json())
        val responseJson = credentialJson.getJSONObject("response")
        if (clientDataHash != null && !responseJson.has("clientDataJSON")) {
            responseJson.put(
                "clientDataJSON",
                attestationResponse.clientJson.toString().toByteArray().toBase64StringUrlSafe(),
            )
        }
        val decodedAttestation = Cbor().decode(attestationResponse.attestationObject) as? Map<*, *>
        val authDataBytes = decodedAttestation?.get("authData") as? ByteArray
        if (authDataBytes != null && !responseJson.has("authenticatorData")) {
            responseJson.put("authenticatorData", authDataBytes.toBase64StringUrlSafe())
        }
        if (!responseJson.has("publicKey")) {
            responseJson.put("publicKey", keyPair.public.encoded.toBase64StringUrlSafe())
        }
        if (!responseJson.has("publicKeyAlgorithm")) {
            responseJson.put("publicKeyAlgorithm", -7) // ES256
        }

        Logger.d("PK", attestationResponse.clientJson.toString(4))
        Logger.d("PK", attestationResponse.json().toString(4))

        return credentialJson
    }

    @SuppressLint("RestrictedApi")
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun authenticatePasskey(
        passkeyConfig: PasskeyConfig,
        passkeyKeyPair: PasskeyKeyPair,
        requestOptions: PublicKeyCredentialRequestOptions,
        callingAppInfo: CallingAppInfo?,
        clientDataHash: ByteArray?,
    ): JSONObject {
        try {
            val origin = callingAppInfo?.let { appInfoToOrigin(it) } ?: ""
            val assertionResponse = AuthenticatorAssertionResponse(
                requestOptions = requestOptions,
                credentialId = passkeyConfig.getCredentialIdBytes(),
                origin = origin,
                up = true,
                uv = true,
                be = true,
                bs = true,
                userHandle = passkeyConfig.getUserIdBytes(),
                packageName = callingAppInfo?.packageName,
                clientDataHash = clientDataHash,
            )

            assertionResponse.signature = signAssertion(
                passkeyKeyPair.keyPair.private,
                assertionResponse.dataToSign(),
            )

            val credential = FidoPublicKeyCredential(
                rawId = passkeyConfig.getCredentialIdBytes(),
                response = assertionResponse,
                authenticatorAttachment = "platform",
            )

            val credentialJson = JSONObject(credential.json())
            val responseJson = credentialJson.getJSONObject("response")
            if (clientDataHash != null && !responseJson.has("clientDataJSON")) {
                responseJson.put(
                    "clientDataJSON",
                    assertionResponse.clientJson.toString().toByteArray().toBase64StringUrlSafe(),
                )
            }

            Logger.d("PK", assertionResponse.clientJson.toString(4))
            Logger.d("PK", assertionResponse.json().toString(4))

            return credentialJson
        } finally {
            passkeyKeyPair.clear()
        }
    }

    fun signAssertion(privateKey: PrivateKey, dataToSign: ByteArray): ByteArray {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(privateKey)
        signer.update(dataToSign)
        return signer.sign()
    }

    fun decryptPasskeyConfig(
        key: SecretKeyHolder,
        credential: EncCredential,
    ): PasskeyConfig? {
        val encPasskeyConfig = credential.passkeyData?.encPasskeyConfig ?: return null
        val json = SecretService.decryptCommonString(key, encPasskeyConfig)
        return PasskeyConfig.fromJsonString(json)
    }

    fun decryptPasskeyKeyPair(
        key: SecretKeyHolder,
        credential: EncCredential,
    ): PasskeyKeyPair? {
        val encPasskeyConfig = credential.passkeyData?.encPasskeyConfig ?: return null
        val json = SecretService.decryptCommonString(key, encPasskeyConfig)
        return PasskeyConfig.keyPairFromJsonString(json)
    }

    @SuppressLint("RestrictedApi")
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun buildPasskeyCredentialEntries(
        context: Context,
        request: BeginGetCredentialRequest,
        key: SecretKeyHolder,
    ): List<CredentialEntry> {
        val app = context.applicationContext as YapmApp
        val passkeyCredentials = app.credentialRepository.getAllWithPasskeySync()
        if (passkeyCredentials.isEmpty()) {
            return emptyList()
        }

        val decryptedPasskeys = passkeyCredentials.mapNotNull { cred ->
            decryptPasskeyConfig(key, cred)?.let { config -> cred to config }
        }
        if (decryptedPasskeys.isEmpty()) {
            return emptyList()
        }

        val entries = mutableListOf<CredentialEntry>()
        for (option in request.beginGetCredentialOptions) {
            if (option !is BeginGetPublicKeyCredentialOption) {
                continue
            }
            val requestOptions = try {
                PublicKeyCredentialRequestOptions(option.requestJson)
            } catch (e: Exception) {
                Logger.w("PK", "Failed to parse BeginGetPublicKeyCredentialOption requestJson", e)
                continue
            }
            val allowCredentialIds = extractAllowCredentialIds(option.requestJson)
            val matching = filterMatchingPasskeys(
                passkeys = decryptedPasskeys,
                rpId = requestOptions.rpId,
                allowCredentialIds = allowCredentialIds,
            )

            matching.forEachIndexed { index, (credential, _) ->
                val credentialName = SecretService.decryptCommonString(key, credential.name)
                val credentialUser = SecretService.decryptCommonString(key, credential.user)
                val entryUsername = credentialUser.ifEmpty { "?" }
                val displayName = credentialName.takeIf { it.isNotBlank() }
                val requestCode = REQ_CODE_FOR_GET_PASSKEY_BASE + (credential.id ?: index)
                val pendingIntent = createPasskeyPendingIntent(
                    context = context,
                    activityClass = PasskeyAuthActivity::class.java,
                    action = Constants.ACTION_GET_PASSKEY,
                    requestCode = requestCode,
                    credentialId = credential.id,
                )
                entries.add(
                    PublicKeyCredentialEntry(
                        context = context,
                        username = entryUsername,
                        pendingIntent = pendingIntent,
                        beginGetPublicKeyCredentialOption = option,
                        displayName = displayName,
                    )
                )
            }
        }
        return entries
    }

    fun filterMatchingPasskeys(
        passkeys: List<Pair<EncCredential, PasskeyConfig>>,
        rpId: String,
        allowCredentialIds: Set<String>,
    ): List<Pair<EncCredential, PasskeyConfig>> {
        if (rpId.isBlank()) {
            return emptyList()
        }
        return passkeys.filter { (_, config) ->
            config.rpId == rpId &&
                (allowCredentialIds.isEmpty() ||
                    allowCredentialIds.contains(normalizeBase64Url(config.credentialId)))
        }
    }

    fun extractAllowCredentialIds(requestJson: String): Set<String> {
        return try {
            val root = JsonParser.parseString(requestJson).asJsonObject
            val allowList = root.getAsJsonArray("allowCredentials") ?: return emptySet()
            val ids = LinkedHashSet<String>(allowList.size())
            for (element in allowList) {
                val item = if (element.isJsonObject) element.asJsonObject else continue
                val type = item.get("type")?.asString ?: "public-key"
                val id = item.get("id")?.asString ?: ""
                if (type == "public-key" && id.isNotBlank()) {
                    ids.add(normalizeBase64Url(id))
                }
            }
            ids
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun createPasskeyPendingIntent(
        context: Context,
        activityClass: Class<*>,
        action: String,
        requestCode: Int,
        credentialId: Int? = null,
    ): PendingIntent {
        val intent = Intent(context, activityClass)
            .setPackage(context.packageName)
            .setAction(action)
        intent.putExtra(SecureActivity.SecretChecker.fromPasskey, true)
        if (credentialId != null) {
            intent.putExtra(EncCredential.EXTRA_CREDENTIAL_ID, credentialId)
        }
        return PendingIntent.getActivity(
            context.applicationContext,
            requestCode,
            intent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun normalizeBase64Url(encoded: String): String {
        return PasskeyConfig.normalizeBase64Url(encoded)
    }

    fun buildCxfJson(
        key: SecretKeyHolder,
        credential: EncCredential,
        passkeyConfigOverride: PasskeyConfig? = null,
    ): Pair<PasskeyConfig, String>? {
        val config = passkeyConfigOverride ?: decryptPasskeyConfig(key, credential) ?: return null
        val passkeyKeyPair = decryptPasskeyKeyPair(key, credential)
        return try {
            if (passkeyKeyPair == null) {
                return null
            }
            val credentialName = SecretService.decryptCommonString(key, credential.name)
            val credentialUser = SecretService.decryptCommonString(key, credential.user)
            val website = SecretService.decryptCommonString(key, credential.website)
            val cxfJson = config.toCxfJsonString(
                keyPair = passkeyKeyPair.keyPair,
                userName = credentialUser,
                itemTitle = credentialName,
                website = website,
            )
            config to cxfJson
        } finally {
            passkeyKeyPair?.clear()
        }
    }

    fun createCxfQrCodeIntent(
        context: Context,
        key: SecretKeyHolder,
        credential: EncCredential,
        passkeyConfigOverride: PasskeyConfig? = null,
    ): Intent? {
        val (config, cxfJson) = buildCxfJson(key, credential, passkeyConfigOverride) ?: return null
        val credentialUser = SecretService.decryptCommonString(key, credential.user)
        val qrHeader = if (credentialUser.isNotBlank()) "${config.rpId} ($credentialUser)" else config.rpId

        val tempKey = SecretService.getAndroidSecretKey(AndroidKey.ALIAS_KEY_TRANSPORT, context)
        val encHead = SecretService.encryptCommonString(tempKey, context.getString(R.string.passkey_config_headline))
        val encSub = SecretService.encryptCommonString(tempKey, context.getString(R.string.passkey_exported_desc))
        val encQrcHeader = SecretService.encryptCommonString(tempKey, qrHeader)
        val encQrc = SecretService.encryptCommonString(tempKey, cxfJson)

        val qrIntent = Intent(context, QrCodeActivity::class.java)
        credential.id?.let { qrIntent.putExtra(EncCredential.EXTRA_CREDENTIAL_ID, it) }
        qrIntent.putEncryptedExtra(QrCodeActivity.EXTRA_HEADLINE, encHead)
        qrIntent.putEncryptedExtra(QrCodeActivity.EXTRA_SUBTEXT, encSub)
        qrIntent.putEncryptedExtra(QrCodeActivity.EXTRA_QRCODE_HEADER, encQrcHeader)
        qrIntent.putEncryptedExtra(QrCodeActivity.EXTRA_QRCODE, encQrc)
        qrIntent.putExtra(QrCodeActivity.EXTRA_COLOR, Color.RED)
        qrIntent.putExtra(NfcActivity.EXTRA_WITH_APP_RECORD, true)
        return qrIntent
    }

    fun exportPasskeyAsCxf(
        key: SecretKeyHolder,
        credential: EncCredential,
    ): String? {
        if (credential.passkeyData == null) {
            return null
        }
        return buildCxfJson(key, credential)?.second
    }

    fun packPasskey(
        key: SecretKeyHolder,
        credential: EncCredential,
    ): String? {
        if (credential.passkeyData == null) {
            return null
        }
        val config = decryptPasskeyConfig(key, credential) ?: return null
        val passkeyKeyPair = decryptPasskeyKeyPair(key, credential)
        return try {
            if (passkeyKeyPair == null) {
                return null
            }
            config.toPackedString(passkeyKeyPair.keyPair)
        } finally {
            passkeyKeyPair?.clear()
        }
    }

    fun createPasskeyDataFromPacked(
        key: SecretKeyHolder,
        packed: String?,
    ): PasskeyData? {
        val (config, passkeyKeyPair) = PasskeyConfig.fromPackedString(packed) ?: return null
        return encryptPasskeyConfigAndKeyPair(key, config, passkeyKeyPair)
    }

    fun createPasskeyDataFromCxf(
        key: SecretKeyHolder,
        cxfJson: String?,
    ): PasskeyData? {
        val (config, passkeyKeyPair) = PasskeyConfig.fromCxfJsonString(cxfJson) ?: return null
        return encryptPasskeyConfigAndKeyPair(key, config, passkeyKeyPair)
    }

    fun createPasskeyDataFromImport(
        key: SecretKeyHolder,
        rawPasskey: String?,
    ): PasskeyData? {
        if (rawPasskey.isNullOrBlank()) {
            return null
        }
        return if (rawPasskey.trimStart().startsWith("{")) {
            createPasskeyDataFromCxf(key, rawPasskey)
        } else {
            createPasskeyDataFromPacked(key, rawPasskey)
        }
    }

    private fun encryptPasskeyConfigAndKeyPair(
        key: SecretKeyHolder,
        config: PasskeyConfig,
        passkeyKeyPair: PasskeyKeyPair,
    ): PasskeyData {
        return try {
            val json = config.toJsonString(passkeyKeyPair.keyPair)
            PasskeyData(SecretService.encryptCommonString(key, json))
        } finally {
            passkeyKeyPair.clear()
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun appInfoToOrigin(info: CallingAppInfo): String {
        val certHash = info.signingInfo.apkContentsSigners[0].toByteArray().sha256()
        return "android:apk-key-hash:${certHash.toBase64StringUrlSafe()}"
    }
}
