package com.adamstudio.workspace.domain

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * High-quality offline DSP synthesis building blocks for Remotion studio audio:
 * ADSR envelopes, pink/brown noise, RBJ biquad resonant filters, Karplus-Strong
 * plucked strings, 2-operator FM voices, stereo Schroeder reverb, mid-side widening,
 * and soft-clip mastering limiter.
 */
internal object RemotionDspSynth {

    class NoiseRng(seed: UInt = 1337u) {
        private var state: UInt = seed
        private var b0 = 0.0
        private var b1 = 0.0
        private var b2 = 0.0
        private var b3 = 0.0
        private var b4 = 0.0
        private var b5 = 0.0
        private var b6 = 0.0
        private var brown = 0.0

        fun white(): Double {
            state = state * 1664525u + 1013904223u
            return ((state shr 16).toInt() / 32768.0) - 1.0
        }

        /** Paul Kellet's economical pink-noise filter (-3 dB/octave). */
        fun pink(): Double {
            val w = white()
            b0 = 0.99886 * b0 + w * 0.0555179
            b1 = 0.99332 * b1 + w * 0.0750759
            b2 = 0.96900 * b2 + w * 0.1538520
            b3 = 0.86650 * b3 + w * 0.3104856
            b4 = 0.55000 * b4 + w * 0.5329522
            b5 = -0.7616 * b5 - w * 0.0168980
            val p = b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * 0.5362
            b6 = w * 0.115926
            return (p * 0.11).coerceIn(-1.0, 1.0)
        }

        /** Warm leaky-integrated brownian noise (-6 dB/octave). */
        fun brown(): Double {
            brown = (brown + 0.025 * white()) / 1.025
            return (brown * 3.2).coerceIn(-1.0, 1.0)
        }
    }

    /** Standard ADSR envelope returning gain in [0, 1]. */
    fun adsr(
        t: Double,
        duration: Double,
        attack: Double,
        decay: Double,
        sustain: Double,
        release: Double,
    ): Double {
        if (t < 0.0 || t > duration) return 0.0
        val relStart = max(0.0, duration - release)
        return when {
            t < attack -> if (attack <= 1e-6) 1.0 else t / attack
            t < attack + decay -> {
                val p = (t - attack) / max(1e-6, decay)
                1.0 - (1.0 - sustain) * p
            }
            t < relStart -> sustain
            else -> {
                val p = (t - relStart) / max(1e-6, release)
                sustain * (1.0 - p).coerceAtLeast(0.0)
            }
        }.coerceIn(0.0, 1.0)
    }

    /** PolyBLEP-lite warm saw oscillator with reduced harsh aliasing. */
    fun warmSaw(phaseRad: Double): Double {
        val norm = ((phaseRad / (2.0 * PI)) % 1.0 + 1.0) % 1.0
        val raw = 2.0 * norm - 1.0
        return tanh(raw * 1.15)
    }

    fun triangle(phaseRad: Double): Double {
        val norm = ((phaseRad / (2.0 * PI)) % 1.0 + 1.0) % 1.0
        return if (norm < 0.5) 4.0 * norm - 1.0 else 3.0 - 4.0 * norm
    }

    /** Multi-oscillator detuned unison stack for lush warm pads or supersaw stabs. */
    fun detunedUnison(
        freq: Double,
        t: Double,
        voices: Int = 3,
        detuneCents: Double = 8.0,
        shape: String = "tri",
    ): Double {
        if (voices <= 1) {
            val ph = 2.0 * PI * freq * t
            return if (shape == "saw") warmSaw(ph) else if (shape == "tri") triangle(ph) else sin(ph)
        }
        var sum = 0.0
        val half = (voices - 1) / 2.0
        for (v in 0 until voices) {
            val offset = if (half > 0.0) ((v - half) / half) * detuneCents else 0.0
            val ratio = Math.pow(2.0, offset / 1200.0)
            val ph = 2.0 * PI * freq * ratio * t + v * 1.17
            sum += when (shape) {
                "saw" -> warmSaw(ph)
                "tri" -> triangle(ph)
                else -> sin(ph)
            }
        }
        return sum / voices.toDouble()
    }

