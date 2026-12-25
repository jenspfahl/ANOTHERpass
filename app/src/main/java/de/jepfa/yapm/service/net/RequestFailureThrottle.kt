package de.jepfa.yapm.service.net

import kotlin.math.min

/**
 * Tracks consecutive failed HTTP requests per remote client (e.g., remote IP) and applies
 * exponential backoff cooldowns after a grace burst. Bounded by [maxTrackedClients] and [entryTtlMillis].
 */
class RequestFailureThrottle(
    private val graceFailureCount: Int = DEFAULT_GRACE_FAILURE_COUNT,
    private val initialCooldownMillis: Long = DEFAULT_INITIAL_COOLDOWN_MILLIS,
    private val maxCooldownMillis: Long = DEFAULT_MAX_COOLDOWN_MILLIS,
    private val entryTtlMillis: Long = DEFAULT_ENTRY_TTL_MILLIS,
    private val maxTrackedClients: Int = DEFAULT_MAX_TRACKED_CLIENTS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private data class ClientState(
        var failureCount: Int = 0,
        var lastFailureAt: Long = 0L,
        var blockedUntil: Long = 0L,
    )

    private val lock = Any()
    private val states = object : LinkedHashMap<String, ClientState>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ClientState>?): Boolean {
            return size > maxTrackedClients
        }
    }

    /**
     * Returns remaining cooldown in milliseconds for [ip], or 0 if requests are currently allowed.
     */
    fun remainingCooldownMillis(ip: String?): Long {
        if (ip.isNullOrBlank()) return 0L
        val now = clock()
        synchronized(lock) {
            val state = states[ip] ?: return 0L
            if (now - state.lastFailureAt > entryTtlMillis) {
                states.remove(ip)
                return 0L
            }
            val remaining = state.blockedUntil - now
            return if (remaining > 0L) remaining else 0L
        }
    }

    /**
     * Records a failed request for [ip]. Once consecutive failures exceed [graceFailureCount],
     * sets an exponential cooldown up to [maxCooldownMillis].
     */
    fun recordFailure(ip: String?) {
        if (ip.isNullOrBlank()) return
        val now = clock()
        synchronized(lock) {
            pruneExpiredLocked(now)
            val existing = states[ip]
            val state = if (existing == null || now - existing.lastFailureAt > entryTtlMillis) {
                ClientState().also { states[ip] = it }
            } else {
                existing
            }
            state.failureCount += 1
            state.lastFailureAt = now

            if (state.failureCount > graceFailureCount) {
                val shift = min(state.failureCount - graceFailureCount - 1, MAX_EXPONENT_SHIFT)
                val cooldown = min(maxCooldownMillis, initialCooldownMillis shl shift)
                state.blockedUntil = now + cooldown
            }
        }
    }

    /**
     * Resets failure state for [ip] after a valid request.
     */
    fun recordSuccess(ip: String?) {
        if (ip.isNullOrBlank()) return
        synchronized(lock) {
            states.remove(ip)
        }
    }

    fun clear() {
        synchronized(lock) {
            states.clear()
        }
    }

    private fun pruneExpiredLocked(now: Long) {
        val iterator = states.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value.lastFailureAt > entryTtlMillis) {
                iterator.remove()
            }
        }
    }

    companion object {
        const val DEFAULT_GRACE_FAILURE_COUNT = 5
        const val DEFAULT_INITIAL_COOLDOWN_MILLIS = 1_000L
        const val DEFAULT_MAX_COOLDOWN_MILLIS = 30_000L
        const val DEFAULT_ENTRY_TTL_MILLIS = 5 * 60_000L
        const val DEFAULT_MAX_TRACKED_CLIENTS = 128
        private const val MAX_EXPONENT_SHIFT = 20

        fun shouldThrottleStatus(statusCode: Int): Boolean {
            return statusCode >= 400
                    && statusCode != 401
                    && statusCode != 409
                    && statusCode != 503
        }
    }
}
