package de.jepfa.yapm.model.passkey

import de.jepfa.yapm.model.secret.Key
import org.junit.Assert
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

class PasskeyConfigTest {

    @Test
    fun testJsonAndKeyPairRoundtrip() {
        val keyPairGen = KeyPairGenerator.getInstance("EC")
        keyPairGen.initialize(ECGenParameterSpec("secp256r1"))
        val keyPair = keyPairGen.genKeyPair()

        val credentialIdBytes = ByteArray(32) { it.toByte() }
        val userIdBytes = byteArrayOf(10, 20, 30, 40, 50)

        val original = PasskeyConfig.create(
            credentialId = Key(credentialIdBytes),
            keyPair = keyPair,
            rpId = "webauthn.io",
            userId = userIdBytes,
            userName = "alice@example.com",
            userDisplayName = "Alice",
        )

        val json = original.toJsonString()
        val parsed = PasskeyConfig.fromJsonString(json)

        Assert.assertNotNull(parsed)
        Assert.assertEquals(original, parsed)
        Assert.assertArrayEquals(credentialIdBytes, parsed!!.getCredentialIdBytes())
        Assert.assertArrayEquals(credentialIdBytes, parsed.getCredentialIdKey().data)
        Assert.assertArrayEquals(userIdBytes, parsed.getUserIdBytes())

        val restoredKeyPair = parsed.getKeyPair()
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
    }

    @Test
    fun testInvalidJsonReturnsNull() {
        Assert.assertNull(PasskeyConfig.fromJsonString("not-json"))
        Assert.assertNull(PasskeyConfig.fromJsonString("{}"))
        Assert.assertNull(
            PasskeyConfig.fromJsonString(
                """{"credentialId":"","privateKey":"a","publicKey":"b","rpId":"webauthn.io","userId":"c","userName":"u","userDisplayName":"U"}"""
            )
        )
    }
}
