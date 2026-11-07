package com.outgate.family.agent.enforce

import android.app.usage.UsageStatsManager
import android.content.Context
import android.util.Log
import com.outgate.family.agent.model.AppState
import com.outgate.family.agent.model.Policy
import com.outgate.family.agent.model.PolicyRepository
import com.outgate.family.agent.model.TimeRules
import com.outgate.family.agent.model.TimeWindow
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Task 2.2 — enforcement core.
 *
 * Resolves whether a package may use the network RIGHT NOW, combining (in order):
 *  1. `policy.paused` — parent-issued Pause Internet: third-party apps blocked everywhere
 *     (system apps always allowed, resolved upstream by StateResolver).
 *  2. Time window schedule — `policy.time.windows`; empty = no schedule restriction.
 *     A window is an ALLOWED period (days + start/end HH:mm). Outside every window => blocked.
 *  3. Daily limit — `policy.time.perAppMinutes` and `daily_minutes` against UsageStatsManager
 *     foreground totals for TODAY. Counters live in UsageStatsManager (not the policy file),
 *     per Claude consult #5. Works only when the user granted Usage Access; without it, limits
 *     are not enforced (enforcement falls through, and we log once).
 *  4. Explicit app state / new_app_default — handled by StateResolver (upstream).
 *
 * The VPN UID-drop consults [networkAllowed] per new flow (cached per 5-tuple upstream).
 */
object EnforcementEngine {

    private const val TAG = "Enforce"

    fun init(context: Context) {
        EventOutbox.init(context)
        lastUsageLog = 0L
    }

    @Volatile private var lastUsageLog = 0L
    private val hm = DateTimeFormatter.ofPattern("HH:mm")

    /** True if package may talk to the network right now under policy + schedule + limits. */
    fun networkAllowed(packageName: String, isSystem: Boolean): Boolean {
        val policy = PolicyRepository.current()

        // 1. Pause Internet (parent state; different from dev kill-switch).
        if (policy.paused && !isSystem) {
            return false
        }

        // 2. Schedule windows.
        if (!inAllowedWindow(policy.time)) {
            return false
        }

        // 3. Daily limits.
        if (!underLimits(policy.time)) {
            return false
        }
        return true
    }

    private fun inAllowedWindow(time: TimeRules): Boolean {
        if (time.windows.isEmpty()) return true // no schedule restriction
        val now = Instant.now().atZone(ZoneId.systemDefault())
        val dow = now.dayOfWeek
        val t = now.toLocalTime()
        return time.windows.any { w -> inWindow(w, dow, t) }
    }

    /** days are ISO-ish 0..6 with SUNDAY=0 (schema), matching the protocol examples. */
    private fun inWindow(w: TimeWindow, dow: DayOfWeek, t: LocalTime): Boolean {
        val schemaDow = (dow.value % 7) // ISO Mon=1..Sun=7 -> Sun=0,Mon=1,...Sat=6
        return allowedInWindow(w, schemaDow, t)
    }

    /** Pure, testable window check. */
    internal fun allowedInWindow(w: TimeWindow, schemaDow: Int, t: LocalTime): Boolean {
        if (w.days.contains(schemaDow)) {
            val start = LocalTime.parse(w.start, hm)
            val end = LocalTime.parse(w.end, hm)
            if (start <= end) {
                if (!t.isBefore(start) && t.isBefore(end)) return true
            } else {
                // overnight window (e.g. 22:00-08:00)
                if (!t.isBefore(start) || t.isBefore(end)) return true
            }
        }
        return false
    }

    private fun underLimits(time: TimeRules): Boolean {
        // Without usage access we cannot measure; skip enforcement but note once per hour.
        val ctx = PolicyRepository.appContext() ?: return true
        val usm = ctx.getSystemService(UsageStatsManager::class.java) ?: return true
        val granted = try {
            android.app.AppOpsManager::class.java
        } catch (e: Exception) { null }
        // AppOps check is permission-y; simplest robust gate: query and check length.
        val dayStart = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val nowMs = System.currentTimeMillis()
        val stats = try {
            usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, dayStart, nowMs)
        } catch (e: Exception) {
            emptyList()
        }
        val perApp = HashMap<String, Long>()
        var total = 0L
        for (s in stats) {
            val ms = s.totalTimeInForeground
            if (ms > 0) {
                perApp.merge(s.packageName, ms, Long::plus)
                if (!s.packageName.startsWith("com.outgate")) total += ms
            }
        }
        if (perApp.isEmpty()) {
            // Either no usage this morning or no Usage Access grant. Log once per 10 min.
            val now = System.currentTimeMillis()
            if (now - lastUsageLog > 600_000) {
                Log.w(TAG, "no usage stats available — daily limits unenforced (grant Usage Access?)")
                lastUsageLog = now
            }
            return true
        }
        val perAppLimits = time.perAppMinutes
        for ((pkg, ms) in perApp) {
            val limitMs = (perAppLimits[pkg] ?: 0) * 60_000L
            if (limitMs > 0 && ms >= limitMs) {
                Log.i(TAG, "per-app limit hit: $pkg ${ms / 60000}min >= ${limitMs / 60000}min")
                return false
            }
        }
        if (time.dailyMinutes > 0 && total >= time.dailyMinutes * 60_000L) {
            Log.i(TAG, "daily limit hit: ${total / 60000}min >= ${time.dailyMinutes}min")
            return false
        }
        return true
    }
}