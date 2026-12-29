package com.quiete.app

import kotlin.math.abs
import kotlin.math.exp

/** Direzione in cui il suono è centrato, in gradi (0 = nord, 90 = est), e verso dei fianchi. */
data class CompassConfig(val center: Float, val swapSides: Boolean)

/** Differenza con segno tra due direzioni, in -180..180 (positiva = senso orario). */
fun headingDelta(from: Float, to: Float): Float {
    val d = (to - from).mod(360f)
    return if (d > 180f) d - 360f else d
}

/**
 * Trasforma la direzione del telefono in un bilanciamento graduale: 0 entro
 * [CENTER_ANGLE] gradi dal centro (così è facile ritrovarlo), poi sempre più di lato fino a
 * -1 (fianco sinistro) o 1 (fianco destro) a [SIDE_ANGLE] gradi e oltre.
 *
 * Le letture sono mediate e gli spostamenti minimi ignorati, così il bilanciamento
 * resta fermo se il telefono è fermo, anche con una bussola un po' ballerina.
 */
class CompassBalance(private val config: CompassConfig) {
    private var smoothed: Float? = null
    private var smoothedAt = 0L
    private var applied: Float? = null

    /** Restituisce il nuovo bilanciamento quando cambia, altrimenti null. [heading] null = lettura inaffidabile. */
    fun update(heading: Float?, nowMs: Long): Float? {
        if (heading == null) {
            smoothed = null
            return null
        }
        val last = smoothed
        val value = if (last == null) heading else {
            val weight = 1f - exp(-(nowMs - smoothedAt) / SMOOTH_MS)
            (last + headingDelta(last, heading) * weight).mod(360f)
        }
        smoothed = value
        smoothedAt = nowMs

        val delta = headingDelta(config.center, value)
        // Dalla parte opposta al centro non si può dire quale fianco sia: resta l'ultimo valore.
        if (abs(delta) > MAX_ANGLE) return null
        // Gradi oltre la zona centrale, al massimo SIDE_ANGLE - CENTER_ANGLE.
        val beyond = (abs(delta) - CENTER_ANGLE).coerceIn(0f, SIDE_ANGLE - CENTER_ANGLE)
        val angle = if (delta < 0) -beyond else beyond
        val previous = applied
        if (previous != null) {
            // Il ritorno al centro vale sempre, così lì è esattamente 0.
            val backToCenter = beyond == 0f && previous != 0f
            if (!backToCenter && abs(angle - previous) < MIN_STEP) return null
        }
        applied = angle
        return angle / (SIDE_ANGLE - CENTER_ANGLE) * if (config.swapSides) -1f else 1f
    }

    companion object {
        /** Distanza dal centro a cui la correzione è completa. */
        const val SIDE_ANGLE = 45f
        /** Metà ampiezza della zona centrale. */
        private const val CENTER_ANGLE = 10f
        private const val MAX_ANGLE = 135f
        private const val MIN_STEP = 3f
        private const val SMOOTH_MS = 700f
    }
}
