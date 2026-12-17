package de.jepfa.yapm.model.export

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.PublicKeyCredentialEntry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import androidx.test.platform.app.InstrumentationRegistry
import app.keemobile.kotpass.constants.BasicField
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.modifiers.modifyParentGroup
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Meta
import com.google.gson.JsonParser
import de.jepfa.yapm.model.encrypted.CipherAlgorithm
import de.jepfa.yapm.model.encrypted.EncCredential
import de.jepfa.yapm.model.encrypted.Encrypted
import de.jepfa.yapm.model.encrypted.PasskeyData
import de.jepfa.yapm.model.encrypted.PasswordData
import de.jepfa.yapm.model.encrypted.TimeData
import de.jepfa.yapm.model.passkey.PasskeyConfig
import de.jepfa.yapm.model.secret.Password
import de.jepfa.yapm.model.secret.SecretKeyHolder
import de.jepfa.yapm.service.credentialprovider.PasskeyService
import de.jepfa.yapm.service.io.CsvService
import de.jepfa.yapm.service.io.KdbxService
import de.jepfa.yapm.service.io.VaultExportService
import de.jepfa.yapm.service.secret.SecretService
import de.jepfa.yapm.util.toBase64String
import org.junit.Assert
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.Signature
import java.util.Base64
import java.util.UUID

@RunWith(AndroidJUnit4::class)
@SmallTest
class PasskeyExportImportTest {

    private fun createTestMasterKey(): SecretKeyHolder {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rawKey = SecretService.generateRandomKey(32, context)
        return try {
            SecretService.generateSecretKey(rawKey, CipherAlgorithm.AES_256, context)
        } finally {
            rawKey.clear()
        }
    }

    private fun createTestCredential(
        key: SecretKeyHolder,
        accountUser: String,
    ): Triple<EncCredential, PasskeyConfig, java.security.KeyPair> {
        val uid = UUID.randomUUID()
        val credentialId = SecretService.generateRandomKey(32, null)
        val userId = "user-handle-bytes".toByteArray()
        val keyPair = SecretService.generatePasskeyKeyPair()
        val config = PasskeyConfig.create(
            credentialId = credentialId,
            rpId = "webauthn.io",
            userId = userId,
        )
        val encPasskeyData = PasskeyData(
            SecretService.encryptCommonString(key, config.toJsonString(keyPair))
        )
        val credential = EncCredential(
            id = 42,
            uid = uid,
            name = SecretService.encryptCommonString(key, "WebAuthn Demo"),
            website = SecretService.encryptCommonString(key, "https://webauthn.io"),
            user = SecretService.encryptCommonString(key, accountUser),
            additionalInfo = SecretService.encryptCommonString(key, "notes"),
            labels = SecretService.encryptCommonString(key, "1,2"),
            passwordData = PasswordData(
                SecretService.encryptPassword(key, Password("secret123")),
                false,
                null,
                null,
            ),
            timeData = TimeData(1700000000000L, SecretService.encryptLong(key, 0L)),
            otpData = null,
            passkeyData = encPasskeyData,
            pinned = false,
        )
        return Triple(credential, config, keyPair)
    }

    private fun assertRestoredPasskeyMatches(
        key: SecretKeyHolder,
        imported: EncCredential,
        expectedConfig: PasskeyConfig,
        originalKeyPair: java.security.KeyPair,
    ) {
        Assert.assertNotNull(imported.passkeyData)

        val restoredConfig = PasskeyService.decryptPasskeyConfig(key, imported)
        Assert.assertEquals(expectedConfig, restoredConfig)

        val restoredKeyPair = PasskeyService.decryptPasskeyKeyPair(key, imported)
        Assert.assertNotNull(restoredKeyPair)
        try {
            Assert.assertArrayEquals(
                originalKeyPair.public.encoded,
                restoredKeyPair!!.keyPair.public.encoded,
            )
            val challenge = "android-test-assertion".toByteArray()
            val sig = PasskeyService.signAssertion(restoredKeyPair.keyPair.private, challenge)
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(originalKeyPair.public)
            verifier.update(challenge)
            Assert.assertTrue(verifier.verify(sig))
        } finally {
            restoredKeyPair?.clear()
        }
    }

