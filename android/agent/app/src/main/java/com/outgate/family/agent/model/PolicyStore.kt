package com.outgate.family.agent.model

import android.content.Context
import com.outgate.family.agent.enforce.EnforcementEngine
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the active policy and the global "pause all enforcement" flag.
 *
 * SOAK FINDING (Task 1.2b, 2026-11-07): the pause flag was once in-memory only, so a process
 * restart (force-stop / reinstall) silently reset it to false and re-locked the hardcoded test
 * app. It is now persisted in SharedPreferences so a pause survives a restart — an unexpected
 * re-block can no longer happen silently.
 *
 * Task 1.3 ships a HARDCODED local test policy (one app marked blocked) so nothing can lock
 * the phone remotely before the Windows hub exists. `policyVersion` is carried from day one so
 * a later hub-backed policy can be compared/stamped monotonic.
 *
 * `enforcementPaused` is the single kill-switch called from the agent UI; both the
 * Accessibility block and the VPN UID drop read it, so one toggle stops everything — the
 * safety rule for testing on a daily-use phone.
 */
object PolicyStore {

    private const val PREFS = "outgate_agent"
    private const val KEY_PAUSED = "enforcement_paused"

    private var prefs: android.content.SharedPreferences? = null

    /** True whenever the user toggled "pause all enforcement". While true, nothing blocks. */
    val enforcementPaused = AtomicBoolean(false)

    /** Load the persisted pause state. Call once at app start (MainActivity.onCreate). */
    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        enforcementPaused.set(prefs?.getBoolean(KEY_PAUSED, false) ?: false)
    }

    /** Set the kill-switch and persist it so a pause survives a restart. */
    fun setPaused(paused: Boolean) {
        enforcementPaused.set(paused)
        prefs?.edit()?.putBoolean(KEY_PAUSED, paused)?.apply()
    }

    fun get(): Policy = PolicyRepository.current()

    /** Effective state of a package: BLOCKED only if block decisions are live. */
    fun effectiveStateFor(packageName: String): AppState {
        if (enforcementPaused.get()) return AppState.ALLOWED
        return StateResolver.resolve(packageName, PolicyRepository.current())
    }

    fun isBlocked(packageName: String): Boolean =
        effectiveStateFor(packageName) == AppState.BLOCKED

    /**
     * The VPN drop decision (Task 2.2): a flow may use the network iff the app state is not
     * blocked/offline AND policy enforcement (Pause Internet, schedule windows, daily limits)
     * allows it NOW. System apps bypass policy-level network rules but still obey explicit
     * app state (and enforcementPaused).
     */
    fun networkAllowed(packageName: String, isSystem: Boolean): Boolean {
        if (enforcementPaused.get()) return true
        val state = StateResolver.resolve(packageName, PolicyRepository.current(), isSystem)
        if (state != AppState.ALLOWED) return false // BLOCKED or OFFLINE => no network
        return EnforcementEngine.networkAllowed(packageName, isSystem)
    }
}