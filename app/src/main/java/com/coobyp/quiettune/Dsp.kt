package com.coobyp.quiettune

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.*

/** One RBJ biquad section (direct form I). */
class Biquad {
    private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0; private var a1 = 0.0; private var a2 = 0.0
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0

    fun notch(f: Double, bwOct: Double, sr: Int) {
        val w = 2 * PI * f / sr
        val al = sin(w) * sinh(ln(2.0) / 2 * bwOct * w / sin(w))
        val a0 = 1 + al
        b0 = 1 / a0; b1 = -2 * cos(w) / a0; b2 = 1 / a0; a1 = -2 * cos(w) / a0; a2 = (1 - al) / a0
    }

    fun bandpass(f: Double, q: Double, sr: Int) {
        val w = 2 * PI * f / sr
        val al = sin(w) / (2 * q)
        val a0 = 1 + al
        b0 = al / a0; b1 = 0.0; b2 = -al / a0; a1 = -2 * cos(w) / a0; a2 = (1 - al) / a0
    }

    fun p(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }
}

/**
 * Band-stop that removes a band centered on f0, widthOct octaves wide in total.
 * 6 notches spread across the band, run twice: about -30 dB across the whole band,
 * gentle shoulders, music outside the band untouched.
 */
class BandStop(f0: Double, widthOct: Double, sr: Int) {
    private val secs: List<Biquad>
    init {
        val span = 0.4 * widthOct          // notch centers cover the band (0.2 oct each side for a half octave)
        val bw = 0.3 * widthOct            // each notch's own width
        val n = 6
        val list = ArrayList<Biquad>()
        repeat(2) {
            for (i in 0 until n) {
                val off = -span / 2 + span * i / (n - 1)
                val f = (f0 * 2.0.pow(off)).coerceAtMost(sr * 0.45)
                list.add(Biquad().apply { notch(f, bw, sr) })
            }
        }
        secs = list
    }
    fun p(x: Double): Double { var y = x; for (s in secs) y = s.p(y); return y }
}

/** Live tone / band-of-static generator for matching. */
class Synth {
    @Volatile var freq = 5120.0
    @Volatile var noise = true
    @Volatile var q = 3.0
    @Volatile var pan = 0f
    @Volatile var vol = 0f
    @Volatile private var running = false
    @Volatile private var stopping = false
    private var thread: Thread? = null

    val isPlaying get() = running && !stopping

    fun start() {
        if (running && !stopping) return
        thread?.join(400)
        running = true; stopping = false
        thread = Thread { loop() }.apply { priority = Thread.MAX_PRIORITY; start() }
    }

    fun stop() { stopping = true }

    private fun loop() {
        val sr = 48000
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(sr).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(max(minBuf, 8192))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        track.play()
        val n = 256
        val buf = FloatArray(n * 2)
        val rnd = java.util.Random()
        val bp1 = Biquad(); val bp2 = Biquad()
        var phase = 0.0; var g = 0.0; var gl = 1.0; var gr = 1.0; var fs = freq
        var lastF = -1.0; var lastQ = -1.0
        while (true) {
            val target = if (stopping) 0.0 else { val v = vol.toDouble(); v * v * 0.3 }
            if (stopping && g < 1e-4) break
            val pn = pan.toDouble()
            val tl = if (pn > 0) 1 - pn else 1.0
            val tr = if (pn < 0) 1 + pn else 1.0
            val qq = q
            val isNoise = noise
            val norm = sqrt(qq) * 0.9
            for (i in 0 until n) {
                g += (target - g) * 0.003
                gl += (tl - gl) * 0.003; gr += (tr - gr) * 0.003
                fs += (freq - fs) * 0.004
                val s: Double
                if (isNoise) {
                    if (i % 32 == 0 && (abs(fs - lastF) > 0.05 || qq != lastQ)) {
                        bp1.bandpass(fs, qq, sr); bp2.bandpass(fs, qq, sr); lastF = fs; lastQ = qq
                    }
                    s = (bp2.p(bp1.p(rnd.nextGaussian() * 0.35)) * norm).coerceIn(-1.0, 1.0)
                } else {
                    s = sin(phase) * 0.8
                    phase += 2 * PI * fs / sr
                    if (phase > 2 * PI) phase -= 2 * PI
                }
                buf[2 * i] = (s * g * gl).toFloat()
                buf[2 * i + 1] = (s * g * gr).toFloat()
            }
            track.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
        }
        try { track.stop() } catch (_: Exception) {}
        track.release()
        running = false; stopping = false
    }
}
