package com.outgate.family.agent.enforce

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Minimal durable event outbox (2.5 will move this to Room; same shape).
 *
 * Events (clock_changed, app_installed, ...) are appended as JSON in SharedPreferences so they
 * survive reboots, and drained by the hub sync (3.2) or debug dump. Append-only: we never edit
 * an event once queued.
 */
object EventOutbox {

    private const val PREFS = "outgate_outbox"
    private const val KEY_EVENTS = "events"

    private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /** Queue one event. Never throws. */
    fun enqueue(type: String, data: Map<String, Any>) {
        try {
            val ev = JSONObject().apply {
                put("t", type)
                put("ts", System.currentTimeMillis())
                data.forEach { (k, v) -> put(k, v) }
            }
            val arr = currentArray().put(ev)
            prefs?.edit()?.putString(KEY_EVENTS, arr.toString())?.apply()
        } catch (e: Exception) {
            android.util.Log.e("EventOutbox", "enqueue failed: $e", e)
        }
    }

    fun size(): Int = currentArray().length()

    /** Read all events without draining. */
    fun peek(): List<JSONObject> = buildList {
        val a = currentArray()
        for (i in 0 until a.length()) add(a.getJSONObject(i))
    }

    /** Remove the first n events after the hub has taken them. */
    fun drain(count: Int) {
        val a = currentArray()
        val keep = JSONArray()
        for (i in count until a.length()) keep.put(a.get(i))
        prefs?.edit()?.putString(KEY_EVENTS, keep.toString())?.apply()
    }

    private fun currentArray(): JSONArray {
        val raw = prefs?.getString(KEY_EVENTS, "[]") ?: "[]"
        return try {
            JSONArray(raw)
        } catch (e: Exception) {
            JSONArray()
        }
    }
}