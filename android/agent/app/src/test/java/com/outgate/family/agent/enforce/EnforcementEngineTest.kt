package com.outgate.family.agent.enforce

import com.outgate.family.agent.model.Policy
import com.outgate.family.agent.model.SafeSettings
import com.outgate.family.agent.model.Mode
import com.outgate.family.agent.model.NewAppDefault
import com.outgate.family.agent.model.TimeRules
import com.outgate.family.agent.model.TimeWindow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

/**
 * Pure-JVM tests for Task 2.2 schedule-window logic (no Android class loading needed —
 * EnforcementEngine.allowedInWindow is a pure function).
 */
class EnforcementEngineTest {

    private val weekdayWindow = TimeWindow(days = listOf(1, 2, 3, 4, 5), start = "17:00", end = "21:00")
    private val weekendWindow = TimeWindow(days = listOf(0, 6), start = "08:00", end = "22:00")
    private val overnightWindow = TimeWindow(days = listOf(1), start = "22:00", end = "08:00")

    @Test
    fun weekday_window_includes_1900() {
        // Wednesday (ISO 3 -> schema 3) at 19:00 is inside 17:00-21:00.
        assertTrue(EnforcementEngine.allowedInWindow(weekdayWindow, 3, LocalTime.of(19, 0)))
    }

    @Test
    fun weekday_window_excludes_1600_and_2100() {
        assertFalse(EnforcementEngine.allowedInWindow(weekdayWindow, 3, LocalTime.of(16, 0)))
        assertFalse(EnforcementEngine.allowedInWindow(weekdayWindow, 3, LocalTime.of(21, 0))) // end is exclusive
    }

    @Test
    fun weekday_window_ignores_sunday() {
        // Sunday (ISO 7 -> schema 0) is not in [1..5].
        assertFalse(EnforcementEngine.allowedInWindow(weekdayWindow, 0, LocalTime.of(19, 0)))
    }

    @Test
    fun weekend_window_works_both_days() {
        assertTrue(EnforcementEngine.allowedInWindow(weekendWindow, 0, LocalTime.of(9, 0)))  // Sunday
        assertTrue(EnforcementEngine.allowedInWindow(weekendWindow, 6, LocalTime.of(21, 0)))  // Saturday
        assertFalse(EnforcementEngine.allowedInWindow(weekendWindow, 6, LocalTime.of(23, 0))) // after end
    }

    @Test
    fun overnight_window_wraps_midnight() {
        // Monday 23:00 (after 22:00 start) and Tuesday 07:00 (before 08:00 end) both allowed.
        assertTrue(EnforcementEngine.allowedInWindow(overnightWindow, 1, LocalTime.of(23, 0)))
        assertTrue(EnforcementEngine.allowedInWindow(overnightWindow, 1, LocalTime.of(7, 0)))
        // Monday 12:00 (middle of the day) not allowed.
        assertFalse(EnforcementEngine.allowedInWindow(overnightWindow, 1, LocalTime.of(12, 0)))
    }

    @Test
    fun pause_internet_blocks_third_party_but_not_system() {
        val pausedPolicy = Policy(
            id = "p", ts = "t", policyVersion = 2, childId = "c", mode = Mode.LITE,
            safe = SafeSettings(),
            apps = mapOf(),
            time = TimeRules(),
            newAppDefault = NewAppDefault.BLOCK,
            paused = true,
        ).copy(paused = true)
        // Third-party app: paused -> blocked by the engine's pause branch.
        // (networkAllowed=false because enforcement engine pause check fires before limits)
        assertFalse(
            EnforcementEngineAllowedHarness.engineAllows(pausedPolicy, "com.child.game", isSystem = false)
        )
        // System app: pause does not block it at the engine level (upstream resolver allows).
        assertTrue(
            EnforcementEngineAllowedHarness.engineAllows(pausedPolicy, "com.android.systemui", isSystem = true)
        )
    }
}

/** Test seam: expose EnforcementEngine.networkAllowed against a given policy. */
object EnforcementEngineAllowedHarness {
    fun engineAllows(policy: Policy, pkg: String, isSystem: Boolean): Boolean {
        // EnforcementEngine reads PolicyRepository.current(); flip it via the repository's
        // StateFlow for the duration of the call (acceptable in JVM tests).
        com.outgate.family.agent.model.PolicyRepository._policyForTest(policy)
        return EnforcementEngine.networkAllowed(pkg, isSystem)
    }
}