package de.jepfa.yapm.model.passkey

import de.jepfa.yapm.model.secret.Key
import org.junit.Assert
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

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
}
