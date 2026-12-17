package de.jepfa.yapm.model.passkey

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.JsonSerializer
import de.jepfa.yapm.model.export.DecryptedExportableCredential
import de.jepfa.yapm.model.export.PlainShareableCredential
import de.jepfa.yapm.model.secret.Key
import de.jepfa.yapm.model.secret.Password
import org.junit.Assert
import org.junit.Test
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

class PasskeyConfigTest {

    @Test
    fun testMetadataDeserializationExcludesKeysAndExplicitKeyPairRoundtripsAndClears() {
        val keyPairGen = KeyPairGenerator.getInstance("EC")
        keyPairGen.initialize(ECGenParameterSpec("secp256r1"))
        val keyPair = keyPairGen.genKeyPair()

        val credentialIdBytes = ByteArray(32) { it.toByte() }
        val userIdBytes = byteArrayOf(10, 20, 30, 40, 50)

        val original = PasskeyConfig.create(
            credentialId = Key(credentialIdBytes),
            rpId = "webauthn.io",
            userId = userIdBytes,
            userName = "alice@example.com",
            userDisplayName = "Alice",
        )

        val json = original.toJsonString(keyPair)
        val parsedMetadata = PasskeyConfig.fromJsonString(json)

        Assert.assertNotNull(parsedMetadata)
        Assert.assertEquals(original, parsedMetadata)
        Assert.assertArrayEquals(credentialIdBytes, parsedMetadata!!.getCredentialIdBytes())
        Assert.assertArrayEquals(credentialIdBytes, parsedMetadata.getCredentialIdKey().data)
        Assert.assertArrayEquals(userIdBytes, parsedMetadata.getUserIdBytes())

        // Metadata-only config without keys still parses cleanly when keys are absent
        val jsonWithoutKeys =
            """{"credentialId":"${original.credentialId}","rpId":"webauthn.io","userId":"${original.userId}","userName":"alice@example.com","userDisplayName":"Alice"}"""
        Assert.assertEquals(original, PasskeyConfig.fromJsonString(jsonWithoutKeys))
        Assert.assertNull(PasskeyConfig.keyPairFromJsonString(jsonWithoutKeys))

        val passkeyKeyPair = PasskeyConfig.keyPairFromJsonString(json)
        Assert.assertNotNull(passkeyKeyPair)
        val restoredKeyPair = passkeyKeyPair!!.keyPair
        Assert.assertArrayEquals(keyPair.private.encoded, restoredKeyPair.private.encoded)
        Assert.assertArrayEquals(keyPair.public.encoded, restoredKeyPair.public.encoded)

        val challenge = "test-challenge".toByteArray()
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(restoredKeyPair.private)
        signer.update(challenge)
        val signature = signer.sign()

        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(restoredKeyPair.public)
        verifier.update(challenge)
        Assert.assertTrue(verifier.verify(signature))

        passkeyKeyPair.clear()
    }

    @Test
    fun testInvalidJsonReturnsNull() {
        Assert.assertNull(PasskeyConfig.fromJsonString("not-json"))
        Assert.assertNull(PasskeyConfig.fromJsonString("{}"))
        Assert.assertNull(
            PasskeyConfig.fromJsonString(
                """{"credentialId":"","rpId":"webauthn.io","userId":"c","userName":"u","userDisplayName":"U"}"""
            )
        )
        Assert.assertNull(PasskeyConfig.keyPairFromJsonString("not-json"))
        Assert.assertNull(PasskeyConfig.keyPairFromJsonString("""{"privateKey":"","publicKey":"b"}"""))
    }

    @Test
    fun testPemFormatting() {
        val keyPairGen = KeyPairGenerator.getInstance("EC")
        keyPairGen.initialize(ECGenParameterSpec("secp256r1"))
        val keyPair = keyPairGen.genKeyPair()

        val publicPem = PasskeyConfig.formatPublicKeyPem(keyPair.public)
        Assert.assertTrue(publicPem.startsWith("-----BEGIN PUBLIC KEY-----\n"))
        Assert.assertTrue(publicPem.endsWith("\n-----END PUBLIC KEY-----"))

        val privatePem = PasskeyConfig.formatPrivateKeyPem(keyPair.private)
        Assert.assertTrue(privatePem.startsWith("-----BEGIN PRIVATE KEY-----\n"))
        Assert.assertTrue(privatePem.endsWith("\n-----END PRIVATE KEY-----"))
    }

