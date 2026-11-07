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
    fun parses_envelope_around_policy() {
        // The on-device file is a PolicyEnvelope (whole-replace doc, Claude consult #5).
        val envelopeJson = """
            {"schema_version":1,"policy_version":12,"issued_at":"2026-11-07T18:30:05Z",
             "policy":${loadExample().trim()}}
        """.trimIndent()
        val env = json.decodeFromString<PolicyEnvelope>(envelopeJson)
        assertEquals(1, env.schemaVersion)
        assertEquals(12L, env.policyVersion)
        assertEquals(12, env.policy.policyVersion)
        assertEquals("c-aria", env.policy.childId)
        assertTrue(env.policy.safe.safeSearch)
    }

    @Test
    fun state_resolver_explicit_policy_wins() {
        val p = json.decodeFromString<Policy>(loadExample())
        assertEquals(AppState.ALLOWED, StateResolver.resolve("com.whatsapp", p))
        assertEquals(AppState.OFFLINE, StateResolver.resolve("com.instagram", p))
        assertEquals(AppState.BLOCKED, StateResolver.resolve("com.tiktok.app", p))
    }

    @Test
    fun state_resolver_new_app_default_and_system() {
        val p = json.decodeFromString<Policy>(loadExample()) // new_app_default = "ask"
        // Unlisted third-party app with ASK default: blocked until parent decides (no hub yet).
        assertEquals(AppState.BLOCKED, StateResolver.resolve("com.shady.newapp", p))
        // System apps are always allowed under the restrictive default.
        assertEquals(AppState.ALLOWED, StateResolver.resolve("com.shady.newapp", p, isSystem = true))

        val allowDefault = p.copy(newAppDefault = NewAppDefault.ALLOW)
        assertEquals(AppState.ALLOWED, StateResolver.resolve("com.shady.newapp", allowDefault))
        val blockDefault = p.copy(newAppDefault = NewAppDefault.BLOCK)
        assertEquals(AppState.BLOCKED, StateResolver.resolve("com.shady.newapp", blockDefault))
    }

    @Test
    fun policy_store_uses_repository_and_pause_kill_switch() {
        // PolicyStore now resolves through PolicyRepository; the pause flag still gates everything.
        PolicyStore.enforcementPaused.set(true)
        // While paused, nothing is blocked regardless of policy.
        val p = json.decodeFromString<Policy>(loadExample())
        assertEquals(AppState.ALLOWED, PolicyStore.effectiveStateFor("com.tiktok.app"))
        PolicyStore.enforcementPaused.set(false)
    }
}