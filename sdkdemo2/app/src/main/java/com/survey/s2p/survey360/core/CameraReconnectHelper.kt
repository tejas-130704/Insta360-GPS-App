package com.survey.s2p.survey360.core

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.arashivision.insta360.basecamera.camera.CameraType
import com.arashivision.insta360.basecamera.camera.CameraWifiPrefix
import com.survey.s2p.ext.connectedWiFiSsid
import com.survey.s2p.ext.instaCameraManager
import com.arashivision.sdkcamera.camera.InstaCameraManager
import com.survey.s2p.survey360.core.UiSoundManager

object CameraReconnectHelper {
    fun showReconnectDialog(
        activity: androidx.appcompat.app.AppCompatActivity,
        onStatus: (String) -> Unit
    ) {
        val options = arrayOf("CONNECT", "DISCONNECT")
        val cameraConnected = instaCameraManager.cameraConnectedType == InstaCameraManager.CONNECT_TYPE_WIFI ||
                instaCameraManager.cameraConnectedType == InstaCameraManager.CONNECT_TYPE_USB
        AlertDialog.Builder(activity)
            .setTitle("Camera Connection")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        if (cameraConnected) {
                            Toast.makeText(activity, "Camera already connected. Disconnect first.", Toast.LENGTH_SHORT).show()
                        } else {
                            androidx.appcompat.app.AlertDialog.Builder(activity)
                                .setTitle("Turn off mobile data")
                                .setMessage("For best stability, turn off mobile data before connecting to the camera.")
                                .setPositiveButton("Continue") { _, _ ->
                                    reconnectWiFi(activity, onStatus)
                                }
                                .setNegativeButton("Cancel", null)
                                .show()
                        }
                    }
                    1 -> {
                        if (!cameraConnected) {
                            Toast.makeText(activity, "No camera connected to disconnect.", Toast.LENGTH_SHORT).show()
                        } else {
                            disconnect(onStatus)
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun reconnectWiFi(activity: androidx.appcompat.app.AppCompatActivity, onStatus: (String) -> Unit) {
        val wifiPrefix = CameraWifiPrefix.getCameraWifiPrefixByName(connectedWiFiSsid)
        val cameraType: CameraType = wifiPrefix.cameraTypeV2
        if (cameraType == CameraType.UNKNOWN) {
            AlertDialog.Builder(activity)
                .setTitle("Camera WiFi not connected")
                .setMessage(
                    "The camera's WiFi may have turned off.\n\n" +
                    "1) Turn on WiFi on the camera device.\n" +
                    "2) On your phone, connect to the camera's WiFi network (e.g. Insta360-XXX).\n" +
                    "3) Return to this app and tap Reconnect again."
                )
                .setPositiveButton("Open WiFi settings") { _, _ ->
                    activity.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    onStatus("Open WiFi settings, connect to camera, then return and tap Reconnect.")
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        instaCameraManager.openCamera(InstaCameraManager.CONNECT_TYPE_WIFI)
        onStatus("Connecting...")
    }

    private fun reconnectUsb(onStatus: (String) -> Unit) {
        instaCameraManager.openCamera(InstaCameraManager.CONNECT_TYPE_USB)
        onStatus("Reconnecting camera via USB...")
    }

    private fun disconnect(onStatus: (String) -> Unit) {
        instaCameraManager.closeCamera()
        UiSoundManager.markUserInitiatedDisconnect()
        UiSoundManager.playDisconnect()
        onStatus("Disconnecting camera...")
    }
}
