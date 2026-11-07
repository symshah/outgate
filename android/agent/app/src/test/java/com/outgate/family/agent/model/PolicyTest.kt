package com.outgate.family.agent.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Device-free runnable check for Task 1.3's policy model: parse the shipped policy example
 * (protocol/examples/policy.json — the schema's canonical sample) into the Kotlin model and
 * assert on the values we care about (policy_version carried from day one, app states, time
 * rules, safe settings).
 */
class PolicyTest {

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    /** Path to protocol/examples/policy.json relative to the repo root. */
    private val exampleFile: File? by lazy {
        // Gradle runs tests with cwd = the app module; walk up to find the repo's protocol dir.
        val app = File(".").absoluteFile
        var dir: File? = app
        while (dir != null) {
            val candidate = File(dir, "protocol/examples/policy.json")
            if (candidate.exists()) return@lazy candidate
            dir = dir.parentFile
        }
        null
    }

    private fun loadExample(): String {
        val f = exampleFile ?: error("protocol/examples/policy.json not found from ${File(".").absolutePath}")
        return f.readText()
    }

    @Test
    fun parses_policy_example() {
        val p = json.decodeFromString<Policy>(loadExample())
        assertEquals("policy", p.t)
        assertEquals("c-aria", p.childId)
        assertEquals(12, p.policyVersion) // version clamped across the protocol/hub/agent
        assertEquals(Mode.FULL, p.mode)
    }

    @Test
    fun parses_app_states() {
        val p = json.decodeFromString<Policy>(loadExample())
        assertEquals(AppState.ALLOWED, p.apps["com.whatsapp"])
        assertEquals(AppState.OFFLINE, p.apps["com.instagram"])
        assertEquals(AppState.BLOCKED, p.apps["com.tiktok.app"])
        assertEquals(AppState.ALLOWED, p.apps["com.unknown"] ?: AppState.ALLOWED)
    }

    @Test
    fun parses_time_rules() {
        val p = json.decodeFromString<Policy>(loadExample())
        assertEquals(2, p.time.windows.size)
        assertEquals(180, p.time.dailyMinutes)
        assertEquals(30, p.time.perAppMinutes["com.instagram"])
        assertEquals(listOf(1, 2, 3, 4, 5), p.time.windows[0].days)
    }

    @Test
    fun parses_safe_settings() {
        val p = json.decodeFromString<Policy>(loadExample())
        assertTrue(p.safe.safeSearch)
        assertTrue(p.safe.blockDohDot)
        assertTrue(p.safe.youtubeRestricted) // enforced earth/YouTube Restricted
        assertEquals(listOf("family", "explicit-adult"), p.safe.dnsBlocklists)
    }

    @Test
    fun policy_store_block_state() {
        // Task 1.3 hardcoded test policy: YouTube blocked; pause is the kill-switch.
        PolicyStore.enforcementPaused.set(false)
        assertTrue(PolicyStore.isBlocked("com.google.android.youtube"))
        assertFalse(PolicyStore.isBlocked("com.whatsapp"))

        // Pausing must lift the block everywhere (safety rule for a daily-use phone).
        PolicyStore.enforcementPaused.set(true)
        assertFalse(PolicyStore.isBlocked("com.google.android.youtube"))
        PolicyStore.enforcementPaused.set(false)
    }
}