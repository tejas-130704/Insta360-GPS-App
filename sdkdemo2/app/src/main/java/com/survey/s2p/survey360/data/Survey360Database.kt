package com.survey.s2p.survey360.data

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.survey.s2p.InstaApp

@Database(
    entities = [
        SurveyEntity::class,
        RecordingEntity::class,
        RecordingGpsPointEntity::class,
        RecordingGpsPointRawEntity::class,
        RecordingImuSampleEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class Survey360Database : RoomDatabase() {
    abstract fun surveyDao(): SurveyDao
    abstract fun recordingDao(): RecordingDao
    abstract fun recordingGpsPointDao(): RecordingGpsPointDao
    abstract fun recordingGpsPointRawDao(): RecordingGpsPointRawDao
    abstract fun recordingImuSampleDao(): RecordingImuSampleDao

    companion object {
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS recording_gps_points_raw (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        recordingId INTEGER NOT NULL,
                        latitude REAL NOT NULL,
                        longitude REAL NOT NULL,
                        capturedAtEpochMs INTEGER NOT NULL,
                        FOREIGN KEY(recordingId) REFERENCES recordings(id) ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_recording_gps_points_raw_recordingId ON recording_gps_points_raw(recordingId)"
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS recording_imu_samples (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        recordingId INTEGER NOT NULL,
                        source TEXT NOT NULL,
                        sensorType TEXT NOT NULL,
                        x REAL NOT NULL,
                        y REAL NOT NULL,
                        z REAL NOT NULL,
                        capturedAtEpochMs INTEGER NOT NULL,
                        FOREIGN KEY(recordingId) REFERENCES recordings(id) ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_recording_imu_samples_recordingId ON recording_imu_samples(recordingId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_recording_imu_samples_capturedAtEpochMs ON recording_imu_samples(capturedAtEpochMs)")
            }
        }

        @Volatile
        private var instance: Survey360Database? = null

        fun get(): Survey360Database {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    InstaApp.instance,
                    Survey360Database::class.java,
                    "survey360.db"
                )
                    .addMigrations(MIGRATION_3_4, MIGRATION_4_5)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
