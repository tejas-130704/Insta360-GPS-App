package com.survey.s2p.ui.ability

import com.survey.s2p.base.BaseEvent
import com.survey.s2p.base.EventStatus

interface AbilityEvent : BaseEvent {

    class FormatSdCardEvent(var status: EventStatus) : AbilityEvent
    class ActiveCameraEvent(var status: EventStatus, var error: String = "") : AbilityEvent

}
