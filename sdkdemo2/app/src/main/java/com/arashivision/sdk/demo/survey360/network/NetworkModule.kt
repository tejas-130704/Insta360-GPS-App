package com.arashivision.sdk.demo.survey360.network

import com.arashivision.sdk.demo.BuildConfig
import com.google.gson.Gson
import retrofit2.HttpException
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object NetworkModule {
    private val BASE_URL: String
        get() = BuildConfig.SURVEY_API_BASE_URL

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .addInterceptor(HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BODY })
            .build()
    }

    val api: SurveyApiService by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(SurveyApiService::class.java)
    }

    private val gson = Gson()

    /** Extract backend error message from HttpException (400/422). */
    fun errorMessage(throwable: Throwable): String {
        if (throwable is HttpException) {
            val body = throwable.response()?.errorBody()?.string() ?: return throwable.message()
            return try {
                val err = gson.fromJson(body, ErrorDetail::class.java)
                when (val d = err.detail) {
                    is String -> d
                    is List<*> -> (d.firstOrNull() as? Map<*, *>)?.get("msg")?.toString() ?: body
                    else -> throwable.message() ?: "Request failed"
                }
            } catch (_: Exception) {
                throwable.message() ?: "Request failed (${throwable.response()?.code()})"
            }
        }
        return throwable.message ?: "Request failed"
    }
}
