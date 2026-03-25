package com.survey.s2p.survey360.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Raw GPS samples from the OS before filtering. */
@Entity(
    tableName = "recording_gps_points_raw",
    foreignKeys = [
        ForeignKey(
            entity = RecordingEntity::class,
            parentColumns = ["id"],
            childColumns = ["recordingId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("recordingId")]
)
data class RecordingGpsPointRawEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val recordingId: Long,
    val latitude: Double,
    val longitude: Double,
    val capturedAtEpochMs: Long
)
