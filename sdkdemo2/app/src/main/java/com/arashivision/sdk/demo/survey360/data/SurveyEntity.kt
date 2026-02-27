package com.arashivision.sdk.demo.survey360.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "surveys")
data class SurveyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val areaName: String,
    val district: String,
    val pinCode: String,
    val state: String,
    val surveyorName: String,
    val createdAtEpochMs: Long
)
