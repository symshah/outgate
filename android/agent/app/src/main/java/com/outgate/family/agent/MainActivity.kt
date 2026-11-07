package com.outgate.family.agent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import com.outgate.family.agent.model.PolicyStore
import com.outgate.family.agent.ui.AgentScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PolicyStore.init(applicationContext) // load persisted pause state before any screen
        setContent {
            MaterialTheme {
                AgentScreen()
            }
        }
    }
}
