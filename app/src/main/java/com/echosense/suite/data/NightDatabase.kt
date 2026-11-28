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
import com.echosense.suite.sleep.NightMotionEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json

/**
 * Strictly non-vital nighttime room-activity and ambient-sound session record.
 * Contains zero physiological vitals (no heart rate, breathing rate, apnea, or sleep staging).
 */
@Entity(tableName = "night_activity_sessions")
data class NightSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val startedEpochMs: Long,
    val endedEpochMs: Long,
    val durationSeconds: Int,
    val acousticModeLabel: String,
    val meanAmbientDbSpl: Float,
    val peakAmbientDbSpl: Float,
    val grossMotionCount: Int,
    val nocturnalBurstCount: Int,
    val consistencyScorePct: Float,
    val eventsJson: String,
) {
    fun decodeEvents(): List<NightMotionEvent> = runCatching {
        eventJsonCodec.decodeFromString<List<NightMotionEvent>>(eventsJson)
    }.getOrDefault(emptyList())

    companion object {
        private val eventJsonCodec = Json { ignoreUnknownKeys = true }
    }
}

@Dao
interface NightSessionDao {
    @Query("SELECT * FROM night_activity_sessions ORDER BY endedEpochMs DESC")
    fun observeAll(): Flow<List<NightSessionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(session: NightSessionEntity): Long

    @Query("DELETE FROM night_activity_sessions WHERE id = :sessionId")
    suspend fun deleteById(sessionId: Long)

    @Query("DELETE FROM night_activity_sessions")
    suspend fun clearAll()
}

@Database(
    entities = [NightSessionEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class EchoSenseDatabase : RoomDatabase() {
    abstract fun nightSessionDao(): NightSessionDao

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

class NightHistoryRepository(context: Context) {
    private val dao = EchoSenseDatabase.getInstance(context).nightSessionDao()

    val sessionsFlow: Flow<List<NightSessionEntity>> = dao.observeAll()

    suspend fun saveSession(session: NightSessionEntity): Long = dao.insert(session)

    suspend fun deleteSession(sessionId: Long) = dao.deleteById(sessionId)
}
