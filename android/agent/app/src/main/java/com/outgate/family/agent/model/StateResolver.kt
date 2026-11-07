package com.outgate.family.agent.model

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager

/**
 * Resolves a package's EFFECTIVE app state from the active policy (Claude consult #5):
 *
 * 1. Explicit entry in `policy.apps` wins.
 * 2. System apps (system-component or platform-signed) are always allowed — the bundled
 *    default policy is "internet for system apps only"; this keeps the launcher/keyboard/
 *    system UI working even under the most restrictive parent policy.
 * 3. Everything else falls back to `newAppDefault` (the parent's policy for unlisted apps).
 *
 * Temporary grants (2.4 request approvals, time-boxed) layer on top later; they are not part
 * of this task. `enforcementPaused` gating happens in PolicyStore, not here.
 */
object StateResolver {

    fun resolve(packageName: String, policy: Policy, isSystem: Boolean = false): AppState {
        policy.apps[packageName]?.let { return it }
        if (isSystem) return AppState.ALLOWED
        return when (policy.newAppDefault) {
            NewAppDefault.BLOCK -> AppState.BLOCKED
            NewAppDefault.ASK -> AppState.BLOCKED // no hub yet => a blocked app stays blocked until the parent decides
            NewAppDefault.ALLOW -> AppState.ALLOWED
        }
    }

    /** Fast system-app check usable by the VPN drop path (no per-packet PM lookups). */
    fun isSystemApp(pm: PackageManager, packageName: String): Boolean = try {
        val ai = pm.getApplicationInfo(packageName, 0)
        ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    } catch (e: Exception) {
        false
    }
}