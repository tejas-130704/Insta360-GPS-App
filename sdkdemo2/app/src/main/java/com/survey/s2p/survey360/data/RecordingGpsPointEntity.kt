package com.survey.s2p.survey360.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Filtered GPS samples (after [com.survey.s2p.survey360.core.OnlineGpsFilter]). */
@Entity(
    tableName = "recording_gps_points",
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
data class RecordingGpsPointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val recordingId: Long,
    val latitude: Double,
    val longitude: Double,
    val capturedAtEpochMs: Long
)
