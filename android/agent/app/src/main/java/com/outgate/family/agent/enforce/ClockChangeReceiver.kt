package com.outgate.family.agent.enforce

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.time.Instant
import java.time.ZoneId

/**
 * Clock-change visibility (Claude consult #5): schedules depend on the device clock and the
 * child can change it. On ACTION_TIME_CHANGED / ACTION_TIMEZONE_CHANGED this queues a
 * clock_changed event to the outbox so the parent can see it. Full tamper-proofing is a later
 * task, but the event costs little.
 */
class ClockChangeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            // Debug-only: exercise the outbox without a real clock change (adb-sendable).
            "com.outgate.family.agent.DEBUG_ENQUEUE" -> {
                EventOutbox.enqueue("clock_changed", mapOf("debug" to true))
                Log.i(TAG, "debug enqueue done")
            }
            Intent.ACTION_TIME_CHANGED -> {
                val t = Instant.now().atZone(ZoneId.systemDefault())
                Log.i(TAG, "device time changed -> ${t.toLocalDateTime()}")
                EventOutbox.enqueue(
                    "clock_changed",
                    mapOf(
                        "now_iso" to t.toLocalDateTime().toString(),
                        "reason" to "time_changed",
                    ),
                )
            }
            Intent.ACTION_TIMEZONE_CHANGED -> {
                val tz = ZoneId.systemDefault().id
                Log.i(TAG, "timezone changed -> $tz")
                EventOutbox.enqueue(
                    "clock_changed",
                    mapOf("timezone" to tz, "reason" to "timezone_changed"),
                )
            }
        }
    }

    companion object {
        private const val TAG = "ClockWatch"
    }
}