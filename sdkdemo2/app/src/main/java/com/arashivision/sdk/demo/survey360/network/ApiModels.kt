package com.arashivision.sdk.demo.survey360.network

import com.google.gson.annotations.SerializedName

data class AuthRequest(
    @SerializedName("name") val name: String? = null,
    @SerializedName("email") val email: String,
    @SerializedName("password") val password: String
)

/** Backend error body: {"detail": "message"} or {"detail": ["list"]} */
data class ErrorDetail(
    @SerializedName("detail") val detail: Any? = null
)

data class AuthResponse(
    val userId: Long,
    val name: String,
    val email: String,
    val token: String
)

data class UploadResponse(
    val recordingId: Long,
    val remotePath: String,
    val uploadedAt: String
)
