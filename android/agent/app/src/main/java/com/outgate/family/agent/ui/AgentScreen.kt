package com.outgate.family.agent.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.outgate.family.agent.enforce.EventOutbox
import com.outgate.family.agent.inventory.AppInventory
import com.outgate.family.agent.inventory.InstalledApp
import com.outgate.family.agent.model.PolicyRepository
import com.outgate.family.agent.model.PolicyStore
import com.outgate.family.agent.vpn.AgentVpnService
import com.outgate.family.agent.vpn.LatencyProbe

/**
 * Task 1.3 screen: VPN start/stop, the single "pause all enforcement" kill-switch, the
 * launchable-app inventory, and the Accessibility setup path (incl. the Android 13+ "Allow
 * restricted settings" step for sideloaded APKs that Claude flagged).
 */
@Composable
fun AgentScreen() {
    val ctx = LocalContext.current
    var vpnActive by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(PolicyStore.enforcementPaused.get()) }
    var apps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
    var requested by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { apps = AppInventory.launchableApps(ctx) }

    val consentLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                startVpn(ctx)
                vpnActive = true
            }
        }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("OutGate Family Agent", style = MaterialTheme.typography.headlineMedium)
            Text("v0.1.0 — Lite block PoC", style = MaterialTheme.typography.bodyMedium)

            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        if (vpnActive) {
                            stopVpn(ctx)
                            vpnActive = false
                        } else {
                            val prepare = VpnService.prepare(ctx)
                            if (prepare != null) {
                                consentLauncher.launch(prepare)
                            } else {
                                startVpn(ctx)
                                vpnActive = true
                            }
                        }
                    }
                ) {
                    Text(if (vpnActive) "Stop VPN" else "Start VPN")
                }
                Spacer(Modifier.weight(1f))
                Text("Pause all")
                Switch(
                    checked = paused,
                    onCheckedChange = {
                        paused = it
                        PolicyStore.setPaused(it) // persists the kill-switch across restarts
                    }
                )
            }
            Text(
                text = if (vpnActive)
                    "VPN active — DNS to app, UDP 443/853 blocked, blocked apps RST/dropped"
                    else "VPN off — no enforcement",
                style = MaterialTheme.typography.bodySmall
            )

            HorizontalDivider()

            Text("Setup (sideload note)", style = MaterialTheme.typography.titleMedium)
            Text(
                "Blocked apps are bounced via Accessibility. On Android 13+ a sideloaded APK's " +
                    "Accessibility toggle is greyed out until you allow the Restricted setting: " +
                    "App info \u22EF > 'Allow restricted settings', then enable it here.",
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) {
                    Text("Accessibility settings")
                }
                Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }) {
                    Text("Usage access")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { LatencyProbe.run() }) {
                    Text("Latency probe")
                }
            }
            Text(
                "Test: YouTube is hardcoded Blocked in the local policy. With Pause OFF + " +
                    "Accessibility on + VPN on, opening YouTube bounces to home and its traffic " +
                    "is dropped.",
                style = MaterialTheme.typography.bodySmall
            )

            HorizontalDivider()

            // Task 2.4 child panel: rules, remaining time, request button.
            Text("What my parents can see", style = MaterialTheme.typography.titleMedium)
            Text(
                "App rules, screen-time limits, schedules and Pause Internet come from the " +
                    "policy. New apps default to ${PolicyRepository.current().newAppDefault.name}.",
                style = MaterialTheme.typography.bodySmall
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Blocked apps:", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = blockedSummary(),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Remaining today:", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.width(8.dp))
                var remaining by remember { mutableStateOf(remainingMinutes()) }
                Text(
                    text = if (remaining < 0) "no daily limit" else "$remaining min",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.weight(1f))
                Button(onClick = {
                    remaining = remainingMinutes()
                }) { Text("Refresh") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    // Request more time / install app: durable event the parent sees on the hub.
                    EventOutbox.enqueue("request_more_time", mapOf("minutes" to 30))
                    requested = true
                }) {
                    Text("Request more time")
                }
                Button(onClick = {
                    ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                }) { Text("Grant usage") }
            }
            if (requested) {
                Text(
                    "Request sent — a parent must approve it on the hub.",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            HorizontalDivider()

            Text("Installed apps (${apps.size})", style = MaterialTheme.typography.titleMedium)
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(apps) { app ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            app.label,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text("uid=${app.uid}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

private fun startVpn(ctx: Context) {
    ctx.startService(Intent(ctx, AgentVpnService::class.java).setAction(AgentVpnService.ACTION_START))
}

private fun stopVpn(ctx: Context) {
    ctx.startService(Intent(ctx, AgentVpnService::class.java).setAction(AgentVpnService.ACTION_STOP))
}

/** Comma list of explicitly blocked app states from the active policy. */
private fun blockedSummary(): String {
    val p = PolicyRepository.current()
    val blocked = p.apps.filterValues { it == com.outgate.family.agent.model.AppState.BLOCKED }.keys
    return if (blocked.isEmpty()) "none" else blocked.joinToString(", ")
}

/** Minutes remaining today per daily_minutes (UsageStats foreground); -1 = no limit set. */
private fun remainingMinutes(): Int {
    val p = PolicyRepository.current()
    if (p.time.dailyMinutes <= 0) return -1
    return try {
        val ctx = PolicyRepository.appContext() ?: return -1
        val usm = ctx.getSystemService(android.app.usage.UsageStatsManager::class.java) ?: return -1
        val dayStart = java.time.LocalDate.now()
            .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val stats = usm.queryUsageStats(
            android.app.usage.UsageStatsManager.INTERVAL_DAILY, dayStart, System.currentTimeMillis()
        )
        val usedMin = stats.sumOf { s ->
            if (s.packageName.startsWith("com.outgate")) 0L else s.totalTimeInForeground / 60_000L
        }.toInt()
        (p.time.dailyMinutes - usedMin).coerceAtLeast(0)
    } catch (e: Exception) {
        -1
    }
}
