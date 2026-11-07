package com.outgate.family.agent.enforce

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Durable event outbox on Room (Task 2.5). Events survive reboots and are drained by the hub
 * sync (3.2). Append-only. Writes are async on an app scope so receivers never block.
 */
object EventOutbox {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var db: OutboxDatabase? = null

    fun init(context: Context) {
        if (db == null) db = OutboxDatabase.get(context)
    }

    /** Queue one event. Fire-and-forget; never throws on the caller thread. */
    fun enqueue(type: String, data: Map<String, Any>) {
        val payload = JSONObject().apply {
            data.forEach { (k, v) -> put(k, v) }
        }.toString()
        val dao = db?.outboxDao() ?: return
        scope.launch {
            runCatching { dao.insert(OutboxEvent(type = type, ts = System.currentTimeMillis(), payloadJson = payload)) }
        }
    }

    suspend fun count(): Long = db?.outboxDao()?.count() ?: 0L

    /** Read the oldest n events (for the hub sync / debug dump). */
    suspend fun peekTop(limit: Int): List<OutboxEvent> = db?.outboxDao()?.peekTop(limit) ?: emptyList()

    /** Remove events through the given id after the hub has taken them. */
    suspend fun drainThrough(maxId: Long) {
        db?.outboxDao()?.deleteThrough(maxId)
    }
}