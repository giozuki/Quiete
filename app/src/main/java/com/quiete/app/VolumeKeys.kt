package com.quiete.app

import android.content.Context
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.roundToInt

/**
 * Fa arrivare a Quiete i tasti volume del telefono, anche a schermo spento.
 *
 * La sessione dichiara un volume "remoto" (come fanno le app di casting): così Android
 * passa le pressioni all'app invece di cambiare il volume di sistema.
 * - Su o giù da soli: cambiano il volume di Quiete.
 * - Entrambi insieme: arrivano come un "su" e un "giù" a pochi millisecondi
 *   l'uno dall'altro, e cambiano la posizione (bilanciamento).
 *
 * Va creata e usata sul thread principale.
 */
class VolumeKeys(context: Context, private val prefs: Prefs) {

    private val handler = Handler(Looper.getMainLooper())
    private val session = MediaSession(context, "Quiete")

    private var pendingDir = 0
    private var pendingAt = 0L
    private var ignoreUntil = 0L
    private val applyPending = Runnable {
        val d = pendingDir
        pendingDir = 0
        if (d != 0) stepVolume(d)
    }

    private val provider = object : VolumeProvider(
        VolumeProvider.VOLUME_CONTROL_ABSOLUTE, STEPS, toSteps(SleepPlayer.state.value.volume)
    ) {
        override fun onAdjustVolume(direction: Int) = onKey(direction)

        override fun onSetVolumeTo(volume: Int) {
            setVolume(volume.coerceIn(0, STEPS) / STEPS.toFloat())
        }
    }

    init {
        session.setPlaybackToRemote(provider)
        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build()
        )
        session.isActive = true
    }

    private fun onKey(direction: Int) {
        if (direction == 0) return
        val now = SystemClock.uptimeMillis()

        // Dopo una doppia pressione ignora tutto finché i tasti non vengono lasciati:
        // tenendoli premuti arrivano ripetizioni che altrimenti cambierebbero di nuovo posizione.
        if (now < ignoreUntil) {
            ignoreUntil = now + COMBO_COOLDOWN_MS
            return
        }

        if (pendingDir == -direction && now - pendingAt <= COMBO_WINDOW_MS) {
            handler.removeCallbacks(applyPending)
            pendingDir = 0
            ignoreUntil = now + COMBO_COOLDOWN_MS
            SleepPlayer.cyclePosition()
            return
        }

        // Pressione singola: aspetta un attimo per capire se arriva anche l'altro tasto.
        if (pendingDir != 0) {
            handler.removeCallbacks(applyPending)
            stepVolume(pendingDir)
        }
        pendingDir = direction
        pendingAt = now
        handler.postDelayed(applyPending, COMBO_WINDOW_MS)
    }

    private fun stepVolume(direction: Int) {
        setVolume((toSteps(SleepPlayer.state.value.volume) + direction).coerceIn(0, STEPS) / STEPS.toFloat())
    }

    private fun setVolume(v: Float) {
        SleepPlayer.setVolume(v)
        provider.currentVolume = toSteps(v)
        prefs.save(prefs.load().copy(volume = v))
    }

    /** Allinea il volume mostrato dal sistema a quello scelto nell'app. */
    fun sync(volume: Float) {
        val steps = toSteps(volume)
        if (provider.currentVolume != steps) provider.currentVolume = steps
    }

    fun release() {
        handler.removeCallbacks(applyPending)
        session.isActive = false
        session.release()
    }

    private companion object {
        const val STEPS = 20
        const val COMBO_WINDOW_MS = 160L
        const val COMBO_COOLDOWN_MS = 450L

        fun toSteps(v: Float): Int = (v * STEPS).roundToInt().coerceIn(0, STEPS)
    }
}
