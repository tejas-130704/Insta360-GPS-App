package com.survey.s2p.survey360.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface RecordingGpsPointRawDao {
    @Insert
    suspend fun insertAll(points: List<RecordingGpsPointRawEntity>)

    @Query("SELECT * FROM recording_gps_points_raw WHERE recordingId = :recordingId ORDER BY capturedAtEpochMs ASC")
    suspend fun getByRecording(recordingId: Long): List<RecordingGpsPointRawEntity>
}
