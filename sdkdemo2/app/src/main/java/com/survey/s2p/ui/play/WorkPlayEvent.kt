package com.survey.s2p.ui.play

import com.survey.s2p.base.BaseEvent
import com.survey.s2p.base.EventStatus


open class WorkPlayEvent : BaseEvent {

    enum class ExportStatus {
        START,
        PROGRESS,
        SUCCESS,
        FAILED,
        CANCEL
    }
    class ExportMediaEvent(
        var exportStatus: ExportStatus,
        var exportPath: String = "",
        var progress: Float = 0f,
        var error: String = ""
    ) : WorkPlayEvent()

    class HDRStitchEvent(var status: EventStatus) : WorkPlayEvent()
    class PureShotStitchEvent(var status: EventStatus) : WorkPlayEvent()

    class TryLoadExtraDataEvent(var status: EventStatus) : WorkPlayEvent()
}
