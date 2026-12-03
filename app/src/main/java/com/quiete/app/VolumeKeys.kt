package com.quiete.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlin.math.sign

/**
 * Riconosce la pressione simultanea di vol+ e vol−, anche a schermo spento.
 *
 * Android non passa i tasti volume alle app a schermo spento, ma le avvisa quando il
 * volume di sistema cambia. Premendo i due tasti insieme il sistema fa "+1" e "−1"
 * a pochi millisecondi di distanza: quella coppia ravvicinata cambia la posizione.
 * Le pressioni singole restano al sistema e regolano il volume come sempre.
 *
 * Limite: se il volume è al massimo il "+1" non avviene, quindi la coppia non si vede.
 */
class VolumeKeys(private val context: Context) {

    private val audio = context.getSystemService(AudioManager::class.java)
    private var lastVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    private var lastDir = 0
    private var lastAt = 0L
    private var ignoreUntil = 0L

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(EXTRA_STREAM_TYPE, -1) != AudioManager.STREAM_MUSIC) return
            // Il valore si rilegge dal sistema: lo stesso cambio può arrivare più volte.
            val v = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (v == lastVolume) return
            val dir = (v - lastVolume).sign
            lastVolume = v
            onChange(dir)
        }
    }

    init {
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(ACTION_VOLUME_CHANGED),
            // Azione protetta: può inviarla solo il sistema.
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    private fun onChange(dir: Int) {
        val now = SystemClock.uptimeMillis()

        // Dopo una doppia pressione ignora le ripetizioni finché i tasti restano premuti.
        if (now < ignoreUntil) {
            ignoreUntil = now + COMBO_COOLDOWN_MS
            return
        }

        if (lastDir == -dir && now - lastAt <= COMBO_WINDOW_MS) {
            lastDir = 0
            ignoreUntil = now + COMBO_COOLDOWN_MS
            SleepPlayer.cyclePosition()
            return
        }
        lastDir = dir
        lastAt = now
    }

    fun release() {
        runCatching { context.unregisterReceiver(receiver) }
    }

    private companion object {
        const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        const val EXTRA_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        const val COMBO_WINDOW_MS = 250L
        const val COMBO_COOLDOWN_MS = 450L
    }
}
