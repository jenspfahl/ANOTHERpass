package de.jepfa.yapm.model.passkey

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.jepfa.yapm.model.Clearable
import de.jepfa.yapm.model.secret.Key
import java.security.KeyFactory
import java.security.KeyPair
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Wraps an explicitly deserialized EC [KeyPair] and destroys the private key in [clear].
 */
class PasskeyKeyPair(
    val keyPair: KeyPair,
) : Clearable {

    override fun clear() {
        try {
            keyPair.private.destroy()
        } catch (_: Exception) {
            // Some JCA providers do not support PrivateKey.destroy()
        }
    }
}

/**
 * Plaintext passkey metadata serialized as JSON before encrypting into [de.jepfa.yapm.model.encrypted.PasskeyData].
 *
 * Key pair material is intentionally excluded from common deserialization ([fromJsonString]) so
 * filtering and listing operations never materialize private keys in memory; use [keyPairFromJsonString]
 * only when signing an assertion.
 */
data class PasskeyConfig(
    val credentialId: String,
    val rpId: String,
    val userId: String,
    val userName: String,
    val userDisplayName: String,
) {

    fun toJsonString(keyPair: KeyPair): String {
        val privateKeyEncoded = keyPair.private.encoded
        val publicKeyEncoded = keyPair.public.encoded
        try {
            val json = JsonObject()
            json.addProperty(FIELD_CREDENTIAL_ID, credentialId)
            json.addProperty(FIELD_PRIVATE_KEY, encodeUrlSafeBase64(privateKeyEncoded))
            json.addProperty(FIELD_PUBLIC_KEY, encodeUrlSafeBase64(publicKeyEncoded))
            json.addProperty(FIELD_RP_ID, rpId)
            json.addProperty(FIELD_USER_ID, userId)
            json.addProperty(FIELD_USER_NAME, userName)
            json.addProperty(FIELD_USER_DISPLAY_NAME, userDisplayName)
            return json.toString()
        } finally {
            privateKeyEncoded.fill(0)
            publicKeyEncoded.fill(0)
        }
    }

    fun getCredentialIdBytes(): ByteArray {
        return decodeUrlSafeBase64(credentialId)
    }

    fun getCredentialIdKey(): Key {
        return Key(getCredentialIdBytes())
    }

    fun getUserIdBytes(): ByteArray {
        return decodeUrlSafeBase64(userId)
    }

    companion object {
        private const val EC_KEY_ALGORITHM = "EC"
        private const val FIELD_CREDENTIAL_ID = "credentialId"
        private const val FIELD_PRIVATE_KEY = "privateKey"
        private const val FIELD_PUBLIC_KEY = "publicKey"
        private const val FIELD_RP_ID = "rpId"
        private const val FIELD_USER_ID = "userId"
        private const val FIELD_USER_NAME = "userName"
        private const val FIELD_USER_DISPLAY_NAME = "userDisplayName"

        fun create(
            credentialId: Key,
            rpId: String,
            userId: ByteArray,
            userName: String,
            userDisplayName: String,
        ): PasskeyConfig {
            return PasskeyConfig(
                credentialId = encodeUrlSafeBase64(credentialId.data),
                rpId = rpId,
                userId = encodeUrlSafeBase64(userId),
                userName = userName,
                userDisplayName = userDisplayName,
            )
        }

        /**
         * Deserializes passkey metadata only, excluding private and public keys.
         */
        fun fromJsonString(json: String): PasskeyConfig? {
            return try {
                val obj = JsonParser.parseString(json).asJsonObject
                val credentialId = obj.get(FIELD_CREDENTIAL_ID)?.asString ?: return null
                val rpId = obj.get(FIELD_RP_ID)?.asString ?: return null
                val userId = obj.get(FIELD_USER_ID)?.asString ?: return null
                val userName = obj.get(FIELD_USER_NAME)?.asString ?: return null
                val userDisplayName = obj.get(FIELD_USER_DISPLAY_NAME)?.asString ?: ""

                if (credentialId.isBlank()
                    || rpId.isBlank()
                    || userId.isBlank()
                    || userName.isBlank()
                ) {
                    return null
                }

                PasskeyConfig(
                    credentialId = credentialId,
                    rpId = rpId,
                    userId = userId,
                    userName = userName,
                    userDisplayName = userDisplayName,
                )
            } catch (_: Exception) {
                null
            }
        }

        /**
         * Explicitly deserializes the EC [KeyPair] from stored passkey JSON.
         * Callers must invoke [PasskeyKeyPair.clear] once the key pair is no longer needed.
         */
        fun keyPairFromJsonString(json: String): PasskeyKeyPair? {
            var privateKeyBytes = ByteArray(0)
            var publicKeyBytes = ByteArray(0)
            return try {
                val obj = JsonParser.parseString(json).asJsonObject
                val encodedPrivate = obj.get(FIELD_PRIVATE_KEY)?.asString ?: return null
                val encodedPublic = obj.get(FIELD_PUBLIC_KEY)?.asString ?: return null
                if (encodedPrivate.isBlank() || encodedPublic.isBlank()) {
                    return null
                }

                privateKeyBytes = decodeUrlSafeBase64(encodedPrivate)
                publicKeyBytes = decodeUrlSafeBase64(encodedPublic)

                val keyFactory = KeyFactory.getInstance(EC_KEY_ALGORITHM)
                val restoredPrivateKey = keyFactory.generatePrivate(PKCS8EncodedKeySpec(privateKeyBytes))
                val restoredPublicKey = keyFactory.generatePublic(X509EncodedKeySpec(publicKeyBytes))
                PasskeyKeyPair(KeyPair(restoredPublicKey, restoredPrivateKey))
            } catch (_: Exception) {
                null
            } finally {
                privateKeyBytes.fill(0)
                publicKeyBytes.fill(0)
            }
        }

        fun encodeUrlSafeBase64(bytes: ByteArray): String {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        fun decodeUrlSafeBase64(encoded: String): ByteArray {
            return Base64.getUrlDecoder().decode(encoded)
        }
    }
}