    @Test
    fun testEcrAndPcrFullJsonRoundtripWithPasskeyAndIntentExtras() {
        val key = createTestMasterKey()
        val (credential, expectedConfig, originalKeyPair) = createTestCredential(
            key = key,
            accountUser = "jens",
        )
        val packed = PasskeyService.packPasskey(key, credential)
        Assert.assertNotNull(packed)

        // 1. ECR2 export -> ExportContainer -> Decrypt -> DecryptedExportableCredential.fromJson -> toEncCredential
        val ecrModel = DecryptedExportableCredential(
            i = credential.id!!,
            ui = credential.uid?.toBase64String(),
            n = "WebAuthn Demo",
            aI = "notes",
            u = "jens",
            p = Password("secret123"),
            w = "https://webauthn.io",
            l = "1,2",
            e = null,
            o = null,
            v = false,
            m = 1700000000000L,
            a = false,
            pk = packed,
        )
        val ecrOuterJson = VaultExportService.encExportableCredentialToJson(
            SecretService.encryptCommonString(key, VaultExportService.credentialToJson(ecrModel))
        )
        val parsedEcrContainer = ExportContainer.fromJson(JsonParser.parseString(ecrOuterJson))
        Assert.assertNotNull(parsedEcrContainer)
        val encryptedInner = parsedEcrContainer!!.c as Encrypted
        val decryptedInnerJson = SecretService.decryptCommonString(key, encryptedInner)
        val parsedEcrModel = DecryptedExportableCredential.fromJson(JsonParser.parseString(decryptedInnerJson))
        Assert.assertNotNull(parsedEcrModel)
        val restoredFromEcr = parsedEcrModel!!.toEncCredential(key)
        assertRestoredPasskeyMatches(key, restoredFromEcr, expectedConfig, originalKeyPair)

        // Verify Intent extra transport preserves passkeyData
        val intent = Intent()
        restoredFromEcr.applyExtras(intent)
        val fromIntent = EncCredential.fromIntent(intent)
        assertRestoredPasskeyMatches(key, fromIntent, expectedConfig, originalKeyPair)

        // 2. PCR export -> ExportContainer -> PlainShareableCredential.fromJson -> toEncCredential
        val pcrModel = PlainShareableCredential(
            ui = credential.uid?.toBase64String(),
            n = "WebAuthn Demo",
            aI = "notes",
            u = "jens",
            p = Password("secret123"),
            w = "https://webauthn.io",
            e = null,
            o = null,
            pk = packed,
        )
        val pcrJson = VaultExportService.credentialToJson(pcrModel)
        val parsedPcrContainer = ExportContainer.fromJson(JsonParser.parseString(pcrJson))
        Assert.assertNotNull(parsedPcrContainer)
        val parsedPcrModel = parsedPcrContainer!!.c as PlainShareableCredential
        val restoredFromPcr = parsedPcrModel.toEncCredential(key)
        assertRestoredPasskeyMatches(key, restoredFromPcr, expectedConfig, originalKeyPair)

        // 3. Blank EncCredential.user via PCR
        val (cred2, config2, keyPair2) = createTestCredential(
            key = key,
            accountUser = "",
        )
        val packed2 = PasskeyService.packPasskey(key, cred2)
        Assert.assertNotNull(packed2)
        val pcr2 = PlainShareableCredential(
            ui = cred2.uid?.toBase64String(),
            n = "WebAuthn Demo",
            aI = "notes",
            u = "",
            p = Password("secret123"),
            w = "https://webauthn.io",
            e = null,
            o = null,
            pk = packed2,
        )
        val parsedPcr2 = ExportContainer.fromJson(JsonParser.parseString(VaultExportService.credentialToJson(pcr2)))!!
            .c as PlainShareableCredential
        assertRestoredPasskeyMatches(key, parsedPcr2.toEncCredential(key), config2, keyPair2)

        // 4. Backwards compatibility without "pk"
        val legacyPcrJson = """{"t":"PCR","c":{"n":"Legacy","aI":"","u":"u","p":"${Password("ab").toBase64String()}","w":""}}"""
        val legacyContainer = ExportContainer.fromJson(JsonParser.parseString(legacyPcrJson))
        Assert.assertNotNull(legacyContainer)
        val legacyCred = (legacyContainer!!.c as PlainShareableCredential).toEncCredential(key)
        Assert.assertNull(legacyCred.passkeyData)
    }

