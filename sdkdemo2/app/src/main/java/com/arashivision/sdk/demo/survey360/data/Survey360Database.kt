package com.arashivision.sdk.demo.survey360.data

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.arashivision.sdk.demo.InstaApp

@Database(entities = [SurveyEntity::class, RecordingEntity::class], version = 1, exportSchema = false)
abstract class Survey360Database : RoomDatabase() {
    abstract fun surveyDao(): SurveyDao
    abstract fun recordingDao(): RecordingDao

    companion object {
        @Volatile
        private var instance: Survey360Database? = null

        fun get(): Survey360Database {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    InstaApp.instance,
                    Survey360Database::class.java,
                    "survey360.db"
                ).build().also { instance = it }
            }
        }
    }
}
