package com.arashivision.sdk.demo.survey360.core

import android.content.Context
import android.location.LocationManager
import com.arashivision.sdk.demo.InstaApp

object GpsUtils {
    fun isGpsEnabled(): Boolean {
        val locationManager = InstaApp.instance.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
    }

    fun getLastKnownLatLng(): Pair<Double, Double>? {
        val locationManager = InstaApp.instance.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return kotlin.runCatching {
            val providers = listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
            providers.asSequence()
                .mapNotNull { provider -> locationManager.getLastKnownLocation(provider) }
                .maxByOrNull { it.time }
                ?.let { it.latitude to it.longitude }
        }.getOrNull()
    }
}