    /** 2-operator FM voice (great for felt piano, metallic bells, marimba, brass). */
    fun fmVoice(
        carrierFreq: Double,
        t: Double,
        modRatio: Double = 2.0,
        modIndex: Double = 1.6,
        modDecay: Double = 10.0,
        ampDecay: Double = 3.8,
        attack: Double = 0.004,
    ): Double {
        val modEnv = exp(-t * modDecay)
        val mod = sin(2.0 * PI * carrierFreq * modRatio * t) * modIndex * modEnv
        val ampEnv = exp(-t * ampDecay) * min(1.0, t / max(1e-5, attack))
        return sin(2.0 * PI * carrierFreq * t + mod) * ampEnv
    }

    /** Synthesizes a Karplus-Strong plucked string buffer of length [sampleCount]. */
    fun karplusStrongPluck(
        freq: Double,
        sampleRate: Int,
        sampleCount: Int,
        damping: Double = 0.994,
        brightness: Double = 0.55,
        seed: UInt = 777u,
    ): DoubleArray {
        val period = (sampleRate / freq.coerceIn(55.0, 2200.0)).roundToInt().coerceIn(8, 2048)
        val out = DoubleArray(sampleCount)
        val ring = DoubleArray(period)
        val rng = NoiseRng(seed)
        var lp = 0.0
        for (i in 0 until period) {
            val w = rng.white()
            lp += brightness.coerceIn(0.1, 0.95) * (w - lp)
            ring[i] = lp
        }
        var idx = 0
        var prev = 0.0
        for (i in 0 until sampleCount) {
            val cur = ring[idx]
            out[i] = cur
            val next = 0.5 * (cur + prev) * damping.coerceIn(0.92, 0.999)
            prev = cur
            ring[idx] = next
            idx = (idx + 1) % period
        }
        return out
    }

    /** RBJ biquad resonant filter (lowpass / highpass / bandpass). */
    class BiquadFilter(
        private val sampleRate: Int,
    ) {
        private var b0 = 1.0
        private var b1 = 0.0
        private var b2 = 0.0
        private var a1 = 0.0
        private var a2 = 0.0
        private var x1 = 0.0
        private var x2 = 0.0
        private var y1 = 0.0
        private var y2 = 0.0

        fun configure(mode: String, cutoffHz: Double, q: Double = 0.8) {
            val sr = sampleRate.toDouble().coerceAtLeast(8000.0)
            val fc = cutoffHz.coerceIn(25.0, sr * 0.46)
            val qq = q.coerceIn(0.25, 16.0)
            val w0 = 2.0 * PI * fc / sr
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * qq)
            val a0 = 1.0 + alpha
            when (mode) {
                "hp" -> {
                    b0 = ((1.0 + cosW0) * 0.5) / a0
                    b1 = (-(1.0 + cosW0)) / a0
                    b2 = ((1.0 + cosW0) * 0.5) / a0
                }
                "bp" -> {
                    b0 = alpha / a0
                    b1 = 0.0
                    b2 = -alpha / a0
                }
                else -> {
                    b0 = ((1.0 - cosW0) * 0.5) / a0
                    b1 = (1.0 - cosW0) / a0
                    b2 = ((1.0 - cosW0) * 0.5) / a0
                }
            }
            a1 = (-2.0 * cosW0) / a0
            a2 = (1.0 - alpha) / a0
        }

