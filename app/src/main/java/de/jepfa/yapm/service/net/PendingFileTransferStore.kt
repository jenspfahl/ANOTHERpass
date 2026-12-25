package de.jepfa.yapm.service.net

import de.jepfa.yapm.model.secret.Key

/**
 * Thread-safe, single-use store for pending file transfer tokens (downloads and uploads) with TTL expiration.
 * A mismatched transfer key leaves a valid pending transfer intact so failed probes cannot DoS it.
 */
class PendingFileTransferStore(
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Entry(
        val transferKey: String,
        val secretKey: Key?,
    )

    private data class StoredEntry(
        val transferKey: String,
        val secretKey: Key?,
        val createdAtMillis: Long,
    )

    private val lock = Any()
    private var current: StoredEntry? = null

    fun register(transferKey: String, secretKey: Key? = null) {
        val now = clock()
        val copy = secretKey?.let { Key(it.data.copyOf()) }
        synchronized(lock) {
            current?.secretKey?.clear()
            current = StoredEntry(transferKey, copy, now)
        }
    }

    /**
     * Atomically consumes and returns the pending entry if [transferKey] matches and has not expired.
     * Clears expired entries (wiping any secret key) while keeping valid non-matching entries.
     */
    fun consume(transferKey: String): Entry? {
        val now = clock()
        synchronized(lock) {
            val existing = current ?: return null
            if (now - existing.createdAtMillis > ttlMillis) {
                existing.secretKey?.clear()
                current = null
                return null
            }
            if (existing.transferKey != transferKey) {
                return null
            }
            current = null
            return Entry(existing.transferKey, existing.secretKey)
        }
    }

    fun clear() {
        synchronized(lock) {
            current?.secretKey?.clear()
            current = null
        }
    }

    companion object {
        const val DEFAULT_TTL_MILLIS = 60_000L
    }
}
