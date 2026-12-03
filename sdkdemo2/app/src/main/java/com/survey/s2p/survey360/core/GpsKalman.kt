package com.survey.s2p.survey360.core

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow

/**
 * 2D constant-velocity Kalman filter in local East-North meters with chi-squared innovation gating.
 *
 * Each fix's reported accuracy sets its measurement noise variance (r = max(accuracy, 3.0)^2).
 * Outliers that deviate beyond the chi-squared gate (9.21 for 99% confidence, 2 DOF) are rejected.
 * If 5 consecutive points deviate, it re-locks automatically.
 *
 * @param sigmaA Process acceleration standard deviation (m/s²). Default 1.0 for walking.
 * @param gate Chi-squared innovation gate threshold. Default 9.21 (99% confidence for 2 DOF).
 */
class GpsKalman(
    private val sigmaA: Double = 1.0,
    private val gate: Double = 9.21
) {
    private class Axis(val q: Double) {
        var p = 0.0
        var v = 0.0
        var a = 1e6
        var b = 0.0
        var d = 1e4   // Covariance: P00, P01, P11

        fun init(z: Double, r: Double) {
            p = z
            v = 0.0
            a = r
            b = 0.0
            d = 25.0
        }

        fun predict(dt: Double) {
            p += v * dt
            a += 2.0 * dt * b + dt * dt * d + q * dt.pow(4) / 4.0
            b += dt * d + q * dt.pow(3) / 2.0
            d += q * dt * dt
        }

        fun nis(z: Double, r: Double): Double {
            val y = z - p
            return (y * y) / (a + r)
        }

        fun update(z: Double, r: Double) {
            val s = a + r
            val y = z - p
            val k0 = a / s
            val k1 = b / s
            p += k0 * y
            v += k1 * y
            val a0 = a
            val b0 = b
            a = (1.0 - k0) * a0
            b = (1.0 - k0) * b0
            d -= k1 * b0
        }
    }

    private val e = Axis(sigmaA * sigmaA)
    private val n = Axis(sigmaA * sigmaA)
    private var lat0 = 0.0
    private var lon0 = 0.0
    private var lastT = -1L
    private var rejects = 0

    fun reset() {
        lastT = -1L
        lat0 = 0.0
        lon0 = 0.0
        rejects = 0
    }

    /**
     * Process a GPS fix. Returns filtered (lat, lon), or null if the fix was rejected by the innovation gate.
     */
    fun process(lat: Double, lon: Double, accM: Float, tMs: Long): Pair<Double, Double>? {
        val r = max(accM.toDouble(), 3.0).pow(2)
        if (lastT < 0) {
            lat0 = lat
            lon0 = lon
            lastT = tMs
            e.init(0.0, r)
            n.init(0.0, r)
            return lat to lon
        }

        val cosLat0 = cos(Math.toRadians(lat0)).coerceAtLeast(1e-6)
        val ze = (lon - lon0) * 111320.0 * cosLat0
        val zn = (lat - lat0) * 111320.0
        val dt = ((tMs - lastT) / 1000.0).coerceIn(0.05, 30.0)

        e.predict(dt)
        n.predict(dt)
        lastT = tMs

        if (e.nis(ze, r) + n.nis(zn, r) > gate && ++rejects < 5) {
            return null
        }

        if (rejects >= 5) {
            e.init(ze, r)
            n.init(zn, r)
        } else {
            e.update(ze, r)
            n.update(zn, r)
        }
        rejects = 0

        val filteredLat = lat0 + n.p / 111320.0
        val filteredLon = lon0 + e.p / (111320.0 * cosLat0)
        return filteredLat to filteredLon
    }
}
