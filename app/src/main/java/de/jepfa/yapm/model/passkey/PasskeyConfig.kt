package de.jepfa.yapm.model.passkey

import com.google.gson.Gson
import de.jepfa.yapm.model.secret.Key
import java.security.KeyFactory
import java.security.KeyPair
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Plaintext passkey configuration serialized as JSON before encrypting into [de.jepfa.yapm.model.encrypted.PasskeyData].
 */
data class PasskeyConfig(
    val credentialId: String,
    val privateKey: String,
    val publicKey: String,
    val rpId: String,
    val userId: String,
    val userName: String,
    val userDisplayName: String,
) {

    fun toJsonString(): String {
        return GSON.toJson(this)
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

    fun getKeyPair(): KeyPair {
        val keyFactory = KeyFactory.getInstance(EC_KEY_ALGORITHM)
        val restoredPrivateKey = keyFactory.generatePrivate(
            PKCS8EncodedKeySpec(decodeUrlSafeBase64(privateKey)),
        )
        val restoredPublicKey = keyFactory.generatePublic(
            X509EncodedKeySpec(decodeUrlSafeBase64(publicKey)),
        )
        return KeyPair(restoredPublicKey, restoredPrivateKey)
    }

    companion object {
        private const val EC_KEY_ALGORITHM = "EC"
        private val GSON = Gson()

        fun create(
            credentialId: Key,
            keyPair: KeyPair,
            rpId: String,
            userId: ByteArray,
            userName: String,
            userDisplayName: String,
        ): PasskeyConfig {
            return PasskeyConfig(
                credentialId = encodeUrlSafeBase64(credentialId.data),
                privateKey = encodeUrlSafeBase64(keyPair.private.encoded),
                publicKey = encodeUrlSafeBase64(keyPair.public.encoded),
                rpId = rpId,
                userId = encodeUrlSafeBase64(userId),
                userName = userName,
                userDisplayName = userDisplayName,
            )
        }

        fun fromJsonString(json: String): PasskeyConfig? {
            return try {
                val config = GSON.fromJson(json, PasskeyConfig::class.java) ?: return null
                if (config.credentialId.isBlank()
                    || config.privateKey.isBlank()
                    || config.publicKey.isBlank()
                    || config.rpId.isBlank()
                    || config.userId.isBlank()
                    || config.userName.isBlank()
                ) {
                    return null
                }
                config
            } catch (_: Exception) {
                null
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
