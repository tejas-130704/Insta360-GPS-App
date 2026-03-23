package com.survey.s2p.survey360.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "recording_imu_samples",
    foreignKeys = [
        ForeignKey(
            entity = RecordingEntity::class,
            parentColumns = ["id"],
            childColumns = ["recordingId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("recordingId"), Index("capturedAtEpochMs")]
)
data class RecordingImuSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val recordingId: Long,
    val source: String,
    val sensorType: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val capturedAtEpochMs: Long
)
