package com.quiete.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import androidx.annotation.StringRes
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tanh

enum class NoiseType(@StringRes val title: Int, @StringRes val short: Int, @StringRes val description: Int) {
    BROWN(R.string.noise_brown_title, R.string.noise_brown_short, R.string.noise_brown_desc),
    DEEP_BROWN(R.string.noise_deep_title, R.string.noise_deep_short, R.string.noise_deep_desc),
    WAVES(R.string.noise_waves_title, R.string.noise_waves_short, R.string.noise_waves_desc),
    PINK(R.string.noise_pink_title, R.string.noise_pink_short, R.string.noise_pink_desc),
    WHITE(R.string.noise_white_title, R.string.noise_white_short, R.string.noise_white_desc),
}

/**
 * Posizione nel letto: sul fianco l'auricolare schiacciato suona più forte,
 * quindi quel canale viene abbassato. [cueLeft]/[cueRight] dicono dove suona il "tic" di conferma.
 */
enum class SleepPosition(@StringRes val label: Int, val cueLeft: Float, val cueRight: Float) {
    LEFT(R.string.position_left, 1f, 0f),
    BACK(R.string.position_back, 0.7f, 0.7f),
    RIGHT(R.string.position_right, 0f, 1f);

    /** Ordine del ciclo con i tasti volume: schiena → sinistro → destro → schiena. */
    fun next(): SleepPosition = when (this) {
        BACK -> LEFT
        LEFT -> RIGHT
        RIGHT -> BACK
    }
}

/**
 * Genera il rumore in tempo reale (nessun file audio, nessun loop percepibile)
 * e lo scrive su un AudioTrack stereo in virgola mobile.
 */
class NoiseEngine {

    @Volatile var type: NoiseType = NoiseType.BROWN
    /** Volume scelto dall'utente, 0..1 (curva percettiva applicata internamente). */
    @Volatile var volume: Float = 0.6f
    /** 0 = suono naturale, 1 = molto caldo/ovattato (filtro passa-basso). */
    @Volatile var warmth: Float = 0.2f
    /** Abbassamento temporaneo (es. durante una telefonata), 0..1. */
    @Volatile var duck: Float = 1f
    /** Guadagno di ciascun canale (bilanciamento), raggiunto con una transizione morbida. */
    @Volatile var leftGain: Float = 1f
    @Volatile var rightGain: Float = 1f

    @Volatile private var fadeGain = 0f
    @Volatile private var fadeTarget = 0f
    @Volatile private var fadeStep = 1f
    @Volatile private var running = false

    private var thread: Thread? = null
    private var smoothedVol = 0f
    private var smoothedL = 1f
    private var smoothedR = 1f

    // "Tic" di conferma: richiesto da qualsiasi thread, suonato dal thread audio.
    @Volatile private var cueRequest = 0
    @Volatile private var cueL = 0f
    @Volatile private var cueR = 0f
    private var cueSeen = 0
    private var cueSample = CUE_SAMPLES

    private val left = Channel(0x1234567)
    private val right = Channel(0x7654321)
    private var wavePhase = 0.0
    private var wavePhase2 = 0.0

    val isRunning: Boolean get() = running

    /** Suona un breve tono morbido, nell'orecchio sinistro, destro o in entrambi. */
    fun cue(left: Float, right: Float) {
        cueL = left
        cueR = right
        cueRequest++
    }

    fun start(fadeInSeconds: Float) {
        if (running) {
            fadeTo(1f, fadeInSeconds)
            return
        }
        running = true
        fadeGain = 0f
        smoothedL = leftGain
        smoothedR = rightGain
        cueSeen = cueRequest
        cueSample = CUE_SAMPLES
        fadeTo(1f, fadeInSeconds)
        thread = Thread({ loop() }, "quiete-noise").apply { start() }
    }

    /** Porta il guadagno di dissolvenza a [target] in [seconds] secondi, in modo lineare. */
    fun fadeTo(target: Float, seconds: Float) {
        val samples = max(1f, seconds * SAMPLE_RATE)
        fadeStep = max(abs(target - fadeGain) / samples, 1e-7f)
        fadeTarget = target
    }

