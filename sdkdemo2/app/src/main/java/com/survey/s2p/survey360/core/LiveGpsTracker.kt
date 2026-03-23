package com.survey.s2p.survey360.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import androidx.core.content.ContextCompat
import com.survey.s2p.InstaApp

data class GpsPointSample(
    val latitude: Double,
    val longitude: Double,
    val capturedAtEpochMs: Long
)

class LiveGpsTracker(
    private val onPoint: (GpsPointSample) -> Unit
) {
    companion object {
        private const val GPS_MAX_HZ = 50
        private const val GPS_MIN_INTERVAL_MS = 1000L / GPS_MAX_HZ
    }

    private val locationManager by lazy {
        InstaApp.instance.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    }

    private var tracking = false
    private var lastEmittedAtEpochMs = 0L

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val capturedAtEpochMs = location.time.takeIf { it > 0 } ?: System.currentTimeMillis()
            if (capturedAtEpochMs - lastEmittedAtEpochMs < GPS_MIN_INTERVAL_MS) return
            lastEmittedAtEpochMs = capturedAtEpochMs
            onPoint(
                GpsPointSample(
                    latitude = location.latitude,
                    longitude = location.longitude,
                    capturedAtEpochMs = capturedAtEpochMs
                )
            )
        }

        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    fun start() {
        if (tracking || !hasLocationPermission()) return
        tracking = true
        lastEmittedAtEpochMs = 0L
        kotlin.runCatching {
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                GPS_MIN_INTERVAL_MS,
                0f,
                listener
            )
        }
        kotlin.runCatching {
            locationManager.requestLocationUpdates(
                LocationManager.NETWORK_PROVIDER,
                GPS_MIN_INTERVAL_MS,
                0f,
                listener
            )
        }
    }

    fun stop() {
        if (!tracking) return
        tracking = false
        kotlin.runCatching { locationManager.removeUpdates(listener) }
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            InstaApp.instance,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            InstaApp.instance,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }
}
