package com.survey.s2p.survey360.network

import okhttp3.MultipartBody
import okhttp3.RequestBody
import retrofit2.http.Body
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part

interface SurveyApiService {
    @POST("auth/signup")
    suspend fun signup(@Body request: AuthRequest): AuthResponse

    @POST("auth/login")
    suspend fun login(@Body request: AuthRequest): AuthResponse

    @Multipart
    @POST("recordings/upload")
    suspend fun uploadRecording(
        @Part("token") token: RequestBody,
        @Part("surveyorName") surveyorName: RequestBody,
        @Part("areaName") areaName: RequestBody,
        @Part("district") district: RequestBody,
        @Part("pinCode") pinCode: RequestBody,
        @Part("state") state: RequestBody,
        @Part("capturedAt") capturedAt: RequestBody,
        @Part("recordingLogicalName") recordingLogicalName: RequestBody?,
        @Part("cameraFileName") cameraFileName: RequestBody?,
        @Part("cameraFilePath") cameraFilePath: RequestBody?,
        @Part("gpsLatitude") gpsLatitude: RequestBody?,
        @Part("gpsLongitude") gpsLongitude: RequestBody?,
        @Part("gpsTrackJson") gpsTrackJson: RequestBody?,
        @Part("gpsTrackRawJson") gpsTrackRawJson: RequestBody?,
        @Part("imuTrackJson") imuTrackJson: RequestBody?,
        @Part("imuSummaryJson") imuSummaryJson: RequestBody?,
        @Part file: MultipartBody.Part?
    ): UploadResponse
}
