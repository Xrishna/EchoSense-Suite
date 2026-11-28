package com.echosense.suite.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.echosense.suite.sleep.MovementMarker
import com.echosense.suite.sleep.SleepEpoch
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json

@Entity(tableName = "sleep_sessions")
data class SleepSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val startedEpochMs: Long,
    val endedEpochMs: Long,
    val durationSeconds: Int,
    val acousticModeLabel: String,
    val chestDistanceM: Float,
    val avgBpm: Float,
    val apneaCount: Int,
    val tossAndTurnCount: Int,
    val sleepEfficiencyPct: Float,
    val awakeSeconds: Int,
    val lightSeconds: Int,
    val deepSeconds: Int,
    val remSeconds: Int,
    val epochsJson: String,
    val movementsJson: String,
) {
    fun decodeEpochs(): List<SleepEpoch> = runCatching {
        Json.decodeFromString<List<SleepEpoch>>(epochsJson)
    }.getOrDefault(emptyList())

    fun decodeMovements(): List<MovementMarker> = runCatching {
        Json.decodeFromString<List<MovementMarker>>(movementsJson)
    }.getOrDefault(emptyList())
}

@Dao
interface SleepSessionDao {
    @Query("SELECT * FROM sleep_sessions ORDER BY endedEpochMs DESC")
    fun observeAll(): Flow<List<SleepSessionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(session: SleepSessionEntity): Long

    @Query("DELETE FROM sleep_sessions WHERE id = :sessionId")
    suspend fun deleteById(sessionId: Long)

    @Query("DELETE FROM sleep_sessions")
    suspend fun clearAll()
}

@Database(
    entities = [SleepSessionEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class EchoSenseDatabase : RoomDatabase() {
    abstract fun sleepSessionDao(): SleepSessionDao

    companion object {
        @Volatile
        private var INSTANCE: EchoSenseDatabase? = null

        fun getInstance(context: Context): EchoSenseDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    EchoSenseDatabase::class.java,
                    "echosense_suite.db",
                ).fallbackToDestructiveMigration(dropAllTables = true).build().also {
                    INSTANCE = it
                }
            }
        }
    }
}

class SleepHistoryRepository(context: Context) {
    private val dao = EchoSenseDatabase.getInstance(context).sleepSessionDao()

    val sessionsFlow: Flow<List<SleepSessionEntity>> = dao.observeAll()

    suspend fun saveSession(session: SleepSessionEntity): Long = dao.insert(session)

    suspend fun deleteSession(sessionId: Long) = dao.deleteById(sessionId)
}
