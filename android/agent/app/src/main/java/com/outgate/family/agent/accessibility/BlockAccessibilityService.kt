package com.outgate.family.agent.accessibility

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import com.outgate.family.agent.model.PolicyStore

/**
 * Lite-mode foreground block.
 *
 * Listens only for TYPE_WINDOW_STATE_CHANGED (no content scraping). When a blocked package comes
 * to the foreground it presses HOME and logs it, so the app "bounces" to the launcher. We ignore
 * our own package and the launcher so the block can't fight the home screen.
 *
 * NOTE (Android 13+): for a sideloaded APK, Accessibility is a "Restricted setting" — the toggle
 * stays greyed out until the user allows it via App info -> ⋮ -> "Allow restricted settings".
 * That setup note lives in the app's setup/UI screen.
 */
class BlockAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (PolicyStore.enforcementPaused.get()) return
        val pkg = event.packageName?.toString() ?: return
        // Never bounce our own UI or the launcher.
        if (pkg == packageName) return
        if (pkg == LAUNCHER_PKG) return
        if (PolicyStore.isBlocked(pkg)) {
            Log.i(TAG, "blocked foreground q=$pkg -> HOME")
            performGlobalAction(GLOBAL_ACTION_HOME)
        }
    }

    override fun onInterrupt() = Unit

    companion object {
        const val TAG = "AgentAcc"
        // com.android.launcher3 covers most devices incl. Samsung One UI shell over it.
        const val LAUNCHER_PKG = "com.android.launcher3"
    }
}