    fun stop() {
        running = false
        thread?.join(800)
        thread = null
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(max(minBuf, FRAMES * 2 * 4) * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        val buffer = FloatArray(FRAMES * 2)
        try {
            track.play()
            while (running) {
                render(buffer)
                var offset = 0
                while (offset < buffer.size && running) {
                    val written = track.write(buffer, offset, buffer.size - offset, AudioTrack.WRITE_BLOCKING)
                    if (written < 0) { running = false; break }
                    offset += written
                }
            }
        } catch (_: Exception) {
            running = false
        } finally {
            try { track.pause(); track.flush() } catch (_: Exception) {}
            track.release()
        }
    }

    private fun render(out: FloatArray) {
        val t = type
        val targetVol = volume * volume * duck
        // Frequenza di taglio: da ~18 kHz (neutro) a ~250 Hz (molto caldo), scala logaritmica.
        val w = warmth.coerceIn(0f, 1f)
        val cutoff = 18000.0 * exp(ln(250.0 / 18000.0) * w)
        val alpha = (1.0 - exp(-2.0 * PI * cutoff / SAMPLE_RATE)).toFloat()
        val makeUp = 1f + 0.9f * w // compensa la perdita di volume del filtro

        var g = fadeGain
        val tgt = fadeTarget
        val step = fadeStep
        var v = smoothedVol
        val tL = leftGain
        val tR = rightGain
        var sL = smoothedL
        var sR = smoothedR

        val req = cueRequest
        if (req != cueSeen) { cueSeen = req; cueSample = 0 }
        val cueAmp = 0.10f + 0.22f * volume
        val cL = cueL
        val cR = cueR

        for (i in 0 until FRAMES) {
            if (g < tgt) g = min(tgt, g + step) else if (g > tgt) g = max(tgt, g - step)
            v += (targetVol - v) * 0.0004f
            sL += (tL - sL) * BALANCE_SMOOTH
            sR += (tR - sR) * BALANCE_SMOOTH

            var mod = 1f
            if (t == NoiseType.WAVES) {
                wavePhase += WAVE_INC
                wavePhase2 += WAVE_INC2
                if (wavePhase > 2 * PI) wavePhase -= 2 * PI
                if (wavePhase2 > 2 * PI) wavePhase2 -= 2 * PI
                val s = 0.5 + 0.5 * sin(wavePhase) * (0.75 + 0.25 * sin(wavePhase2))
                mod = (0.3 + 0.7 * s * s).toFloat() * 1.25f
            }

            val gain = g * v * mod * makeUp
            var cue = 0f
            if (cueSample < CUE_SAMPLES) {
                // Due note brevi e morbide (re → la), con inviluppo a campana.
                val p = cueSample.toDouble() / CUE_SAMPLES
                val freq = if (p < 0.5) 587.33 else 880.0
                val local = (p % 0.5) * 2
                val env = sin(PI * local).let { it * it }
                cue = (sin(2 * PI * freq * cueSample / SAMPLE_RATE) * env).toFloat() * cueAmp
                cueSample++
            }
            out[2 * i] = softClip(left.next(t, alpha) * gain * sL + cue * cL)
            out[2 * i + 1] = softClip(right.next(t, alpha) * gain * sR + cue * cR)
        }
        fadeGain = g
        smoothedVol = v
        smoothedL = sL
        smoothedR = sR
    }

    private fun softClip(x: Float): Float {
        val a = abs(x)
        if (a < 0.8f) return x
        val y = 0.8f + 0.2f * tanh((a - 0.8f) / 0.2f)
        return if (x < 0) -y else y
    }

    /** Stato indipendente per ciascun canale: così il suono è ampio e naturale. */
    private class Channel(seed: Int) {
        private var s = seed
        private var brown = 0f
        private var deep = 0f
        private var warm = 0f
        private var b0 = 0f; private var b1 = 0f; private var b2 = 0f
        private var b3 = 0f; private var b4 = 0f; private var b5 = 0f; private var b6 = 0f

        private fun white(): Float {
            s = s xor (s shl 13)
            s = s xor (s ushr 17)
            s = s xor (s shl 5)
            return s.toFloat() / Int.MAX_VALUE
        }

        fun next(type: NoiseType, alpha: Float): Float {
            val w = white()
            val raw = when (type) {
                NoiseType.BROWN, NoiseType.WAVES -> {
                    brown = (brown + 0.02f * w) / 1.02f
                    brown * 3.5f
                }
                NoiseType.DEEP_BROWN -> {
                    brown = (brown + 0.02f * w) / 1.02f
                    deep += 0.04f * (brown - deep)
                    deep * 4.5f
                }
                NoiseType.PINK -> {
                    // Filtro di Paul Kellet
                    b0 = 0.99886f * b0 + w * 0.0555179f
                    b1 = 0.99332f * b1 + w * 0.0750759f
                    b2 = 0.96900f * b2 + w * 0.1538520f
                    b3 = 0.86650f * b3 + w * 0.3104856f
                    b4 = 0.55000f * b4 + w * 0.5329522f
                    b5 = -0.7616f * b5 - w * 0.0168980f
                    val p = b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * 0.5362f
                    b6 = w * 0.115926f
                    p * 0.11f
                }
                NoiseType.WHITE -> w * 0.25f
            }
            warm += alpha * (raw - warm)
            return warm
        }
    }

    companion object {
        const val SAMPLE_RATE = 44100
        private const val FRAMES = 2048
        private const val BALANCE_SMOOTH = 0.00008f        // ~0,3 s di costante di tempo
        private const val CUE_SAMPLES = SAMPLE_RATE * 24 / 100 // 0,24 s
        private const val WAVE_INC = 2 * PI * 0.09 / SAMPLE_RATE   // ~11 s per onda
        private const val WAVE_INC2 = 2 * PI * 0.031 / SAMPLE_RATE // irregolarità lenta
    }
}