    @Test
    fun testCsvAndKdbxRoundtripWithPasskeysIncludingKeePassXcFormat() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val key = createTestMasterKey()

        val (cred1, expectedConfig1, originalKeyPair1) = createTestCredential(
            key = key,
            accountUser = "jens",
        )
        val (cred2, expectedConfig2, originalKeyPair2) = createTestCredential(
            key = key,
            accountUser = "",
        )

        // 1. CSV export (CXF JSON) -> parseCsv -> passkey column -> createPasskeyDataFromImport
        val csvContent = CsvService.createCsvExportContent(listOf(cred1, cred2), key)
        Assert.assertNotNull(csvContent)
        val csvRows = CsvService.parseCsv(csvContent!!)
        Assert.assertNotNull(csvRows)
        Assert.assertEquals(2, csvRows!!.size)

        val csvPasskeyCol1 = csvRows[0]["passkey"]
        Assert.assertNotNull(csvPasskeyCol1)
        Assert.assertTrue(csvPasskeyCol1!!.trimStart().startsWith("{"))
        val cxfRoot1 = JsonParser.parseString(csvPasskeyCol1).asJsonObject
        Assert.assertTrue(cxfRoot1.has("accounts"))
        val cxfCred1 = cxfRoot1.getAsJsonArray("accounts")[0].asJsonObject
            .getAsJsonArray("items")[0].asJsonObject
            .getAsJsonArray("credentials")[0].asJsonObject
        Assert.assertEquals("passkey", cxfCred1.get("type").asString)

        val csvPasskey1 = PasskeyService.createPasskeyDataFromImport(key, csvPasskeyCol1)
        val csvRestored1 = cred1.copy(passkeyData = csvPasskey1)
        assertRestoredPasskeyMatches(key, csvRestored1, expectedConfig1, originalKeyPair1)

        val csvPasskey2 = PasskeyService.createPasskeyDataFromImport(key, csvRows[1]["passkey"])
        val csvRestored2 = cred2.copy(passkeyData = csvPasskey2)
        assertRestoredPasskeyMatches(key, csvRestored2, expectedConfig2, originalKeyPair2)

        // 2. KDBX export (ANOTHERpass) -> KdbxService.readKdbxContent -> CredentialFileRecord -> PasskeyData
        val kdbxPassword = Password("kdbx-test-pw")
        val out = ByteArrayOutputStream()
        val kdbxExported = KdbxService.createKdbxExportContent(
            kdbxPassword = kdbxPassword,
            credentials = listOf(cred1, cred2),
            secretKey = key,
            outputStream = out,
            context = context,
        )
        Assert.assertTrue(kdbxExported)

        val kdbxRecords = KdbxService.readKdbxContent(
            kdbxPassword = kdbxPassword,
            inputStream = ByteArrayInputStream(out.toByteArray()),
        )
        Assert.assertNotNull(kdbxRecords)
        Assert.assertEquals(2, kdbxRecords!!.size)

        val kdbxPasskey1 = PasskeyService.createPasskeyDataFromPacked(key, kdbxRecords[0].passkey)
        assertRestoredPasskeyMatches(key, cred1.copy(passkeyData = kdbxPasskey1), expectedConfig1, originalKeyPair1)

