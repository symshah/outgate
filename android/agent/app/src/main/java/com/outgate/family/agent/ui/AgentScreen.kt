package com.outgate.family.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Task 1.1 scaffold screen. Hub-connection status, pairing UI and tamper
 * indicators replace the placeholder in later Phase 1 tasks.
 */
@Composable
fun AgentScreen() {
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
                text = "v0.1.0 — scaffold",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
