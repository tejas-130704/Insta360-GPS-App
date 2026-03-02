package com.survey.s2p.ui.main

import com.survey.s2p.base.BaseEvent

interface MainEvent : BaseEvent {

    object PermissionGrantedEvent : MainEvent

    object PermissionDeniedEvent : MainEvent
}
