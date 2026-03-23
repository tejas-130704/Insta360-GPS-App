package com.survey.s2p.survey360.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface RecordingImuSampleDao {
    @Insert
    suspend fun insertAll(points: List<RecordingImuSampleEntity>)

    @Query("SELECT * FROM recording_imu_samples WHERE recordingId = :recordingId ORDER BY capturedAtEpochMs ASC")
    suspend fun getByRecording(recordingId: Long): List<RecordingImuSampleEntity>
}
