package com.outgate.family.agent.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.outgate.family.agent.BuildConfig
import com.outgate.family.agent.model.PolicyEnvelope
import com.outgate.family.agent.model.PolicyRepository
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Debug-only policy import (Claude consult #5: "this is what makes (a) worth it").
 *
 * Lets us push a test policy from the PC without rebuilding or a hub:
 *
 *   adb shell am broadcast -a com.outgate.family.agent.DEBUG_APPLY_POLICY \
 *       --es path /sdcard/Download/p.json
 *
 * The receiver reads the file, parses a PolicyEnvelope, and hands it to
 * PolicyRepository.apply() — the SAME entry point the Phase-3.2 hub sync will use, so the
 * whole policy pipeline is exercised. No-ops when not a debug build: in release this would
 * be a child-usable bypass.
 */
class DebugPolicyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.DEBUG) {
            Log.w(TAG, "ignoring DEBUG_APPLY_POLICY in non-debug build")
            return
        }
        if (intent.action != ACTION_APPLY) return
        val path = intent.getStringExtra("path")
        if (path.isNullOrBlank()) {
            Log.e(TAG, "missing 'path' extra")
            return
        }
        val file = File(path)
        if (!file.exists()) {
            Log.e(TAG, "policy file not found: $path")
            return
        }
        val envelope = try {
            Json { ignoreUnknownKeys = true }.decodeFromString(PolicyEnvelope.serializer(), file.readText())
        } catch (e: Exception) {
            Log.e(TAG, "bad policy file ($e)", e)
            return
        }
        val ok = PolicyRepository.apply(envelope)
        Log.i(TAG, "import $path -> v${envelope.policyVersion} ${if (ok) "ACCEPTED" else "REJECTED"}")
    }

    companion object {
        const val ACTION_APPLY = "com.outgate.family.agent.DEBUG_APPLY_POLICY"
        private const val TAG = "DebugPolicy"
    }
}