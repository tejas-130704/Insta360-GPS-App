package com.survey.s2p.base

import com.arashivision.sdkcamera.camera.model.TemperatureLevel

interface BaseEvent {

    object CameraBatteryLowEvent : BaseEvent

    class CameraSDCardStateChangedEvent(var enabled: Boolean) : BaseEvent

    class CameraBatteryUpdateEvent(var batteryLevel: Int, var isCharging: Boolean) : BaseEvent

    class CameraStorageChangedEvent(var freeSpace: Long, var totalSpace: Long) : BaseEvent

    class CameraStatusChangedEvent(var enable: Boolean, var connectType: Int) : BaseEvent

    class CameraTemperatureChangedEvent(var tempLevel: TemperatureLevel?) : BaseEvent

    /** Emitted when opening the camera fails (e.g. reconnect from preview page). */
    class CameraConnectErrorEvent(var errorCode: Int) : BaseEvent
}

enum class EventStatus {
    START,
    SUCCESS,
    PROGRESS,
    FAILED
}