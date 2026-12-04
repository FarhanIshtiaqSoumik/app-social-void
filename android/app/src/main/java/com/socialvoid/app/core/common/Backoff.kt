package com.socialvoid.app.core.common

import kotlin.random.Random

/**
 * Retry schedule from PRD §18.4: 2s, 5s, 10s, 20s, then capped at 60s, with ±20% jitter.
 * A server-provided Retry-After always wins.
 */
object Backoff {
    private val steps = longArrayOf(2_000, 5_000, 10_000, 20_000, 40_000, 60_000)
    const val MAX_DELAY_MS = 60_000L

    fun delayMs(attempt: Int, retryAfterSeconds: Long? = null, random: Random = Random.Default): Long {
        if (retryAfterSeconds != null && retryAfterSeconds > 0) return (retryAfterSeconds * 1000).coerceAtMost(15 * 60_000)
        val base = steps[attempt.coerceIn(0, steps.size - 1)]
        val jitter = (base * 0.2 * (random.nextDouble() * 2 - 1)).toLong()
        return (base + jitter).coerceIn(1_000, MAX_DELAY_MS)
    }

    /** Reconnect schedule for WebSockets: 1s doubling to 60s, with jitter. */
    fun reconnectDelayMs(attempt: Int, random: Random = Random.Default): Long {
        val base = (1_000L shl attempt.coerceIn(0, 6)).coerceAtMost(MAX_DELAY_MS)
        return (base / 2 + (random.nextDouble() * base / 2).toLong()).coerceAtLeast(500)
    }
}
