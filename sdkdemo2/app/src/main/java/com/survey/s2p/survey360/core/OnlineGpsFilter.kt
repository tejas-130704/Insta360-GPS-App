package com.survey.s2p.survey360.core

import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class OnlineGpsFilterConfig(
    val hardMaxSpeedMps: Double = 20.0,
    val maxAcceptableAccuracyMeters: Float = 22.0f,
    val minSpikeLegM: Double = 15.0,
    val reconnectMaxM: Double = 35.0,
    val triangleRatioThreshold: Double = 2.8,
    val minTurnAngleDeg: Double = 120.0,
    val maxLineDeviationM: Double = 20.0,
    val minTimeGapMs: Long = 250L,
    val microSpikeLineDevM: Double = 5.0,
    val microSmallMoveM: Double = 1.0,
    val smoothWindow: Int = 3,
    val smoothShiftCapM: Double = 4.0,
    val stationaryHoldRadiusM: Double = 1.5,
)

data class OnlineGpsFilterStats(
    val acceptedPoints: Int,
    val rejectedPoints: Int,
    val droppedSpikePoints: Int,
)

/**
 * Streaming GPS filter that adapts the existing offline spike detection to online capture.
 *
 * It keeps a small sliding window so a middle sample can be removed before it is persisted.
 */
