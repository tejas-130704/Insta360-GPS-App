package com.survey.s2p.survey360.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.survey.s2p.InstaApp

object GpsUtils {

    fun isGpsEnabled(): Boolean {
        val locationManager = InstaApp.instance.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { locationManager.isLocationEnabled }.getOrDefault(false)
        } else {
            runCatching {
                locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }.getOrDefault(false)
        }
    }

    fun hasLocationPermission(): Boolean {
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

    fun getLastKnownLatLng(): Pair<Double, Double>? {
        return getLastKnownLocation()?.let { it.latitude to it.longitude }
    }

    fun getLastKnownLocation(): Location? {
        val locationManager = InstaApp.instance.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return kotlin.runCatching {
            val providers = mutableListOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (runCatching { locationManager.allProviders.contains(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)) {
                    providers.add(0, LocationManager.FUSED_PROVIDER)
                }
            }
            providers.asSequence()
                .mapNotNull { provider -> runCatching { locationManager.getLastKnownLocation(provider) }.getOrNull() }
                .maxByOrNull { it.time }
        }.getOrNull()
    }
}
