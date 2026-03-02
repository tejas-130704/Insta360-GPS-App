package com.survey.s2p.ui.setting

import com.survey.s2p.base.BaseEvent
import com.survey.s2p.base.EventStatus
import java.io.File

interface SettingEvent : BaseEvent {

    class ExportLogEvent(var status: EventStatus, var zipFile: File? = null) : SettingEvent

}