class OnlineGpsFilter(
    private val cfg: OnlineGpsFilterConfig = OnlineGpsFilterConfig()
) {
    private val pending = ArrayDeque<GpsPointSample>()
    private var lastCommittedPoint: GpsPointSample? = null
    private var acceptedPoints = 0
    private var rejectedPoints = 0
    private var droppedSpikePoints = 0

    fun reset() {
        pending.clear()
        lastCommittedPoint = null
        acceptedPoints = 0
        rejectedPoints = 0
        droppedSpikePoints = 0
    }

    fun ingest(raw: GpsPointSample): List<GpsPointSample> {
        if (!isValidRange(raw)) {
            rejectedPoints += 1
            return emptyList()
        }
        if (raw.accuracyMeters > cfg.maxAcceptableAccuracyMeters && raw.accuracyMeters > 0f) {
            rejectedPoints += 1
            return emptyList()
        }
        if (pending.isNotEmpty()) {
            val prev = pending.last()
            val dt = raw.capturedAtEpochMs - prev.capturedAtEpochMs
            if (dt <= 0L) {
                rejectedPoints += 1
                return emptyList()
            }
            val dist = haversineMeters(prev, raw)
            if (dt < cfg.minTimeGapMs && dist <= cfg.microSmallMoveM) {
                rejectedPoints += 1
                return emptyList()
            }
            val speed = dist / max(dt / 1000.0, 1e-3)
            if (speed > cfg.hardMaxSpeedMps * 1.5) {
                rejectedPoints += 1
                return emptyList()
            }
        }

        pending.addLast(raw)
        val output = mutableListOf<GpsPointSample>()

        while (pending.size >= 3) {
            val a = pending.elementAt(0)
            val b = pending.elementAt(1)
            val c = pending.elementAt(2)
            if (isSpike(a, b, c)) {
                pending.removeAt(1)
                droppedSpikePoints += 1
                continue
            }
            val emitted = applyLocalSmoothing(a, b, c)
            pending.removeFirst()
            commitIfMoved(emitted, output)
            break
        }
        return output
    }

    fun flush(): List<GpsPointSample> {
        if (pending.isEmpty()) return emptyList()
        val output = mutableListOf<GpsPointSample>()
        while (pending.isNotEmpty()) {
            val point = pending.removeFirst()
            commitIfMoved(point, output)
        }
        return output
    }

    fun stats(): OnlineGpsFilterStats {
        return OnlineGpsFilterStats(
            acceptedPoints = acceptedPoints,
            rejectedPoints = rejectedPoints,
            droppedSpikePoints = droppedSpikePoints,
        )
    }

    private fun isSpike(a: GpsPointSample, b: GpsPointSample, c: GpsPointSample): Boolean {
        val d1 = haversineMeters(a, b)
        val d2 = haversineMeters(b, c)
        val dAc = haversineMeters(a, c)
        val dt1 = b.capturedAtEpochMs - a.capturedAtEpochMs
        val dt2 = c.capturedAtEpochMs - b.capturedAtEpochMs
        val dtAc = c.capturedAtEpochMs - a.capturedAtEpochMs
        if (dt1 <= 0L || dt2 <= 0L || dtAc <= 0L) return false

        val s1 = d1 / max(dt1 / 1000.0, 1e-3)
        val s2 = d2 / max(dt2 / 1000.0, 1e-3)
        val sAc = dAc / max(dtAc / 1000.0, 1e-3)

        val reconnect = dAc <= cfg.reconnectMaxM
        val legBigEnough = max(d1, d2) >= cfg.minSpikeLegM
        val triangleRatio = (d1 + d2) / max(dAc, 1.0)
        val lineDev = pointToSegmentDistanceMeters(a, b, c)
        val angle = turnAngleDeg(a, b, c)

        val strongReturnSpike = reconnect &&
            legBigEnough &&
            triangleRatio >= cfg.triangleRatioThreshold &&
            angle >= cfg.minTurnAngleDeg &&
            (s1 >= cfg.hardMaxSpeedMps * 0.7 || s2 >= cfg.hardMaxSpeedMps * 0.7)

        val symmetricHighSpeedSpike = reconnect &&
            s1 >= cfg.hardMaxSpeedMps * 1.2 &&
            s2 >= cfg.hardMaxSpeedMps * 1.2 &&
            sAc < cfg.hardMaxSpeedMps * 0.8

        val lineDeviationSpike = reconnect &&
            lineDev >= cfg.maxLineDeviationM &&
            triangleRatio >= cfg.triangleRatioThreshold * 0.8 &&
            (s1 >= cfg.hardMaxSpeedMps || s2 >= cfg.hardMaxSpeedMps)

        val microIntervalSpike = min(dt1, dt2) < cfg.minTimeGapMs &&
            lineDev >= cfg.microSpikeLineDevM &&
            dAc <= cfg.reconnectMaxM * 1.5 &&
            max(d1, d2) >= cfg.minSpikeLegM * 0.35 &&
            triangleRatio >= 1.4

        return strongReturnSpike || symmetricHighSpeedSpike || lineDeviationSpike || microIntervalSpike
    }

    private fun applyLocalSmoothing(a: GpsPointSample, b: GpsPointSample, c: GpsPointSample): GpsPointSample {
        if (cfg.smoothWindow < 3) return a
        val lat = (a.latitude + b.latitude + c.latitude) / 3.0
        val lon = (a.longitude + b.longitude + c.longitude) / 3.0
        val shifted = haversineMeters(a.latitude, a.longitude, lat, lon)
        if (shifted > cfg.smoothShiftCapM) return a
        return a.copy(latitude = lat, longitude = lon)
    }

    /**
     * Suppress tiny local GPS drift while the user is effectively static.
     * A new point is committed only when it moves beyond a small radius from the last committed point.
     */
    private fun commitIfMoved(candidate: GpsPointSample, output: MutableList<GpsPointSample>) {
        val anchor = lastCommittedPoint
        if (anchor != null && haversineMeters(anchor, candidate) < cfg.stationaryHoldRadiusM) {
            rejectedPoints += 1
            return
        }
        lastCommittedPoint = candidate
        acceptedPoints += 1
        output += candidate
    }

    private fun isValidRange(p: GpsPointSample): Boolean {
        if (p.capturedAtEpochMs <= 0L) return false
        if (p.latitude < -90.0 || p.latitude > 90.0) return false
        if (p.longitude < -180.0 || p.longitude > 180.0) return false
        return true
    }

    private fun pointToSegmentDistanceMeters(a: GpsPointSample, p: GpsPointSample, b: GpsPointSample): Double {
        val (ax, ay) = toLocalXYMeters(a.latitude, a.longitude, p.latitude, p.longitude)
        val (bx, by) = toLocalXYMeters(b.latitude, b.longitude, p.latitude, p.longitude)
        val abx = bx - ax
        val aby = by - ay
        val ab2 = abx * abx + aby * aby
        if (ab2 == 0.0) {
            val dx = -ax
            val dy = -ay
            return sqrt(dx * dx + dy * dy)
        }
        val t = min(1.0, max(0.0, ((-ax) * abx + (-ay) * aby) / ab2))
        val projX = ax + t * abx
        val projY = ay + t * aby
        return sqrt(projX.pow(2) + projY.pow(2))
    }

    private fun turnAngleDeg(prev: GpsPointSample, p: GpsPointSample, next: GpsPointSample): Double {
        val (v1x, v1y) = toLocalXYMeters(prev.latitude, prev.longitude, p.latitude, p.longitude)
        val (v2x, v2y) = toLocalXYMeters(next.latitude, next.longitude, p.latitude, p.longitude)
        val n1 = sqrt(v1x * v1x + v1y * v1y)
        val n2 = sqrt(v2x * v2x + v2y * v2y)
        if (n1 == 0.0 || n2 == 0.0) return 0.0
        val dot = (v1x * v2x + v1y * v2y) / (n1 * n2)
        return Math.toDegrees(acos(max(-1.0, min(1.0, dot))))
    }

    private fun toLocalXYMeters(lat: Double, lon: Double, refLat: Double, refLon: Double): Pair<Double, Double> {
        val earthRadius = 6371000.0
        val x = Math.toRadians(lon - refLon) * earthRadius * cos(Math.toRadians(refLat))
        val y = Math.toRadians(lat - refLat) * earthRadius
        return x to y
    }

    private fun haversineMeters(a: GpsPointSample, b: GpsPointSample): Double {
        return haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude)
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dPhi = Math.toRadians(lat2 - lat1)
        val dLambda = Math.toRadians(lon2 - lon1)
        val h = sin(dPhi / 2).pow(2) + cos(phi1) * cos(phi2) * sin(dLambda / 2).pow(2)
        return 2.0 * 6371000.0 * atan2(sqrt(h), sqrt(1.0 - h))
    }
}
