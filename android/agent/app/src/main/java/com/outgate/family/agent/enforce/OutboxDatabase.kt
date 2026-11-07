package com.outgate.family.agent.enforce

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase

/** One durable event in the outbox (2.5). Survives reboots; drained by hub sync (3.2). */
@Entity(tableName = "events")
data class OutboxEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: String,          // app_installed | app_removed | clock_changed | request_start | ...
    val ts: Long,              // epoch millis
    val payloadJson: String,   // SerialName-keyed fields, kotlinx-compatible
)

@Dao
interface OutboxDao {
    @Insert
    suspend fun insert(ev: OutboxEvent): Long

    @Query("SELECT * FROM events ORDER BY id ASC LIMIT :limit")
    suspend fun peekTop(limit: Int): List<OutboxEvent>

    @Query("DELETE FROM events WHERE id <= :maxId")
    suspend fun deleteThrough(maxId: Long)

    @Query("SELECT COUNT(*) FROM events")
    suspend fun count(): Long
}

@Database(entities = [OutboxEvent::class], version = 1, exportSchema = false)
abstract class OutboxDatabase : RoomDatabase() {
    abstract fun outboxDao(): OutboxDao

    companion object {
        @Volatile private var inst: OutboxDatabase? = null
        fun get(context: android.content.Context): OutboxDatabase =
            inst ?: synchronized(this) {
                inst ?: androidx.room.Room.databaseBuilder(
                    context.applicationContext,
                    OutboxDatabase::class.java,
                    "outbox.db",
                ).build().also { inst = it }
            }
    }
}