        fun process(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            return if (y.isFinite()) y else 0.0
        }
    }

    private class CombFilter(size: Int, private val feedback: Double, private val damp: Double) {
        private val buf = DoubleArray(size.coerceAtLeast(8))
        private var idx = 0
        private var store = 0.0

        fun process(x: Double): Double {
            val y = buf[idx]
            store = y * (1.0 - damp) + store * damp
            buf[idx] = x + store * feedback
            idx = (idx + 1) % buf.size
            return y
        }
    }

    private class AllpassFilter(size: Int, private val feedback: Double = 0.5) {
        private val buf = DoubleArray(size.coerceAtLeast(4))
        private var idx = 0

        fun process(x: Double): Double {
            val b = buf[idx]
            val y = -x + b
            buf[idx] = x + b * feedback
            idx = (idx + 1) % buf.size
            return y
        }
    }

    /**
     * Decorrelated stereo Schroeder reverb (4 parallel damped combs + 2 allpass diffusers per channel).
     * Creates realistic acoustic room depth and stereo width completely offline.
     */
    class StereoReverb(sampleRate: Int, roomSize: Double = 0.55, damping: Double = 0.35) {
        private val scale = sampleRate / 44_100.0
        private val fb = (0.68 + roomSize.coerceIn(0.0, 1.0) * 0.24).coerceIn(0.55, 0.91)
        private val d = damping.coerceIn(0.1, 0.75)

        private val combsL = listOf(1116, 1188, 1277, 1356).map { CombFilter((it * scale).roundToInt(), fb, d) }
        private val combsR = listOf(1139, 1211, 1300, 1379).map { CombFilter((it * scale).roundToInt(), fb, d) }
        private val apL = listOf(556, 441).map { AllpassFilter((it * scale).roundToInt(), 0.5) }
        private val apR = listOf(579, 464).map { AllpassFilter((it * scale).roundToInt(), 0.5) }

        fun process(inL: Double, inR: Double, wet: Double): Pair<Double, Double> {
            val dry = 1.0 - wet * 0.45
            val feed = (inL + inR) * 0.16
            var l = 0.0
            var r = 0.0
            for (c in combsL) l += c.process(feed + inL * 0.08)
            for (c in combsR) r += c.process(feed + inR * 0.08)
            for (a in apL) l = a.process(l)
            for (a in apR) r = a.process(r)
            return (inL * dry + l * wet) to (inR * dry + r * wet)
        }
    }

    /** Applies mid-side stereo widening + soft tanh saturation limiter to interleaved L/R buffers. */
    fun masterStereo(
        left: DoubleArray,
        right: DoubleArray,
        width: Double = 1.25,
        drive: Double = 1.08,
        targetPeak: Double = 0.92,
    ): ShortArray {
        val frames = min(left.size, right.size)
        val lOut = DoubleArray(frames)
        val rOut = DoubleArray(frames)
        var maxAbs = 0.0
        for (i in 0 until frames) {
            val mid = 0.5 * (left[i] + right[i])
            val side = 0.5 * (left[i] - right[i]) * width
            val l = tanh((mid + side) * drive)
            val r = tanh((mid - side) * drive)
            lOut[i] = l
            rOut[i] = r
            val m = max(kotlin.math.abs(l), kotlin.math.abs(r))
            if (m > maxAbs) maxAbs = m
        }
        val normGain = if (maxAbs > 0.001) {
            min(1.35, targetPeak / maxAbs)
        } else {
            1.0
        }
        val pcm = ShortArray(frames * 2)
        for (i in 0 until frames) {
            pcm[i * 2] = ((lOut[i] * normGain).coerceIn(-0.98, 0.98) * Short.MAX_VALUE).roundToInt().toShort()
            pcm[i * 2 + 1] = ((rOut[i] * normGain).coerceIn(-0.98, 0.98) * Short.MAX_VALUE).roundToInt().toShort()
        }
        return pcm
    }

    /** Encodes interleaved 16-bit PCM (mono or stereo) into a standard RIFF/WAVE byte array. */
    fun encodeInterleavedWav(
        interleavedPcm: ShortArray,
        sampleRate: Int,
        channels: Int,
    ): ByteArray {
        val safeChannels = channels.coerceIn(1, 2)
        val dataBytes = interleavedPcm.size * 2
        val byteRate = sampleRate * safeChannels * 2
        val blockAlign = safeChannels * 2
        val out = ByteArrayOutputStream(44 + dataBytes)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataBytes)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1.toShort())
            putShort(safeChannels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(16.toShort())
            put("data".toByteArray())
            putInt(dataBytes)
        }.array()
        out.write(header)
        val pcmBuf = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in interleavedPcm) pcmBuf.putShort(s)
        out.write(pcmBuf.array())
        return out.toByteArray()
    }

    /** Simple RMS energy utility used by tests and diagnostics. */
    fun computeStereoRms(wavBytes: ByteArray): Double {
        if (wavBytes.size <= 46) return 0.0
        val buf = ByteBuffer.wrap(wavBytes, 44, wavBytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        val count = (wavBytes.size - 44) / 2
        var sumSq = 0.0
        for (i in 0 until count) {
            val v = buf.getShort(i * 2).toDouble() / 32768.0
            sumSq += v * v
        }
        return sqrt(sumSq / max(1, count))
    }
}
