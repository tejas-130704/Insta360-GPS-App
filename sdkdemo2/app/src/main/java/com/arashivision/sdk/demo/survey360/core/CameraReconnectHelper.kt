package com.arashivision.sdk.demo.survey360.core

import androidx.appcompat.app.AlertDialog
import com.arashivision.insta360.basecamera.camera.CameraType
import com.arashivision.insta360.basecamera.camera.CameraWifiPrefix
import com.arashivision.sdk.demo.ext.connectedWiFiSsid
import com.arashivision.sdk.demo.ext.instaCameraManager
import com.arashivision.sdkcamera.camera.InstaCameraManager

object CameraReconnectHelper {
    fun showReconnectDialog(
        activity: androidx.appcompat.app.AppCompatActivity,
        onStatus: (String) -> Unit
    ) {
        val options = arrayOf("Reconnect via WiFi", "Reconnect via USB", "Disconnect camera")
        AlertDialog.Builder(activity)
            .setTitle("Camera Connection")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> reconnectWiFi(onStatus)
                    1 -> reconnectUsb(onStatus)
                    2 -> disconnect(onStatus)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun reconnectWiFi(onStatus: (String) -> Unit) {
        val wifiPrefix = CameraWifiPrefix.getCameraWifiPrefixByName(connectedWiFiSsid)
        val cameraType: CameraType = wifiPrefix.cameraTypeV2
        if (cameraType == CameraType.UNKNOWN) {
            onStatus("Connect your phone to Insta360 camera WiFi first, then retry.")
            return
        }
        instaCameraManager.openCamera(InstaCameraManager.CONNECT_TYPE_WIFI)
        onStatus("Reconnecting camera via WiFi...")
    }

    private fun reconnectUsb(onStatus: (String) -> Unit) {
        instaCameraManager.openCamera(InstaCameraManager.CONNECT_TYPE_USB)
        onStatus("Reconnecting camera via USB...")
    }

    private fun disconnect(onStatus: (String) -> Unit) {
        instaCameraManager.closeCamera()
        onStatus("Disconnecting camera...")
    }
}
