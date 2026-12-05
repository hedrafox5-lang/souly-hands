package com.souly.hands.core.storage

import android.content.Context
import androidx.room.*

@Entity(tableName = "offline_events")
data class OfflineEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val endpoint: String,
    val payloadJson: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Dao
interface OfflineEventDao {
    @Insert suspend fun insert(event: OfflineEventEntity)
    @Query("SELECT * FROM offline_events ORDER BY id ASC LIMIT 50") suspend fun pending(): List<OfflineEventEntity>
    @Delete suspend fun delete(event: OfflineEventEntity)
}

@Database(entities = [OfflineEventEntity::class], version = 1, exportSchema = false)
abstract class SoulyLocalDb : RoomDatabase() {
    abstract fun offlineEvents(): OfflineEventDao
    companion object {
        @Volatile private var instance: SoulyLocalDb? = null
        fun get(context: Context): SoulyLocalDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, SoulyLocalDb::class.java, "souly_hands_local.db").build().also { instance = it }
        }
    }
}
