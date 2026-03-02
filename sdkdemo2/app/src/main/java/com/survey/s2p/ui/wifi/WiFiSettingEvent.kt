package com.survey.s2p.ui.wifi

import com.survey.s2p.base.BaseEvent
import com.survey.s2p.base.EventStatus

open class WiFiSettingEvent : BaseEvent {
    class InitWifiSettingEvent(
        val status: EventStatus,
        val country: String? = null,
        val channelList: IntArray? = null,
        val channel: Int? = null
    ) : WiFiSettingEvent()

    class SetWiFiChannelEvent(val status: EventStatus) : WiFiSettingEvent()

    class SetWiFiCountryEvent(val status: EventStatus) : WiFiSettingEvent()

    class OpenCameraWiFiEvent(val status: EventStatus) : WiFiSettingEvent()

    class CloseCameraWiFiEvent(val status: EventStatus) : WiFiSettingEvent()
}