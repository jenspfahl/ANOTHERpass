package de.jepfa.yapm.service.credentialprovider

import de.jepfa.yapm.model.encrypted.EncCredential
import de.jepfa.yapm.model.encrypted.Encrypted
import de.jepfa.yapm.model.encrypted.PasskeyData
import de.jepfa.yapm.model.encrypted.PasswordData
import de.jepfa.yapm.model.encrypted.TimeData
import de.jepfa.yapm.model.passkey.PasskeyConfig
import de.jepfa.yapm.model.secret.Key
import org.junit.Assert
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

class PasskeyServiceTest {

    @Test
    fun testSignAssertionVerifiesWithPublicKey() {
        val keyPairGen = KeyPairGenerator.getInstance("EC")
        keyPairGen.initialize(ECGenParameterSpec("secp256r1"))
        val keyPair = keyPairGen.genKeyPair()

        val config = PasskeyConfig.create(
            credentialId = Key(ByteArray(32) { it.toByte() }),
            keyPair = keyPair,
            rpId = "webauthn.io",
            userId = byteArrayOf(1, 2, 3, 4),
            userName = "jens",
            userDisplayName = "Jens",
        )

        val payload = "authenticatorData+clientDataHash".toByteArray()
        val restoredKeyPair = config.getKeyPair()
        val signature = PasskeyService.signAssertion(restoredKeyPair.private, payload)

        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(restoredKeyPair.public)
        verifier.update(payload)
        Assert.assertTrue(verifier.verify(signature))
    }

    @Test
    fun testExtractAllowCredentialIdsAndFiltering() {
        val keyPairGen = KeyPairGenerator.getInstance("EC")
        keyPairGen.initialize(ECGenParameterSpec("secp256r1"))
        val keyPair = keyPairGen.genKeyPair()

        val credId1 = Key(byteArrayOf(1, 2, 3, 4, 5))
        val credId2 = Key(byteArrayOf(6, 7, 8, 9, 10))
        val config1 = PasskeyConfig.create(credId1, keyPair, "webauthn.io", byteArrayOf(1), "alice", "Alice")
        val config2 = PasskeyConfig.create(credId2, keyPair, "webauthn.io", byteArrayOf(2), "bob", "Bob")
        val configOther = PasskeyConfig.create(credId1, keyPair, "example.com", byteArrayOf(3), "charlie", "Charlie")

        val passkeys = listOf(
            dummyCredential(1) to config1,
            dummyCredential(2) to config2,
            dummyCredential(3) to configOther,
        )

        val allowIdsWithPadding = PasskeyService.extractAllowCredentialIds(
            """{"challenge":"abc","rpId":"webauthn.io","allowCredentials":[{"type":"public-key","id":"${config2.credentialId}=="},{"type":"other","id":"ignored"}]}"""
        )
        Assert.assertEquals(setOf(config2.credentialId), allowIdsWithPadding)

        val filteredByAllow = PasskeyService.filterMatchingPasskeys(passkeys, "webauthn.io", allowIdsWithPadding)
        Assert.assertEquals(listOf(config2), filteredByAllow.map { it.second })

        val discoverableIds = PasskeyService.extractAllowCredentialIds("""{"challenge":"abc","rpId":"webauthn.io"}""")
        Assert.assertTrue(discoverableIds.isEmpty())

        val filteredDiscoverable = PasskeyService.filterMatchingPasskeys(passkeys, "webauthn.io", discoverableIds)
        Assert.assertEquals(listOf(config1, config2), filteredDiscoverable.map { it.second })

        Assert.assertTrue(PasskeyService.filterMatchingPasskeys(passkeys, "", discoverableIds).isEmpty())
        Assert.assertTrue(PasskeyService.extractAllowCredentialIds("bad-json").isEmpty())
    }

    private fun dummyCredential(id: Int): EncCredential {
        return EncCredential(
            id = id,
            uid = UUID.randomUUID(),
            name = Encrypted.empty(),
            website = Encrypted.empty(),
            user = Encrypted.empty(),
            additionalInfo = Encrypted.empty(),
            labels = Encrypted.empty(),
            passwordData = PasswordData(Encrypted.empty(), false, null, null),
            timeData = TimeData(0L, Encrypted.empty()),
            otpData = null,
            passkeyData = PasskeyData(Encrypted.empty()),
            pinned = false,
        )
    }
}
