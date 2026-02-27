package com.arashivision.sdk.demo.survey360.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface SurveyDao {
    @Insert
    suspend fun insert(survey: SurveyEntity): Long

    @Query("SELECT * FROM surveys ORDER BY createdAtEpochMs DESC")
    suspend fun getAll(): List<SurveyEntity>

    @Query("SELECT * FROM surveys WHERE id = :surveyId LIMIT 1")
    suspend fun getById(surveyId: Long): SurveyEntity?
}
