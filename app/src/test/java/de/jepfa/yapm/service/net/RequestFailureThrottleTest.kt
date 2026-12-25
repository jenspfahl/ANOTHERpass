package de.jepfa.yapm.service.net

import io.ktor.http.HttpStatusCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestFailureThrottleTest {

    @Test
    fun testGraceBurstThenExponentialBackoffAndCap() {
        var now = 1_000L
        val throttle = RequestFailureThrottle(
            graceFailureCount = 3,
            initialCooldownMillis = 1_000L,
            maxCooldownMillis = 5_000L,
            clock = { now },
        )

        val ip = "192.168.1.10"
        repeat(3) {
            throttle.recordFailure(ip)
            assertEquals(0L, throttle.remainingCooldownMillis(ip))
        }

        // 4th failure -> 1s cooldown
        throttle.recordFailure(ip)
        assertEquals(1_000L, throttle.remainingCooldownMillis(ip))

        now += 1_000L
        assertEquals(0L, throttle.remainingCooldownMillis(ip))

        // 5th failure -> 2s cooldown
        throttle.recordFailure(ip)
        assertEquals(2_000L, throttle.remainingCooldownMillis(ip))

        now += 2_000L
        // 6th failure -> 4s cooldown
        throttle.recordFailure(ip)
        assertEquals(4_000L, throttle.remainingCooldownMillis(ip))

        now += 4_000L
        // 7th failure -> capped at 5s
        throttle.recordFailure(ip)
        assertEquals(5_000L, throttle.remainingCooldownMillis(ip))
    }

    @Test
    fun testSuccessResetsFailureCount() {
        var now = 10_000L
        val throttle = RequestFailureThrottle(
            graceFailureCount = 1,
            initialCooldownMillis = 2_000L,
            clock = { now },
        )

        val ip = "192.168.1.20"
        throttle.recordFailure(ip)
        throttle.recordFailure(ip)
        assertEquals(2_000L, throttle.remainingCooldownMillis(ip))

        now += 2_000L
        throttle.recordSuccess(ip)

        // Back in grace period
        throttle.recordFailure(ip)
        assertEquals(0L, throttle.remainingCooldownMillis(ip))
    }

    @Test
    fun testEntryExpiresAfterTtl() {
        var now = 100L
        val throttle = RequestFailureThrottle(
            graceFailureCount = 1,
            initialCooldownMillis = 2_000L,
            entryTtlMillis = 10_000L,
            clock = { now },
        )

        val ip = "192.168.1.30"
        throttle.recordFailure(ip)
        throttle.recordFailure(ip)
        assertTrue(throttle.remainingCooldownMillis(ip) > 0L)

        now += 10_001L
        assertEquals(0L, throttle.remainingCooldownMillis(ip))

        throttle.recordFailure(ip)
        assertEquals(0L, throttle.remainingCooldownMillis(ip))
    }

    @Test
    fun testBoundedCapacityEvictsOldestClient() {
        val now = 1_000L
        val throttle = RequestFailureThrottle(
            graceFailureCount = 0,
            initialCooldownMillis = 5_000L,
            maxTrackedClients = 2,
            clock = { now },
        )

        throttle.recordFailure("10.0.0.1")
        throttle.recordFailure("10.0.0.2")
        throttle.recordFailure("10.0.0.3")

        assertEquals(0L, throttle.remainingCooldownMillis("10.0.0.1"))
        assertTrue(throttle.remainingCooldownMillis("10.0.0.2") > 0L)
        assertTrue(throttle.remainingCooldownMillis("10.0.0.3") > 0L)
    }

    @Test
    fun testShouldThrottleStatusExemptsBenignPollingCodes() {
        assertFalse(RequestFailureThrottle.shouldThrottleStatus(HttpStatusCode.OK.value))
        assertFalse(RequestFailureThrottle.shouldThrottleStatus(HttpStatusCode.Accepted.value))
        assertFalse(RequestFailureThrottle.shouldThrottleStatus(HttpStatusCode.NoContent.value))
        assertFalse(RequestFailureThrottle.shouldThrottleStatus(HttpStatusCode.Unauthorized.value))
        assertFalse(RequestFailureThrottle.shouldThrottleStatus(HttpStatusCode.Conflict.value))
        assertFalse(RequestFailureThrottle.shouldThrottleStatus(HttpStatusCode.ServiceUnavailable.value))

        assertTrue(RequestFailureThrottle.shouldThrottleStatus(HttpStatusCode.BadRequest.value))
        assertTrue(RequestFailureThrottle.shouldThrottleStatus(HttpStatusCode.Forbidden.value))
        assertTrue(RequestFailureThrottle.shouldThrottleStatus(HttpStatusCode.NotFound.value))
        assertTrue(RequestFailureThrottle.shouldThrottleStatus(HttpStatusCode.InternalServerError.value))
    }
}
