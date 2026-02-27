package com.arashivision.sdk.demo.survey360.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.arashivision.sdk.demo.InstaApp

object ConnectivityUtils {
    private val connectivityManager by lazy {
        InstaApp.instance.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }

    fun isInternetAvailable(): Boolean {
        val network = connectivityManager.activeNetwork ?: return false
        val caps = connectivityManager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
