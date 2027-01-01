package com.aoe1920.capyfi.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

data class RateLimitDecision(
    val allowed: Boolean,
    val waitSeconds: Double
)

private data class ProfileRateState(
    val lastAttemptMs: Long,
    val consecutiveFailures: Int,
    val nextAllowedMs: Long?
)

class RateLimiter(
    minCooldownSeconds: Long = DefaultConfig.MIN_COOLDOWN_SECONDS,
    maxBackoffSeconds: Long = DefaultConfig.MAX_BACKOFF_SECONDS,
    multiplier: Double = DefaultConfig.BACKOFF_MULTIPLIER,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val minCooldownSec = max(60L, minCooldownSeconds).toDouble()
    private val maxBackoffSec = max(minCooldownSec, maxBackoffSeconds.toDouble())
    private val backoffMultiplier = max(1.0, multiplier)
    private val states = mutableMapOf<String, ProfileRateState>()

    fun canAttempt(profileId: String, cooldownOverrideSeconds: Long? = null): RateLimitDecision {
        val state = states[profileId] ?: return RateLimitDecision(true, 0.0)
        val now = clockMs()
        var waitSec = 0.0

        val nextAllowed = state.nextAllowedMs
        if (nextAllowed != null && nextAllowed > now) {
            waitSec = max(waitSec, (nextAllowed - now) / 1000.0)
        }

        val cooldownSec = cooldownOverrideSeconds
            ?.let { max(it.toDouble(), minCooldownSec) }
            ?: minCooldownSec
        val elapsedSec = (now - state.lastAttemptMs) / 1000.0
        if (elapsedSec < cooldownSec) {
            waitSec = max(waitSec, cooldownSec - elapsedSec)
        }

        return if (waitSec > 0.0) {
            RateLimitDecision(false, waitSec)
        } else {
            RateLimitDecision(true, 0.0)
        }
    }

    fun recordSuccess(profileId: String) {
        val now = clockMs()
        states[profileId] = ProfileRateState(
            lastAttemptMs = now,
            consecutiveFailures = 0,
            nextAllowedMs = now + (minCooldownSec * 1000.0).toLong()
        )
    }

    fun recordFailure(profileId: String, cooldownOverrideSeconds: Long? = null): Double {
        val now = clockMs()
        val prev = states[profileId]
        val failures = (prev?.consecutiveFailures ?: 0) + 1
        val base = cooldownOverrideSeconds
            ?.let { max(it.toDouble(), minCooldownSec) }
            ?: minCooldownSec
        val delaySec = min(maxBackoffSec, base * backoffMultiplier.pow((failures - 1).toDouble()))
        states[profileId] = ProfileRateState(
            lastAttemptMs = now,
            consecutiveFailures = failures,
            nextAllowedMs = now + (delaySec * 1000.0).toLong()
        )
        return delaySec
    }

    fun hasFailures(profileId: String): Boolean {
        return (states[profileId]?.consecutiveFailures ?: 0) > 0
    }

    fun resetAllFailures() {
        val keys = states.keys.toList()
        for (key in keys) {
            val state = states[key] ?: continue
            if (state.consecutiveFailures > 0) {
                states[key] = state.copy(consecutiveFailures = 0, nextAllowedMs = null)
            }
        }
    }
}
