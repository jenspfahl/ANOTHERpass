package de.jepfa.yapm.util

import org.junit.Assert
import org.junit.Test

class SearchCommandTest {

    @Test
    fun testPasskeyCommands() {
        Assert.assertEquals("!passkey", SearchCommand.SEARCH_COMMAND_SHOW_PASSKEY.getCmd())
        Assert.assertTrue(SearchCommand.SEARCH_COMMAND_SHOW_PASSKEY.applies("!passkey"))
        Assert.assertFalse(SearchCommand.SEARCH_COMMAND_SHOW_PASSKEY.applies("!onetime"))

        Assert.assertEquals("!passkey-rp:", SearchCommand.SEARCH_COMMAND_SEARCH_PASSKEY_RP.getCmd())
        Assert.assertTrue(
            SearchCommand.SEARCH_COMMAND_SEARCH_PASSKEY_RP.applies("!passkey-rp:webauthn.io;")
        )
        Assert.assertEquals(
            "webauthn.io",
            SearchCommand.SEARCH_COMMAND_SEARCH_PASSKEY_RP.extractArg("!passkey-rp:WebAuthn.io;")
        )
        Assert.assertEquals(
            "webauthn.io",
            SearchCommand.SEARCH_COMMAND_SEARCH_PASSKEY_RP.extractArg("!passkey-rp: webauthn.io")
        )
    }
}
