package com.survey.s2p.survey360.core

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.arashivision.sdkcamera.camera.InstaCameraManager
import com.survey.s2p.ext.connectedWiFiSsid
import com.survey.s2p.ext.instaCameraManager
import com.survey.s2p.util.NetworkManager

object CameraReconnectHelper {

    fun showReconnectDialog(
        activity: androidx.appcompat.app.AppCompatActivity,
        onStatus: (String) -> Unit
    ) {
        val options = arrayOf("CONNECT (Wi-Fi)", "CONNECT (USB)", "DISCONNECT")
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
                            reconnectWiFi(activity, onStatus)
                        }
                    }
                    1 -> {
                        if (cameraConnected) {
                            Toast.makeText(activity, "Camera already connected. Disconnect first.", Toast.LENGTH_SHORT).show()
                        } else {
                            reconnectUsb(onStatus)
                        }
                    }
                    2 -> {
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

    fun reconnectWiFi(activity: androidx.appcompat.app.AppCompatActivity, onStatus: (String) -> Unit) {
        val wifiNet = NetworkManager.cameraNet
        if (wifiNet == null) {
            AlertDialog.Builder(activity)
                .setTitle("Camera Wi-Fi Not Connected")
                .setMessage(
                    "Your phone is not connected to the camera's Wi-Fi network.\n\n" +
                    "1) Turn on Wi-Fi on your Insta360 camera.\n" +
                    "2) On your phone, open Settings -> Wi-Fi and connect to the camera's network (e.g. Insta360-XXX).\n" +
                    "3) Return to this app."
                )
                .setPositiveButton("Open Wi-Fi Settings") { _, _ ->
                    activity.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    onStatus("Open Wi-Fi settings, connect to camera, then return.")
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        // Active Wi-Fi network detected on phone!
        val bound = NetworkManager.bindCameraNetwork()
        instaCameraManager.openCamera(InstaCameraManager.CONNECT_TYPE_WIFI)
        val ssid = connectedWiFiSsid
        val statusMsg = if (ssid.isNotBlank()) "Connecting to $ssid..." else "Reconnecting camera via Wi-Fi..."
        onStatus(statusMsg)
    }

    fun reconnectUsb(onStatus: (String) -> Unit) {
        instaCameraManager.openCamera(InstaCameraManager.CONNECT_TYPE_USB)
        onStatus("Reconnecting camera via USB...")
    }

    fun disconnect(onStatus: (String) -> Unit) {
        instaCameraManager.closeCamera()
        NetworkManager.unbindCameraNetwork()
        UiSoundManager.markUserInitiatedDisconnect()
        UiSoundManager.playDisconnect()
        onStatus("Disconnecting camera...")
    }
}
