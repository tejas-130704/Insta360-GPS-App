package com.survey.s2p.survey360.core

import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.survey.s2p.InstaApp

data class GpsPointSample(
    val latitude: Double,
    val longitude: Double,
    val capturedAtEpochMs: Long,
    val accuracyMeters: Float = 0f,
    val provider: String = ""
)

enum class GpsLockState {
    DISABLED,      // Location is turned off in Android settings
    SEARCHING,     // Location is on, waiting for first satellite fix
    INITIALIZING,  // Location fix received, but accuracy is too coarse (> 15m) or settling
    LOCKED         // High accuracy fix received (<= 15m) and ready for recording
}

data class GpsStatusInfo(
    val state: GpsLockState,
    val accuracyMeters: Float = Float.MAX_VALUE,
    val provider: String = "",
    val message: String = ""
)

class LiveGpsTracker(
    private val onPoint: (GpsPointSample) -> Unit,
    private val onStatusChanged: ((GpsStatusInfo) -> Unit)? = null
) {
    companion object {
        const val ACCURACY_LOCK_THRESHOLD_METERS = 15.0f
        const val ACCURACY_UNLOCK_THRESHOLD_METERS = 22.0f
        private const val GPS_INTERVAL_MS = 1000L
        private const val GPS_MIN_INTERVAL_MS = 500L
    }

    private val locationManager by lazy {
        InstaApp.instance.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    }

    private var fusedClient: FusedLocationProviderClient? = null
    private var locationCallback: LocationCallback? = null

    private var tracking = false
    private var lastEmittedAtEpochMs = 0L
    private var lastEmittedLat = 0.0
    private var lastEmittedLon = 0.0

    private var currentLockState: GpsLockState = GpsLockState.SEARCHING
    private var consecutiveAccurateCount = 0

    private fun handleNewLocation(location: Location) {
        val capturedAtEpochMs = location.time.takeIf { it > 0 } ?: System.currentTimeMillis()

        // Deduplicate if arriving within GPS_MIN_INTERVAL_MS with identical coordinates
        if (capturedAtEpochMs - lastEmittedAtEpochMs < GPS_MIN_INTERVAL_MS &&
            location.latitude == lastEmittedLat && location.longitude == lastEmittedLon
        ) {
            return
        }

        val accuracy = if (location.hasAccuracy()) location.accuracy else 999.0f
        val provider = location.provider ?: "fused"

        // Evaluate lock state with hysteresis:
        // - To enter LOCKED: requires accuracy <= 15m and at least 2 consecutive accurate fixes
        // - To drop out of LOCKED: requires accuracy > 22m
        val newState = when {
            accuracy <= ACCURACY_LOCK_THRESHOLD_METERS -> {
                consecutiveAccurateCount++
                if (consecutiveAccurateCount >= 2 || currentLockState == GpsLockState.LOCKED) {
                    GpsLockState.LOCKED
                } else {
                    GpsLockState.INITIALIZING
                }
            }
            currentLockState == GpsLockState.LOCKED && accuracy <= ACCURACY_UNLOCK_THRESHOLD_METERS -> {
                GpsLockState.LOCKED
            }
            else -> {
                consecutiveAccurateCount = 0
                GpsLockState.INITIALIZING
            }
        }

        currentLockState = newState
        val msg = when (newState) {
            GpsLockState.LOCKED -> "Locked (±${accuracy.toInt()}m)"
            GpsLockState.INITIALIZING -> "Initializing (±${accuracy.toInt()}m)"
            GpsLockState.SEARCHING -> "Searching satellites..."
            GpsLockState.DISABLED -> "GPS Disabled"
        }
        onStatusChanged?.invoke(GpsStatusInfo(newState, accuracy, provider, msg))

        lastEmittedAtEpochMs = capturedAtEpochMs
        lastEmittedLat = location.latitude
        lastEmittedLon = location.longitude

        onPoint(
            GpsPointSample(
                latitude = location.latitude,
                longitude = location.longitude,
                capturedAtEpochMs = capturedAtEpochMs,
                accuracyMeters = accuracy,
                provider = provider
            )
        )
    }

    private val legacyListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleNewLocation(location)
        }

        override fun onProviderEnabled(provider: String) {
            checkCurrentStatus()
        }

        override fun onProviderDisabled(provider: String) {
            checkCurrentStatus()
        }

        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    fun checkCurrentStatus() {
        val enabled = GpsUtils.isGpsEnabled() && GpsUtils.hasLocationPermission()
        if (!enabled) {
            currentLockState = GpsLockState.DISABLED
            consecutiveAccurateCount = 0
            onStatusChanged?.invoke(GpsStatusInfo(GpsLockState.DISABLED, message = "Location disabled in settings"))
        } else if (currentLockState == GpsLockState.DISABLED) {
            currentLockState = GpsLockState.SEARCHING
            onStatusChanged?.invoke(GpsStatusInfo(GpsLockState.SEARCHING, message = "Searching satellites..."))
        }
    }

    fun start() {
        if (tracking || !GpsUtils.hasLocationPermission()) return
        tracking = true
        lastEmittedAtEpochMs = 0L
        consecutiveAccurateCount = 0
        currentLockState = if (GpsUtils.isGpsEnabled()) GpsLockState.SEARCHING else GpsLockState.DISABLED

        onStatusChanged?.invoke(
            GpsStatusInfo(
                state = currentLockState,
                message = if (currentLockState == GpsLockState.SEARCHING) "Searching satellites..." else "GPS Disabled"
            )
        )

        // Primary: Google Play Services FusedLocationProviderClient (1s interval, PRIORITY_HIGH_ACCURACY)
        val fusedSuccess = runCatching {
            val client = LocationServices.getFusedLocationProviderClient(InstaApp.instance)
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, GPS_INTERVAL_MS)
                .setMinUpdateIntervalMillis(GPS_MIN_INTERVAL_MS)
                .setMinUpdateDistanceMeters(0f)
                .build()

            val callback = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    result.lastLocation?.let { handleNewLocation(it) }
                }
            }
            client.requestLocationUpdates(request, callback, Looper.getMainLooper())
            fusedClient = client
            locationCallback = callback
            true
        }.getOrDefault(false)

        // Fallback: LocationManager if FusedLocationProviderClient fails
        if (!fusedSuccess) {
            val looper = Looper.getMainLooper()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    if (locationManager.allProviders.contains(LocationManager.FUSED_PROVIDER)) {
                        locationManager.requestLocationUpdates(
                            LocationManager.FUSED_PROVIDER,
                            GPS_INTERVAL_MS,
                            0f,
                            legacyListener,
                            looper
                        )
                    }
                }
            }
            runCatching {
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    GPS_INTERVAL_MS,
                    0f,
                    legacyListener,
                    looper
                )
            }
        }
    }

    fun stop() {
        if (!tracking) return
        tracking = false
        consecutiveAccurateCount = 0
        locationCallback?.let { cb ->
            runCatching { fusedClient?.removeLocationUpdates(cb) }
            locationCallback = null
        }
        runCatching { locationManager.removeUpdates(legacyListener) }
    }
}
