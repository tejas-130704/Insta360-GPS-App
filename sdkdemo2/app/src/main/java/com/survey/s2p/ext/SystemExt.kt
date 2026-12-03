package com.survey.s2p.ext

import android.app.Service
import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.VibrationEffect
import android.os.Vibrator
import com.survey.s2p.InstaApp

val connectedWiFiSsid: String
    get() {
        val wifiManager = InstaApp.instance.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val rawSsid = runCatching { wifiManager.connectionInfo?.ssid }.getOrNull()
        if (!rawSsid.isNullOrBlank() && rawSsid != "<unknown ssid>") {
            return rawSsid.removeSurrounding("\"")
        }
        val net = com.survey.s2p.util.NetworkManager.cameraNet
        if (net != null) {
            val caps = runCatching { connectivityManager.getNetworkCapabilities(net) }.getOrNull()
            val info = caps?.transportInfo as? android.net.wifi.WifiInfo
            val capsSsid = info?.ssid?.removeSurrounding("\"")
            if (!capsSsid.isNullOrBlank() && capsSsid != "<unknown ssid>") {
                return capsSsid
            }
        }
        return rawSsid?.removeSurrounding("\"") ?: ""
    }


fun vibrate(secMill: Long, amplitude: Int) {
    val vibrator = InstaApp.instance.getSystemService(Service.VIBRATOR_SERVICE) as Vibrator
    vibrator.vibrate(VibrationEffect.createOneShot(secMill, amplitude))
}

val connectivityManager: ConnectivityManager
    get() = InstaApp.instance.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager


val wifiManager: WifiManager
    get() = InstaApp.instance.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager