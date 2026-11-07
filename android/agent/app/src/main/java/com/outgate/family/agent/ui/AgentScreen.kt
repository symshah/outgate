package com.outgate.family.agent.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.outgate.family.agent.vpn.AgentVpnService

/**
 * Task 1.2 screen: VPN start/stop control. Hub connection status, pairing UI
 * and tamper indicators arrive in later Phase 1 tasks.
 */
@Composable
fun AgentScreen() {
    val ctx = LocalContext.current
    var vpnActive by remember { mutableStateOf(false) }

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
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "OutGate Family Agent",
                style = MaterialTheme.typography.headlineMedium
            )
            Text(
                text = "v0.1.0 — PoC VPN",
                style = MaterialTheme.typography.bodyMedium
            )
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
            Text(
                text = if (vpnActive) "VPN active — DNS to app, UDP 443/853 blocked" else "VPN off",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

private fun startVpn(ctx: Context) {
    ctx.startService(Intent(ctx, AgentVpnService::class.java).setAction(AgentVpnService.ACTION_START))
}

private fun stopVpn(ctx: Context) {
    ctx.startService(Intent(ctx, AgentVpnService::class.java).setAction(AgentVpnService.ACTION_STOP))
}
