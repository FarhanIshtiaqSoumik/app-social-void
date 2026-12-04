package com.socialvoid.app

import com.socialvoid.app.core.common.Backoff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class BackoffTest {
    @Test fun `follows 2-5-10-20 schedule within 20 percent jitter`() {
        val expected = listOf(2_000L, 5_000L, 10_000L, 20_000L)
        expected.forEachIndexed { attempt, base ->
            repeat(50) {
                val d = Backoff.delayMs(attempt, random = Random(it))
                assertTrue("attempt $attempt gave $d", d in (base * 0.8).toLong()..(base * 1.2).toLong())
            }
        }
    }

    @Test fun `never exceeds 60 seconds`() {
        repeat(100) { assertTrue(Backoff.delayMs(it, random = Random(it)) <= Backoff.MAX_DELAY_MS) }
    }

    @Test fun `retry-after wins`() {
        assertEquals(30_000L, Backoff.delayMs(0, retryAfterSeconds = 30))
    }

    @Test fun `reconnect delay is bounded`() {
        repeat(20) { a -> assertTrue(Backoff.reconnectDelayMs(a, Random(a)) in 500L..Backoff.MAX_DELAY_MS) }
    }
}