    @Test
    fun testCxfJsonExportIncludesAllPasskeyFields() {
        val keyPairGen = KeyPairGenerator.getInstance("EC")
        keyPairGen.initialize(ECGenParameterSpec("secp256r1"))
        val keyPair = keyPairGen.genKeyPair()

        val credentialIdBytes = ByteArray(32) { it.toByte() }
        val userIdBytes = byteArrayOf(1, 2, 3, 4)

        val config = PasskeyConfig.create(
            credentialId = Key(credentialIdBytes),
            rpId = "webauthn.io",
            userId = userIdBytes,
            userName = "alice@example.com",
            userDisplayName = "Alice",
        )

        val cxfJson = config.toCxfJsonString(
            keyPair = keyPair,
            itemTitle = "Webauthn Test",
            website = "https://webauthn.io",
            timestampSeconds = 1700000000L,
        )

        val root = JsonParser.parseString(cxfJson).asJsonObject
        val version = root.getAsJsonObject("version")
        Assert.assertEquals(1, version.get("major").asInt)
        Assert.assertEquals(0, version.get("minor").asInt)
        Assert.assertEquals("de.jepfa.yapm", root.get("exporterRpId").asString)
        Assert.assertEquals("ANOTHERpass", root.get("exporterDisplayName").asString)
        Assert.assertEquals(1700000000L, root.get("timestamp").asLong)

        val account = root.getAsJsonArray("accounts")[0].asJsonObject
        Assert.assertEquals(config.userId, account.get("id").asString)
        Assert.assertEquals("alice@example.com", account.get("username").asString)

        val item = account.getAsJsonArray("items")[0].asJsonObject
        Assert.assertEquals("Webauthn Test", item.get("title").asString)
        Assert.assertEquals("https://webauthn.io", item.getAsJsonObject("scope").getAsJsonArray("urls")[0].asString)

        val cred = item.getAsJsonArray("credentials")[0].asJsonObject
        Assert.assertEquals("passkey", cred.get("type").asString)
        Assert.assertEquals(config.credentialId, cred.get("credentialId").asString)
        Assert.assertEquals("webauthn.io", cred.get("rpId").asString)
        Assert.assertEquals("alice@example.com", cred.get("username").asString)
        Assert.assertEquals("Alice", cred.get("userDisplayName").asString)
        Assert.assertEquals(config.userId, cred.get("userHandle").asString)

        val decodedPkcs8 = Base64.getUrlDecoder().decode(cred.get("key").asString)
        val restoredPrivate = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(decodedPkcs8))
        Assert.assertArrayEquals(keyPair.private.encoded, restoredPrivate.encoded)
    }

    @Test
    fun testCompactPackingRoundtripAndSizeOptimization() {
        val keyPairGen = KeyPairGenerator.getInstance("EC")
        keyPairGen.initialize(ECGenParameterSpec("secp256r1"))
        val keyPair = keyPairGen.genKeyPair()

        val credentialIdBytes = ByteArray(32) { (it + 7).toByte() }
        val userIdBytes = "webauthn-user-id".toByteArray()

        val redundantMetadataConfig = PasskeyConfig.create(
            credentialId = Key(credentialIdBytes),
            rpId = "webauthn.io",
            userId = userIdBytes,
            userName = "jens",
            userDisplayName = "jens",
        )

        val fullJsonSize = redundantMetadataConfig.toJsonString(keyPair).length
        val packedCompact = redundantMetadataConfig.toPackedString(keyPair, fallbackUserName = "jens")

        Assert.assertTrue(
            "Expected packed passkey (${packedCompact.length} chars) to be much smaller than raw JSON ($fullJsonSize chars)",
            packedCompact.length < 150 && packedCompact.length * 2 < fullJsonSize
        )

        val restored = PasskeyConfig.fromPackedString(packedCompact, fallbackUserName = "jens")
        Assert.assertNotNull(restored)
        val (restoredConfig, restoredKeyPair) = restored!!
        Assert.assertEquals(redundantMetadataConfig, restoredConfig)
        Assert.assertArrayEquals(keyPair.public.encoded, restoredKeyPair.keyPair.public.encoded)
        Assert.assertEquals(
            (keyPair.private as ECPrivateKey).s,
            (restoredKeyPair.keyPair.private as ECPrivateKey).s,
        )

        // Verify signature compatibility across original and reconstructed key pairs
        val challenge = "compact-pack-challenge".toByteArray()
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(restoredKeyPair.keyPair.private)
        signer.update(challenge)
        val sig = signer.sign()

        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(keyPair.public)
        verifier.update(challenge)
        Assert.assertTrue(verifier.verify(sig))

        // Verify JSON storage roundtrip using the restored KeyPair
        val reserialized = restoredConfig.toJsonString(restoredKeyPair.keyPair)
        val reloadedKeyPair = PasskeyConfig.keyPairFromJsonString(reserialized)!!
        Assert.assertArrayEquals(keyPair.public.encoded, reloadedKeyPair.keyPair.public.encoded)
        reloadedKeyPair.clear()
        restoredKeyPair.clear()

        // Distinct userName + userDisplayName with underscores, spaces, and Unicode
        val customConfig = PasskeyConfig.create(
            credentialId = Key(credentialIdBytes),
            rpId = "sub_domain.example.com",
            userId = userIdBytes,
            userName = "alice_123|test",
            userDisplayName = "Alice Display \uD83D\uDD11",
        )
        val packedCustom = customConfig.toPackedString(keyPair, fallbackUserName = "different_account")
        val restoredCustom = PasskeyConfig.fromPackedString(packedCustom, fallbackUserName = "different_account")
        Assert.assertNotNull(restoredCustom)
        Assert.assertEquals(customConfig, restoredCustom!!.first)
        restoredCustom.second.clear()

        // Invalid packed payloads return null
        Assert.assertNull(PasskeyConfig.fromPackedString(null))
        Assert.assertNull(PasskeyConfig.fromPackedString(""))
        Assert.assertNull(PasskeyConfig.fromPackedString("!!!"))
        Assert.assertNull(PasskeyConfig.fromPackedString(packedCompact.substring(0, 12)))
    }

    @Test
    fun testExportableCredentialJsonOmitsNullPasskeyAndSerializesPasskeyField() {
        val gson = GsonBuilder()
            .registerTypeAdapter(
                Password::class.java,
                JsonSerializer<Password> { src, _, _ ->
                    JsonPrimitive(Base64.getEncoder().encodeToString(src.data))
                },
            )
            .create()

        val pcrWithoutPasskey = PlainShareableCredential(
            ui = "uid",
            n = "Site",
            aI = "",
            u = "user",
            p = Password("ab"),
            w = "https://example.com",
            e = null,
            o = null,
        )
        val pcrWithoutJson = JsonParser.parseString(gson.toJson(pcrWithoutPasskey)).asJsonObject
        Assert.assertFalse(pcrWithoutJson.has(PlainShareableCredential.ATTRIB_PASSKEY))

        val pcrWithPasskey = pcrWithoutPasskey.copy(pk = "packedValue")
        val pcrWithJson = JsonParser.parseString(gson.toJson(pcrWithPasskey)).asJsonObject
        Assert.assertEquals("packedValue", pcrWithJson.get(PlainShareableCredential.ATTRIB_PASSKEY).asString)

        val ecrWithoutPasskey = DecryptedExportableCredential(
            i = 1,
            ui = "uid",
            n = "Site",
            aI = "",
            u = "user",
            p = Password("ab"),
            w = "https://example.com",
            l = "",
            e = null,
            o = null,
            v = false,
            m = null,
            a = false,
        )
        val ecrWithoutJson = JsonParser.parseString(gson.toJson(ecrWithoutPasskey)).asJsonObject
        Assert.assertFalse(ecrWithoutJson.has(DecryptedExportableCredential.ATTRIB_PASSKEY))

        val ecrWithPasskey = ecrWithoutPasskey.copy(pk = "packedValue")
        val ecrWithJson = JsonParser.parseString(gson.toJson(ecrWithPasskey)).asJsonObject
        Assert.assertEquals("packedValue", ecrWithJson.get(DecryptedExportableCredential.ATTRIB_PASSKEY).asString)
    }

    @Test
    fun testPrivateKeyPemParsingAndBase64UrlNormalization() {
        val keyPairGen = KeyPairGenerator.getInstance("EC")
        keyPairGen.initialize(ECGenParameterSpec("secp256r1"))
        val keyPair = keyPairGen.genKeyPair()

        val pem = PasskeyConfig.formatPrivateKeyPem(keyPair.private)
        val restored = PasskeyConfig.keyPairFromPrivateKeyPem(pem)
        Assert.assertNotNull(restored)
        Assert.assertArrayEquals(keyPair.public.encoded, restored!!.keyPair.public.encoded)
        Assert.assertEquals(
            (keyPair.private as ECPrivateKey).s,
            (restored.keyPair.private as ECPrivateKey).s,
        )
        restored.clear()

        Assert.assertNull(PasskeyConfig.keyPairFromPrivateKeyPem(""))
        Assert.assertNull(PasskeyConfig.keyPairFromPrivateKeyPem("not-pem"))

        val raw = byteArrayOf(0x00, 0xFF.toByte(), 0x3E, 0x3F)
        val standardB64 = Base64.getEncoder().encodeToString(raw)
        val expectedUrlB64 = PasskeyConfig.encodeUrlSafeBase64(raw)
        Assert.assertEquals(expectedUrlB64, PasskeyConfig.normalizeBase64Url(standardB64))
    }

    @Test
    fun testCxfJsonRoundtripAndExternalFormats() {
        val keyPairGen = KeyPairGenerator.getInstance("EC")
        keyPairGen.initialize(ECGenParameterSpec("secp256r1"))
        val keyPair = keyPairGen.genKeyPair()

        val credIdBytes = ByteArray(32) { (it * 5 + 3).toByte() }
        val userIdBytes = byteArrayOf(-1, 0, 12, 34, 56, -77)
        val originalConfig = PasskeyConfig.create(
            credentialId = Key(credIdBytes),
            rpId = "example.org",
            userId = userIdBytes,
            userName = "bob@example.org",
            userDisplayName = "Bob Example",
        )

        // 1. Roundtrip from toCxfJsonString
        val cxfJson = originalConfig.toCxfJsonString(
            keyPair = keyPair,
            itemTitle = "Example Account",
            website = "https://app.example.org/login",
        )
        val restored = PasskeyConfig.fromCxfJsonString(cxfJson)
        Assert.assertNotNull(restored)
        val (restoredConfig, restoredKeyPair) = restored!!
        Assert.assertEquals(originalConfig, restoredConfig)
        Assert.assertArrayEquals(keyPair.public.encoded, restoredKeyPair.keyPair.public.encoded)
        Assert.assertEquals(
            (keyPair.private as ECPrivateKey).s,
            (restoredKeyPair.keyPair.private as ECPrivateKey).s,
        )
        restoredKeyPair.clear()

        // 2. External CXF with padded standard Base64, rpId inferred from scope.urls, username inferred from account
        val stdCredId = Base64.getEncoder().encodeToString(credIdBytes)
        val stdUserHandle = Base64.getEncoder().encodeToString(userIdBytes)
        val stdKey = Base64.getEncoder().encodeToString(keyPair.private.encoded)
        val externalCxf = """
            {
              "version": {"major": 1, "minor": 0},
              "accounts": [{
                "id": "$stdUserHandle",
                "username": "bob@example.org",
                "items": [{
                  "id": "$stdCredId",
                  "title": "External",
                  "scope": {"urls": ["https://auth.example.com/sign-in"]},
                  "credentials": [{
                    "type": "passkey",
                    "credentialId": "$stdCredId",
                    "userHandle": "$stdUserHandle",
                    "key": "$stdKey"
                  }]
                }]
              }]
            }
        """.trimIndent()
        val extRestored = PasskeyConfig.fromCxfJsonString(externalCxf)
        Assert.assertNotNull(extRestored)
        val (extConfig, extKeyPair) = extRestored!!
        Assert.assertEquals(originalConfig.credentialId, extConfig.credentialId)
        Assert.assertEquals("auth.example.com", extConfig.rpId)
        Assert.assertEquals(originalConfig.userId, extConfig.userId)
        Assert.assertEquals("bob@example.org", extConfig.userName)
        Assert.assertEquals("bob@example.org", extConfig.userDisplayName)
        Assert.assertArrayEquals(keyPair.public.encoded, extKeyPair.keyPair.public.encoded)
        extKeyPair.clear()

        Assert.assertNull(PasskeyConfig.fromCxfJsonString(null))
        Assert.assertNull(PasskeyConfig.fromCxfJsonString("not-json"))
    }
}
