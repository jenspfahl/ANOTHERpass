package de.jepfa.yapm.model.passkey

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.jepfa.yapm.model.Clearable
import de.jepfa.yapm.model.secret.Key
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.URI
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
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

    /**
     * Serializes this passkey in FIDO Credential Exchange Format (CXF) JSON including all data
     * required for authentication. Callers should ensure [keyPair] is cleared afterward.
     */
    fun toCxfJsonString(
        keyPair: KeyPair,
        itemTitle: String = rpId,
        website: String? = null,
        accountId: String = userId,
        itemId: String = credentialId,
        timestampSeconds: Long = System.currentTimeMillis() / 1000L,
    ): String {
        val privateKeyEncoded = keyPair.private.encoded
        try {
            val version = JsonObject().apply {
                addProperty("major", 1)
                addProperty("minor", 0)
            }

            val credential = JsonObject().apply {
                addProperty("type", "passkey")
                addProperty("credentialId", credentialId)
                addProperty("rpId", rpId)
                addProperty("username", userName)
                addProperty("userDisplayName", userDisplayName)
                addProperty("userHandle", userId)
                addProperty("key", encodeUrlSafeBase64(privateKeyEncoded))
            }

            val rawScope = website?.takeIf { it.isNotBlank() }?.trim()
            val scopeUrl = when {
                rawScope == null -> "https://$rpId"
                rawScope.startsWith("http://") || rawScope.startsWith("https://") -> rawScope
                else -> "https://$rawScope"
            }
            val scope = JsonObject().apply {
                add("urls", JsonArray().apply { add(scopeUrl) })
            }

            val item = JsonObject().apply {
                addProperty("id", itemId)
                addProperty("title", itemTitle.ifBlank { rpId })
                add("scope", scope)
                add("credentials", JsonArray().apply { add(credential) })
            }

            val account = JsonObject().apply {
                addProperty("id", accountId)
                addProperty("username", userName)
                add("collections", JsonArray())
                add("items", JsonArray().apply { add(item) })
            }

            val header = JsonObject().apply {
                add("version", version)
                addProperty("exporterRpId", "de.jepfa.yapm")
                addProperty("exporterDisplayName", "ANOTHERpass")
                addProperty("timestamp", timestampSeconds)
                add("accounts", JsonArray().apply { add(account) })
            }

            return header.toString()
        } finally {
            privateKeyEncoded.fill(0)
        }
    }

    /**
     * Packs metadata and EC keypair into a compact Base64url string for QR export (ECR/PCR).
     * For standard P-256 keys, stores only the 32-byte private scalar and omits redundant
     * username/displayName values when they match [fallbackUserName] or [userName].
     */
    fun toPackedString(
        keyPair: KeyPair,
        fallbackUserName: String = "",
    ): String {
        val out = ByteArrayOutputStream()
        val credentialIdBytes = decodeUrlSafeBase64(credentialId)
        val userIdBytes = decodeUrlSafeBase64(userId)
        val rpIdBytes = rpId.toByteArray(Charsets.UTF_8)

        val omitUserName = fallbackUserName.isNotBlank() && userName == fallbackUserName
        val displayNameEqualsUserName = userDisplayName == userName

        val p256Scalar = extractP256ScalarBytes(keyPair.private)
        var privateKeyFallback = ByteArray(0)
        var publicKeyFallback = ByteArray(0)
        var rawOut = ByteArray(0)
        return try {
            var flags = PACK_VERSION_1
            if (omitUserName) {
                flags = flags or PACK_FLAG_OMIT_USER_NAME
            }
            if (displayNameEqualsUserName) {
                flags = flags or PACK_FLAG_DISPLAY_NAME_EQUALS_USER_NAME
            }
            if (p256Scalar == null) {
                flags = flags or PACK_FLAG_FALLBACK_FULL_KEYS
            }

            out.write(flags)
            writeLengthPrefixed(out, credentialIdBytes)
            writeLengthPrefixed(out, userIdBytes)
            writeLengthPrefixed(out, rpIdBytes)
            if (!omitUserName) {
                writeLengthPrefixed(out, userName.toByteArray(Charsets.UTF_8))
            }
            if (!displayNameEqualsUserName) {
                writeLengthPrefixed(out, userDisplayName.toByteArray(Charsets.UTF_8))
            }
            if (p256Scalar != null) {
                out.write(p256Scalar)
            } else {
                privateKeyFallback = keyPair.private.encoded
                publicKeyFallback = keyPair.public.encoded
                writeLengthPrefixed(out, privateKeyFallback)
                writeLengthPrefixed(out, publicKeyFallback)
            }

            rawOut = out.toByteArray()
            encodeUrlSafeBase64(rawOut)
        } finally {
            credentialIdBytes.fill(0)
            userIdBytes.fill(0)
            p256Scalar?.fill(0)
            privateKeyFallback.fill(0)
            publicKeyFallback.fill(0)
            rawOut.fill(0)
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
        private const val EC_CURVE_P256 = "secp256r1"
        private const val FIELD_CREDENTIAL_ID = "credentialId"
        private const val FIELD_PRIVATE_KEY = "privateKey"
        private const val FIELD_PUBLIC_KEY = "publicKey"
        private const val FIELD_RP_ID = "rpId"
        private const val FIELD_USER_ID = "userId"
        private const val FIELD_USER_NAME = "userName"
        private const val FIELD_USER_DISPLAY_NAME = "userDisplayName"

        private const val PACK_VERSION_MASK = 0xF0
        private const val PACK_VERSION_1 = 0x10
        private const val PACK_FLAG_OMIT_USER_NAME = 0x01
        private const val PACK_FLAG_DISPLAY_NAME_EQUALS_USER_NAME = 0x02
        private const val PACK_FLAG_FALLBACK_FULL_KEYS = 0x04
        private const val PACK_KNOWN_FLAGS_MASK =
            PACK_FLAG_OMIT_USER_NAME or PACK_FLAG_DISPLAY_NAME_EQUALS_USER_NAME or PACK_FLAG_FALLBACK_FULL_KEYS
        private const val P256_SCALAR_BYTES = 32

        private val p256Spec: ECParameterSpec by lazy {
            AlgorithmParameters.getInstance(EC_KEY_ALGORITHM).run {
                init(ECGenParameterSpec(EC_CURVE_P256))
                getParameterSpec(ECParameterSpec::class.java)
            }
        }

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

        fun formatPublicKeyPem(publicKey: PublicKey): String {
            return formatPem("PUBLIC KEY", publicKey.encoded)
        }

        fun formatPrivateKeyPem(privateKey: PrivateKey): String {
            val encoded = privateKey.encoded
            return try {
                formatPem("PRIVATE KEY", encoded)
            } finally {
                encoded.fill(0)
            }
        }

        private fun formatPem(type: String, derBytes: ByteArray): String {
            val base64 = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(derBytes)
            return "-----BEGIN $type-----\n$base64\n-----END $type-----"
        }

        fun decodeUrlSafeBase64(encoded: String): ByteArray {
            return Base64.getUrlDecoder().decode(encoded)
        }

        /**
         * Restores [PasskeyConfig] and its [PasskeyKeyPair] from a compact string created by [toPackedString].
         * Callers must invoke [PasskeyKeyPair.clear] once the key pair is no longer needed.
         */
        fun fromPackedString(
            packed: String?,
            fallbackUserName: String = "",
        ): Pair<PasskeyConfig, PasskeyKeyPair>? {
            if (packed.isNullOrBlank()) {
                return null
            }
            var bytes = ByteArray(0)
            var sBytes = ByteArray(0)
            var privateKeyFallback = ByteArray(0)
            var publicKeyFallback = ByteArray(0)
            return try {
                bytes = decodeUrlSafeBase64(packed)
                if (bytes.isEmpty()) {
                    return null
                }

                var offset = 0
                val header = bytes[offset++].toInt() and 0xFF
                if ((header and PACK_VERSION_MASK) != PACK_VERSION_1) {
                    return null
                }
                val flags = header and 0x0F
                if ((flags and PACK_KNOWN_FLAGS_MASK.inv()) != 0) {
                    return null
                }

                fun readVarUInt(): Int? {
                    var result = 0
                    var shift = 0
                    while (offset < bytes.size && shift <= 14) {
                        val b = bytes[offset++].toInt() and 0xFF
                        result = result or ((b and 0x7F) shl shift)
                        if ((b and 0x80) == 0) {
                            return result
                        }
                        shift += 7
                    }
                    return null
                }

                fun readLengthPrefixed(): ByteArray? {
                    val len = readVarUInt() ?: return null
                    if (len < 0 || offset + len > bytes.size) {
                        return null
                    }
                    return bytes.copyOfRange(offset, offset + len).also { offset += len }
                }

                val credentialIdBytes = readLengthPrefixed() ?: return null
                val userIdBytes = readLengthPrefixed() ?: return null
                val rpIdBytes = readLengthPrefixed() ?: return null
                val userName = if ((flags and PACK_FLAG_OMIT_USER_NAME) != 0) {
                    fallbackUserName
                } else {
                    val nameBytes = readLengthPrefixed() ?: return null
                    String(nameBytes, Charsets.UTF_8)
                }
                val userDisplayName = if ((flags and PACK_FLAG_DISPLAY_NAME_EQUALS_USER_NAME) != 0) {
                    userName
                } else {
                    val displayBytes = readLengthPrefixed() ?: return null
                    String(displayBytes, Charsets.UTF_8)
                }

                val rpId = String(rpIdBytes, Charsets.UTF_8)
                if (credentialIdBytes.isEmpty() || userIdBytes.isEmpty() || rpId.isBlank() || userName.isBlank()) {
                    return null
                }

                val keyFactory = KeyFactory.getInstance(EC_KEY_ALGORITHM)
                val keyPair = if ((flags and PACK_FLAG_FALLBACK_FULL_KEYS) != 0) {
                    privateKeyFallback = readLengthPrefixed() ?: return null
                    publicKeyFallback = readLengthPrefixed() ?: return null
                    if (offset != bytes.size) {
                        return null
                    }
                    val restoredPrivate = keyFactory.generatePrivate(PKCS8EncodedKeySpec(privateKeyFallback))
                    val restoredPublic = keyFactory.generatePublic(X509EncodedKeySpec(publicKeyFallback))
                    KeyPair(restoredPublic, restoredPrivate)
                } else {
                    if (offset + P256_SCALAR_BYTES != bytes.size) {
                        return null
                    }
                    sBytes = bytes.copyOfRange(offset, offset + P256_SCALAR_BYTES)
                    val s = BigInteger(1, sBytes)
                    deriveP256KeyPairFromScalar(keyFactory, s) ?: return null
                }

                val config = PasskeyConfig(
                    credentialId = encodeUrlSafeBase64(credentialIdBytes),
                    rpId = rpId,
                    userId = encodeUrlSafeBase64(userIdBytes),
                    userName = userName,
                    userDisplayName = userDisplayName,
                )
                config to PasskeyKeyPair(keyPair)
            } catch (_: Exception) {
                null
            } finally {
                bytes.fill(0)
                sBytes.fill(0)
                privateKeyFallback.fill(0)
                publicKeyFallback.fill(0)
            }
        }

        fun normalizeBase64Url(encoded: String): String {
            val normalizedInput = encoded.trim().replace('+', '-').replace('/', '_').trimEnd('=')
            return try {
                encodeUrlSafeBase64(Base64.getUrlDecoder().decode(normalizedInput))
            } catch (_: Exception) {
                normalizedInput
            }
        }

        /**
         * Restores [PasskeyConfig] and its [PasskeyKeyPair] from a FIDO Credential Exchange Format
         * (CXF) JSON string. Callers must invoke [PasskeyKeyPair.clear] once the key pair is no
         * longer needed.
         */
        fun fromCxfJsonString(
            cxfJson: String?,
            fallbackUserName: String = "",
        ): Pair<PasskeyConfig, PasskeyKeyPair>? {
            if (cxfJson.isNullOrBlank()) {
                return null
            }
            return try {
                val parsed = JsonParser.parseString(cxfJson)
                if (!parsed.isJsonObject) {
                    return null
                }
                val (credObj, accountUsername, scopeUrl) =
                    findCxfPasskeyCredential(parsed.asJsonObject) ?: return null

                val rawCredentialId = credObj.getNonBlankString("credentialId") ?: return null
                val rawUserHandle = credObj.getNonBlankString("userHandle")
                    ?: credObj.getNonBlankString("userId")
                    ?: return null
                val rpId = credObj.getNonBlankString("rpId")
                    ?: extractHostFromUrl(scopeUrl)
                    ?: return null
                val userName = credObj.getNonBlankString("username")
                    ?: credObj.getNonBlankString("userName")
                    ?: accountUsername?.takeIf { it.isNotBlank() }
                    ?: fallbackUserName.takeIf { it.isNotBlank() }
                    ?: rpId
                val userDisplayName = credObj.getNonBlankString("userDisplayName") ?: userName
                val rawKey = credObj.getNonBlankString("key") ?: return null

                val passkeyKeyPair = if (rawKey.contains("BEGIN PRIVATE KEY")) {
                    keyPairFromPrivateKeyPem(rawKey)
                } else {
                    keyPairFromEncodedPkcs8(rawKey)
                } ?: return null

                val config = PasskeyConfig(
                    credentialId = normalizeBase64Url(rawCredentialId),
                    rpId = rpId,
                    userId = normalizeBase64Url(rawUserHandle),
                    userName = userName,
                    userDisplayName = userDisplayName,
                )
                config to passkeyKeyPair
            } catch (_: Exception) {
                null
            }
        }

        fun keyPairFromPrivateKeyPem(pem: String): PasskeyKeyPair? {
            val body = pem
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replace(Regex("\\s+"), "")
            if (body.isBlank()) {
                return null
            }
            return keyPairFromEncodedPkcs8(body)
        }

        private fun keyPairFromEncodedPkcs8(encoded: String): PasskeyKeyPair? {
            var derBytes = ByteArray(0)
            return try {
                val normalized = encoded.trim().replace('+', '-').replace('/', '_').trimEnd('=')
                derBytes = Base64.getUrlDecoder().decode(normalized)
                keyPairFromPkcs8Bytes(derBytes)
            } catch (_: Exception) {
                null
            } finally {
                derBytes.fill(0)
            }
        }

        private fun keyPairFromPkcs8Bytes(derBytes: ByteArray): PasskeyKeyPair? {
            return try {
                val keyFactory = KeyFactory.getInstance(EC_KEY_ALGORITHM)
                val privateKey = keyFactory.generatePrivate(PKCS8EncodedKeySpec(derBytes)) as? ECPrivateKey
                    ?: return null
                val keyPair = deriveP256KeyPairFromScalar(keyFactory, privateKey.s) ?: return null
                PasskeyKeyPair(keyPair)
            } catch (_: Exception) {
                null
            }
        }

        private fun findCxfPasskeyCredential(root: JsonObject): Triple<JsonObject, String?, String?>? {
            val accounts = root.get("accounts")?.takeIf { it.isJsonArray }?.asJsonArray
            if (accounts != null) {
                for (accountElem in accounts) {
                    val accountObj = accountElem.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val accountUsername = accountObj.getNonBlankString("username")
                    val items = accountObj.get("items")?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
                    findPasskeyInItems(items, accountUsername)?.let { return it }
                }
            }

            val rootItems = root.get("items")?.takeIf { it.isJsonArray }?.asJsonArray
            if (rootItems != null) {
                findPasskeyInItems(rootItems, null)?.let { return it }
            }

            val rootCreds = root.get("credentials")?.takeIf { it.isJsonArray }?.asJsonArray
            if (rootCreds != null) {
                findPasskeyInCredentials(rootCreds)?.let { return Triple(it, null, null) }
            }

            if (isPasskeyCxfCredential(root)) {
                return Triple(root, null, null)
            }
            return null
        }

        private fun findPasskeyInItems(
            items: JsonArray,
            accountUsername: String?,
        ): Triple<JsonObject, String?, String?>? {
            for (itemElem in items) {
                val itemObj = itemElem.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val scopeUrl = itemObj.get("scope")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.get("urls")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?.firstOrNull()?.takeIf { it.isJsonPrimitive }?.asString
                val creds = itemObj.get("credentials")?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
                findPasskeyInCredentials(creds)?.let { return Triple(it, accountUsername, scopeUrl) }
            }
            return null
        }

        private fun findPasskeyInCredentials(creds: JsonArray): JsonObject? {
            for (credElem in creds) {
                val credObj = credElem.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                if (isPasskeyCxfCredential(credObj)) {
                    return credObj
                }
            }
            return null
        }

        private fun isPasskeyCxfCredential(obj: JsonObject): Boolean {
            val type = obj.getNonBlankString("type")
            if (type != null && type != "passkey") {
                return false
            }
            return obj.getNonBlankString("credentialId") != null && obj.getNonBlankString("key") != null
        }

        private fun JsonObject.getNonBlankString(key: String): String? {
            val elem = get(key) ?: return null
            if (!elem.isJsonPrimitive) {
                return null
            }
            return elem.asString.takeIf { it.isNotBlank() }
        }

        private fun extractHostFromUrl(url: String?): String? {
            if (url.isNullOrBlank()) {
                return null
            }
            return try {
                URI(url.trim()).host?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            }
        }

        private fun deriveP256KeyPairFromScalar(keyFactory: KeyFactory, s: BigInteger): KeyPair? {
            val spec = p256Spec
            if (s <= BigInteger.ZERO || s >= spec.order) {
                return null
            }
            val p = (spec.curve.field as ECFieldFp).p
            val publicPoint = ecMultiply(spec.generator, s, spec.curve.a, p)
            if (publicPoint == ECPoint.POINT_INFINITY) {
                return null
            }
            val restoredPrivate = keyFactory.generatePrivate(ECPrivateKeySpec(s, spec))
            val restoredPublic = keyFactory.generatePublic(ECPublicKeySpec(publicPoint, spec))
            return KeyPair(restoredPublic, restoredPrivate)
        }

        private fun writeLengthPrefixed(out: ByteArrayOutputStream, data: ByteArray) {
            var len = data.size
            while (len >= 0x80) {
                out.write((len and 0x7F) or 0x80)
                len = len ushr 7
            }
            out.write(len)
            out.write(data)
        }

        private fun extractP256ScalarBytes(privateKey: PrivateKey): ByteArray? {
            if (privateKey !is ECPrivateKey) {
                return null
            }
            val spec = p256Spec
            val params = privateKey.params ?: return null
            val field = params.curve.field as? ECFieldFp ?: return null
            val specField = spec.curve.field as ECFieldFp
            if (params.order != spec.order || field.p != specField.p) {
                return null
            }
            val s = privateKey.s
            if (s <= BigInteger.ZERO || s >= spec.order) {
                return null
            }
            val raw = s.toByteArray()
            return try {
                val out = ByteArray(P256_SCALAR_BYTES)
                val srcStart = if (raw.size > P256_SCALAR_BYTES && raw[0].toInt() == 0) 1 else 0
                val copyLen = raw.size - srcStart
                if (copyLen > P256_SCALAR_BYTES) {
                    return null
                }
                System.arraycopy(raw, srcStart, out, P256_SCALAR_BYTES - copyLen, copyLen)
                out
            } finally {
                raw.fill(0)
            }
        }

        private fun ecMultiply(point: ECPoint, scalar: BigInteger, a: BigInteger, p: BigInteger): ECPoint {
            var result = point
            for (i in scalar.bitLength() - 2 downTo 0) {
                result = ecDouble(result, a, p)
                if (scalar.testBit(i)) {
                    result = ecAdd(result, point, a, p)
                }
            }
            return result
        }

        private fun ecDouble(pt: ECPoint, a: BigInteger, p: BigInteger): ECPoint {
            if (pt == ECPoint.POINT_INFINITY || pt.affineY == BigInteger.ZERO) {
                return ECPoint.POINT_INFINITY
            }
            val x = pt.affineX
            val y = pt.affineY
            val three = BigInteger.valueOf(3)
            val two = BigInteger.valueOf(2)
            val numerator = three.multiply(x.multiply(x)).add(a).mod(p)
            val denominator = two.multiply(y).mod(p)
            val slope = numerator.multiply(denominator.modInverse(p)).mod(p)
            val rx = slope.multiply(slope).subtract(two.multiply(x)).mod(p)
            val ry = slope.multiply(x.subtract(rx)).subtract(y).mod(p)
            return ECPoint(rx, ry)
        }

        private fun ecAdd(p1: ECPoint, p2: ECPoint, a: BigInteger, p: BigInteger): ECPoint {
            if (p1 == ECPoint.POINT_INFINITY) return p2
            if (p2 == ECPoint.POINT_INFINITY) return p1
            val x1 = p1.affineX
            val y1 = p1.affineY
            val x2 = p2.affineX
            val y2 = p2.affineY
            if (x1 == x2) {
                return if (y1.add(y2).mod(p) == BigInteger.ZERO) {
                    ECPoint.POINT_INFINITY
                } else {
                    ecDouble(p1, a, p)
                }
            }
            val slope = y2.subtract(y1).mod(p).multiply(x2.subtract(x1).mod(p).modInverse(p)).mod(p)
            val rx = slope.multiply(slope).subtract(x1).subtract(x2).mod(p)
            val ry = slope.multiply(x1.subtract(rx)).subtract(y1).mod(p)
            return ECPoint(rx, ry)
        }
    }
}
