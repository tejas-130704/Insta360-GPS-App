package com.arashivision.sdk.demo.survey360.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update

@Dao
interface RecordingDao {
    @Insert
    suspend fun insert(recording: RecordingEntity): Long

    @Query("SELECT * FROM recordings WHERE surveyId = :surveyId ORDER BY capturedAtEpochMs DESC")
    suspend fun getBySurvey(surveyId: Long): List<RecordingEntity>

    @Query("SELECT COUNT(*) FROM recordings WHERE surveyId = :surveyId")
    suspend fun countBySurvey(surveyId: Long): Int

    @Update
    suspend fun update(recording: RecordingEntity)

    @Query("DELETE FROM recordings WHERE id = :recordingId")
    suspend fun deleteById(recordingId: Long)
}
