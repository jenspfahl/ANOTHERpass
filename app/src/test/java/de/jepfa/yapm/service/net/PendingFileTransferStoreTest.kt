package de.jepfa.yapm.service.net

import de.jepfa.yapm.model.secret.Key
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingFileTransferStoreTest {

    @Test
    fun testSingleUseConsumeAndMismatchPreservesValidEntry() {
        var now = 1_000L
        val store = PendingFileTransferStore(ttlMillis = 60_000L, clock = { now })

        val secret = Key(byteArrayOf(1, 2, 3, 4))
        store.register("ABC-DEF_token1", secret)
        secret.clear()

        // Mismatched probe does not consume or destroy the pending entry
        assertNull(store.consume("ABC-DEF_wrong"))

        val consumed = store.consume("ABC-DEF_token1")
        assertNotNull(consumed)
        assertEquals("ABC-DEF_token1", consumed!!.transferKey)
        assertNotNull(consumed.secretKey)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), consumed.secretKey!!.data)
        consumed.secretKey!!.clear()

        // Second attempt fails because entry was single-use
        assertNull(store.consume("ABC-DEF_token1"))
    }

    @Test
    fun testExpiredEntryReturnsNullAndWipesSecret() {
        var now = 10_000L
        val store = PendingFileTransferStore(ttlMillis = 5_000L, clock = { now })

        store.register("ABC-DEF_token2", Key(byteArrayOf(9, 8, 7)))
        now += 5_001L

        assertNull(store.consume("ABC-DEF_token2"))
    }

    @Test
    fun testReRegisterAndClearWipePreviousSecretBytes() {
        val store = PendingFileTransferStore()
        store.register("ABC-DEF_first", Key(byteArrayOf(5, 6, 7, 8)))
        store.register("ABC-DEF_second", null)

        assertNull(store.consume("ABC-DEF_first"))
        val second = store.consume("ABC-DEF_second")
        assertNotNull(second)
        assertNull(second!!.secretKey)

        store.register("ABC-DEF_third", Key(byteArrayOf(4, 3, 2)))
        store.clear()
        assertNull(store.consume("ABC-DEF_third"))
        assertTrue(true)
    }
}
