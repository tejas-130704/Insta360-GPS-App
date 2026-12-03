package com.survey.s2p.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.arashivision.sdkcamera.camera.InstaCameraManager
import com.survey.s2p.InstaApp
import com.survey.s2p.ext.connectivityManager
import com.elvishew.xlog.Logger
import com.elvishew.xlog.XLog

object NetworkManager {

    private val logger: Logger = XLog.tag(NetworkManager::class.java.simpleName).build()

    var mobileNet: Network? = null
        private set

    var wifiNet: Network? = null
        private set

    var onWifiAvailableListener: ((Network) -> Unit)? = null
    var onWifiLostListener: ((Network) -> Unit)? = null

    val cameraNet: Network?
        get() {
            // 1. Check cached wifiNet
            wifiNet?.let { net ->
                val caps = runCatching { connectivityManager.getNetworkCapabilities(net) }.getOrNull()
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    return net
                }
            }
            // 2. Scan all active networks for TRANSPORT_WIFI
            runCatching {
                connectivityManager.allNetworks.forEach { network ->
                    val caps = connectivityManager.getNetworkCapabilities(network) ?: return@forEach
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        wifiNet = network
                        return network
                    }
                }
            }
            return null
        }

    fun bindCameraNetwork(): Boolean = kotlin.runCatching {
        val net = cameraNet ?: run {
            logger.w("bindCameraNetwork: No active Wi-Fi network found")
            return false
        }
        val bound = connectivityManager.bindProcessToNetwork(net)
        InstaCameraManager.getInstance().setNetIdToCamera(net.networkHandle)
        logger.d("bindCameraNetwork: networkHandle=${net.networkHandle}, bound=$bound")
        bound
    }.getOrDefault(false)

    fun unbindCameraNetwork() {
        runCatching {
            connectivityManager.bindProcessToNetwork(null)
            logger.d("unbindCameraNetwork: unbound process network")
        }
    }

    private var mNetworkCallback: ConnectivityManager.NetworkCallback? = null

    fun startNetworkListener() {
        val connManager: ConnectivityManager =
            InstaApp.instance.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

        // Listen for all networks (cellular and wifi, with or without internet)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

        mNetworkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                super.onAvailable(network)
                val caps = connManager.getNetworkCapabilities(network)
                val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                val isCellular = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
                logger.d("onAvailable: handle=${network.networkHandle}, isWifi=$isWifi, isCellular=$isCellular")
                if (isWifi) {
                    wifiNet = network
                    bindCameraNetwork()
                    onWifiAvailableListener?.invoke(network)
                } else if (isCellular) {
                    mobileNet = network
                }
            }

            override fun onLost(network: Network) {
                super.onLost(network)
                logger.d("onLost: handle=${network.networkHandle}")
                if (wifiNet == network) {
                    wifiNet = null
                    unbindCameraNetwork()
                    onWifiLostListener?.invoke(network)
                } else if (mobileNet == network) {
                    mobileNet = null
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                super.onCapabilitiesChanged(network, networkCapabilities)
                if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    wifiNet = network
                }
            }
        }
        runCatching {
            connManager.registerNetworkCallback(request, mNetworkCallback!!)
        }.onFailure {
            logger.e("Failed to register network callback", it)
        }
    }
}
