package com.outgate.family.agent.enforce

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Task 2.3 — app install/uninstall watcher.
 *
 * Per Claude consult #5, the watcher does NOT edit the policy ("new app = Blocked" comes from
 * `new_app_default` in the policy, already enforced by StateResolver/EnforcementEngine). The
 * watcher's only job is to queue a durable event so the parent can see and decide. The parent's
 * decision arrives later as a new policy version.
 *
 * Requires the PACKAGE_ADDED/PACKAGE_REMOVED broadcasts with the data scheme (manifest).
 */
class AppWatcherReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val pkg = intent.data?.schemeSpecificPart ?: return
        when (action) {
            Intent.ACTION_PACKAGE_ADDED -> {
                // On replace (update) ADDED fires too; only report genuinely new installs.
                val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                if (replacing) return
                val label = try {
                    context.packageManager.getApplicationInfo(pkg, 0)
                        .loadLabel(context.packageManager).toString()
                } catch (e: Exception) {
                    pkg
                }
                Log.i(TAG, "app installed: $pkg ($label)")
                EventOutbox.enqueue(
                    "app_installed",
                    mapOf("package" to pkg, "label" to label),
                )
            }
            Intent.ACTION_PACKAGE_REMOVED -> {
                if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
                Log.i(TAG, "app removed: $pkg")
                EventOutbox.enqueue(
                    "app_removed",
                    mapOf("package" to pkg),
                )
            }
        }
    }

    companion object {
        private const val TAG = "AppWatcher"
    }
}