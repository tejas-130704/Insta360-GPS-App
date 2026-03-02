package com.survey.s2p.ui.shot

import com.survey.s2p.base.BaseEvent
import com.survey.s2p.base.EventStatus

open class ShotEvent : BaseEvent {
    class InitShotEvent(var status: EventStatus) : ShotEvent()
    class SwitchPanoramaSensorModeEvent(var status: EventStatus) : ShotEvent()
    object SDCardDisableEvent : ShotEvent()
    class CaptureTimeChangedEvent(var time: Long) : ShotEvent()
    object CaptureStartingEvent : ShotEvent()
    object CaptureStoppingEvent : ShotEvent()
    class CaptureErrorEvent(var code: Int) : ShotEvent()
    class CaptureWorkingEvent(var isSingleClickAction: Boolean) : ShotEvent()
    class CaptureCountChangedEvent(var count: Int) : ShotEvent()
    class CaptureFinishEvent(var paths: List<String>) : ShotEvent()

}