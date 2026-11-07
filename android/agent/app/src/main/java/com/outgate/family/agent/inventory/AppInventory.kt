package com.outgate.family.agent.inventory

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo

/**
 * Lists launchable apps and maps package -> uid.
 *
 * We list `MAIN/LAUNCHER` activities (declared via a `<queries>` block in the manifest, not
 * `QUERY_ALL_PACKAGES` — Play restricts that and we don't need every package). Each app carries
 * its numeric uid because shared UIDs exist (`sharedUserId` packages), so the policy is keyed by
 * package but the VPN drop is enforced by uid.
 */
data class InstalledApp(
    val packageName: String,
    val label: String,
    val uid: Int,
)

object AppInventory {

    fun launchableApps(context: Context): List<InstalledApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolve: List<ResolveInfo> =
            try {
                pm.queryIntentActivities(intent, 0)
            } catch (e: Exception) {
                emptyList()
            }
        return resolve
            .mapNotNull { ri -> ri.activityInfo }
            .distinctBy { it.packageName }
            .mapNotNull { ai ->
                val label = try {
                    ai.loadLabel(pm).toString()
                } catch (e: Exception) {
                    ai.packageName
                }
                val uid = try {
                    pm.getPackageUid(ai.packageName, 0)
                } catch (e: Exception) {
                    -1
                }
                InstalledApp(ai.packageName, label, uid)
            }
            .sortedBy { it.label.lowercase() }
    }
}