        val kdbxPasskey2 = PasskeyService.createPasskeyDataFromPacked(key, kdbxRecords[1].passkey)
        assertRestoredPasskeyMatches(key, cred2.copy(passkeyData = kdbxPasskey2), expectedConfig2, originalKeyPair2)

        // 3. External KeePassXC-style entry: NO Password field, padded standard Base64 IDs, no custom displayName
        val extKeyPair = SecretService.generatePasskeyKeyPair()
        val extCredIdBytes = ByteArray(32) { (it * 3 + 1).toByte() }
        val extUserIdBytes = byteArrayOf(-1, -2, 10, 20, 30, -64)
        val extStdCredId = Base64.getEncoder().encodeToString(extCredIdBytes)
        val extStdUserId = Base64.getEncoder().encodeToString(extUserIdBytes)
        val extPem = PasskeyConfig.formatPrivateKeyPem(extKeyPair.private)
        val extExpectedConfig = PasskeyConfig.create(
            credentialId = de.jepfa.yapm.model.secret.Key(extCredIdBytes),
            rpId = "github.com",
            userId = extUserIdBytes,
        )

        val extDb = KeePassDatabase.Ver4x.create(
            "KeePassXC",
            Meta(generator = "KeePassXC"),
            Credentials.from(EncryptedValue.fromString("ext-pw")),
        ).modifyParentGroup {
            copy(
                entries = listOf(
                    Entry(
                        uuid = UUID.randomUUID(),
                        fields = EntryFields.of(
                            BasicField.Title() to EntryValue.Plain("GitHub Passkey"),
                            BasicField.Url() to EntryValue.Plain("https://github.com"),
                            KdbxService.KPEX_PASSKEY_CREDENTIAL_ID to EntryValue.Plain(extStdCredId),
                            KdbxService.KPEX_PASSKEY_RELYING_PARTY to EntryValue.Plain("github.com"),
                            KdbxService.KPEX_PASSKEY_USER_HANDLE to EntryValue.Plain(extStdUserId),
                            KdbxService.KPEX_PASSKEY_USERNAME to EntryValue.Plain("octocat"),
                            KdbxService.KPEX_PASSKEY_PRIVATE_KEY_PEM to EntryValue.Encrypted(
                                EncryptedValue.fromString(extPem)
                            ),
                        ),
                    )
                )
            )
        }
        val extOut = ByteArrayOutputStream()
        extOut.use { extDb.encode(it) }

        val extRecords = KdbxService.readKdbxContent(
            kdbxPassword = Password("ext-pw"),
            inputStream = ByteArrayInputStream(extOut.toByteArray()),
        )
        Assert.assertNotNull(extRecords)
        Assert.assertEquals(1, extRecords!!.size)
        Assert.assertEquals("", extRecords[0].plainPassword)
        Assert.assertEquals("octocat", extRecords[0].userName)

        val extRestoredPasskey = PasskeyService.createPasskeyDataFromPacked(key, extRecords[0].passkey)
        assertRestoredPasskeyMatches(key, cred1.copy(passkeyData = extRestoredPasskey), extExpectedConfig, extKeyPair)

        // 4. Verify blank EncCredential.user (" ") does not throw in PublicKeyCredentialEntry
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                context,
                999,
                Intent(context, de.jepfa.yapm.ui.passkey.PasskeyAuthActivity::class.java),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val option = BeginGetPublicKeyCredentialOption(
                Bundle(),
                "opt-1",
                """{"challenge":"abc","rpId":"webauthn.io"}""",
            )
            val blankUserEntry = PublicKeyCredentialEntry(
                context = context,
                username = " ",
                pendingIntent = pi,
                beginGetPublicKeyCredentialOption = option,
                displayName = "WebAuthn Demo",
            )
            Assert.assertEquals(" ", blankUserEntry.username)
        }
    }
}
