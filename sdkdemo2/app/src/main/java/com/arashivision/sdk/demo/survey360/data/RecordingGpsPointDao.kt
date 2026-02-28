package com.arashivision.sdk.demo.survey360.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface RecordingGpsPointDao {
    @Insert
    suspend fun insertAll(points: List<RecordingGpsPointEntity>)

    @Query("SELECT * FROM recording_gps_points WHERE recordingId = :recordingId ORDER BY capturedAtEpochMs ASC")
    suspend fun getByRecording(recordingId: Long): List<RecordingGpsPointEntity>
}
