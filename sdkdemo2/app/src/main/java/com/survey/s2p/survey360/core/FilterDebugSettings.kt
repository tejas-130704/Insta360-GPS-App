package com.survey.s2p.survey360.core

import java.util.concurrent.atomic.AtomicInteger

object FilterDebugSettings {
    @Volatile
    var gpsFilterEnabled: Boolean = true

    @Volatile
    var imuFilterEnabled: Boolean = true

    @Volatile
    var lastVerdict: String = "UNSET"

    private val gpsAccepted = AtomicInteger(0)
    private val gpsRejected = AtomicInteger(0)
    private val imuAccepted = AtomicInteger(0)
    private val imuRejected = AtomicInteger(0)

    fun resetCounters() {
        gpsAccepted.set(0)
        gpsRejected.set(0)
        imuAccepted.set(0)
        imuRejected.set(0)
    }

    fun incGpsAccepted() {
        gpsAccepted.incrementAndGet()
    }

    fun incGpsRejected() {
        gpsRejected.incrementAndGet()
    }

    fun incImuAccepted() {
        imuAccepted.incrementAndGet()
    }

    fun incImuRejected() {
        imuRejected.incrementAndGet()
    }

    fun snapshot(): Map<String, Int> {
        return mapOf(
            "gpsAccepted" to gpsAccepted.get(),
            "gpsRejected" to gpsRejected.get(),
            "imuAccepted" to imuAccepted.get(),
            "imuRejected" to imuRejected.get(),
        )
    }
}
