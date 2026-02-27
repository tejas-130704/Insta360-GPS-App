package com.arashivision.sdk.demo.survey360.core

import android.content.Context
import android.location.LocationManager
import com.arashivision.sdk.demo.InstaApp

object GpsUtils {
    fun isGpsEnabled(): Boolean {
        val locationManager = InstaApp.instance.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
    }
}
