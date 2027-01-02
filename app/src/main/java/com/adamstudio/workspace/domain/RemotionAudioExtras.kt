package com.adamstudio.workspace.domain

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Stereo 44.1kHz-capable synthesizer for expanded Comedy SFX, Mechanical/Explainer Foley,
 * and Ambience/Room Tone beds used by Mode Reanimate offline audio mastering.
 */
internal object RemotionAudioExtras {

    val COMEDY_SFX_STYLES: List<String> = listOf(
        "sad-trombone",
        "slide-whistle",
        "boing",
        "crowd-laugh",
        "crickets",
        "slap",
        "awkward-silence",
    )

    val MECHANICAL_SFX_STYLES: List<String> = listOf(
        "motor-hum",
        "gear-click",
        "water-flow",
        "bubble-pop",
        "solenoid-click",
        "steam-hiss",
        "hydraulic-whoosh",
        "electric-spark",
    )

    val EXTRA_SFX_STYLES: List<String> = COMEDY_SFX_STYLES + MECHANICAL_SFX_STYLES

    val SUPPORTED_AMBIENCE_STYLES: List<String> = listOf(
        "studio-air",
        "warm-room",
        "soft-rain",
        "mechanical-bed",
    )

    fun durationForExtraSfx(style: String): Double? = when (style) {
        "gear-click", "solenoid-click" -> 0.18
        "bubble-pop", "slap" -> 0.24
        "electric-spark" -> 0.36
        "boing" -> 0.58
        "slide-whistle" -> 0.65
        "hydraulic-whoosh" -> 0.72
        "steam-hiss" -> 0.85
        "awkward-silence" -> 1.15
        "water-flow" -> 1.20
        "motor-hum" -> 1.30
        "crowd-laugh" -> 1.40
        "crickets" -> 1.45
        "sad-trombone" -> 1.55
        else -> null
    }

    fun synthesizeExtraSfxStereo(
        style: String,
        sampleRate: Int,
        durationSec: Double,
    ): Pair<DoubleArray, DoubleArray>? {
        val total = (durationSec * sampleRate).roundToInt().coerceAtLeast(1024)
        val left = DoubleArray(total)
        val right = DoubleArray(total)
        val rng = RemotionDspSynth.NoiseRng(9127u)
        val bp = RemotionDspSynth.BiquadFilter(sampleRate)
        val lp = RemotionDspSynth.BiquadFilter(sampleRate)
        val hp = RemotionDspSynth.BiquadFilter(sampleRate)
        val hpR = RemotionDspSynth.BiquadFilter(sampleRate)
        var phase = 0.0
        var phase2 = 0.0

        when (style) {
            "sad-trombone" -> {
                lp.configure("lp", 1350.0, 1.4)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val (noteFreq, localT, noteLen) = when {
                        t < 0.34 -> Triple(293.66, t, 0.34)
                        t < 0.68 -> Triple(277.18, t - 0.34, 0.34)
                        t < 1.02 -> Triple(261.63, t - 0.68, 0.34)
                        else -> Triple(246.94 - 32.0 * ((t - 1.02) / 0.53), t - 1.02, 0.53)
                    }
                    val vib = if (t >= 1.02) sin(2.0 * PI * 6.2 * t) * 5.8 else 0.0
                    phase += 2.0 * PI * (noteFreq + vib) / sampleRate
                    val brass = RemotionDspSynth.warmSaw(phase) * 0.58 + sin(phase) * 0.42 + rng.pink() * 0.04
                    val env = RemotionDspSynth.adsr(localT, noteLen, 0.025, 0.06, 0.78, 0.05)
                    val s = lp.process(brass) * env * 0.85
                    left[i] = s * 0.96
                    right[i] = s * 1.04
                }
            }
            "slide-whistle" -> {
                bp.configure("bp", 1200.0, 2.2)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val norm = t / durationSec
                    val f = if (norm < 0.55) 480.0 + 1350.0 * (norm / 0.55) else 1830.0 - 1250.0 * ((norm - 0.55) / 0.45)
                    phase += 2.0 * PI * f / sampleRate
                    val breath = rng.pink() * 0.14
                    val env = sin(PI * norm).coerceAtLeast(0.0)
                    val s = (sin(phase) * 0.82 + sin(phase * 2.0) * 0.10 + bp.process(breath)) * env * 0.78
                    val pan = 0.2 + 0.6 * norm
                    left[i] = s * (1.0 - pan * 0.4)
                    right[i] = s * (0.6 + pan * 0.4)
                }
            }
            "boing" -> {
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val baseF = 165.0 + 150.0 * exp(-t * 6.5)
                    val vibrato = sin(2.0 * PI * 14.5 * t) * 78.0 * exp(-t * 3.2)
                    phase += 2.0 * PI * (baseF + vibrato) / sampleRate
                    val env = exp(-t * 3.8) * min(1.0, t / 0.008)
                    val s = (sin(phase) * 0.74 + sin(phase * 2.0) * 0.24) * env * 0.88
                    left[i] = s
                    right[i] = s * 0.94
                }
            }
            "crowd-laugh" -> {
                // Multi-voice formant-filtered noise bursts simulating light studio chuckle/applause warmth
                bp.configure("bp", 780.0, 2.2)
                hp.configure("hp", 320.0, 0.7)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val norm = t / durationSec
                    val envGlobal = RemotionDspSynth.adsr(t, durationSec, 0.06, 0.25, 0.62, 0.35)
                    val burstL = (0.45 + 0.55 * sin(2.0 * PI * 5.6 * t)).coerceAtLeast(0.0)
                    val burstR = (0.45 + 0.55 * sin(2.0 * PI * 6.1 * t + 1.1)).coerceAtLeast(0.0)
                    val rawL = bp.process(rng.pink() * 1.4 + rng.white() * 0.25) * burstL
                    val rawR = hp.process(rng.pink() * 1.2 + rng.white() * 0.28) * burstR * 0.7
                    val voiceHarm = sin(2.0 * PI * (240.0 + 35.0 * sin(2.0 * PI * 5.8 * t)) * t) * 0.08 * burstL
                    left[i] = (rawL * 0.78 + voiceHarm) * envGlobal * (0.9 + 0.1 * sin(norm * PI))
                    right[i] = (rawR * 0.78 - voiceHarm * 0.5) * envGlobal * (0.9 + 0.1 * sin(norm * PI))
                }
            }
            "crickets" -> {
                // Authentic rhythmic stereo cricket chirps (~4.4 kHz modulated pulse train)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val chirpCycle = t % 0.48
                    val gate1 = if (chirpCycle in 0.0..0.16) (0.5 + 0.5 * sin(2.0 * PI * 32.0 * chirpCycle)) else 0.0
                    val chirpCycleR = (t + 0.22) % 0.52
                    val gate2 = if (chirpCycleR in 0.0..0.15) (0.5 + 0.5 * sin(2.0 * PI * 30.0 * chirpCycleR)) else 0.0
                    val sL = (sin(2.0 * PI * 4350.0 * t) * 0.7 + sin(2.0 * PI * 8700.0 * t) * 0.18) * gate1 * 0.42
                    val sR = (sin(2.0 * PI * 4520.0 * t) * 0.7 + sin(2.0 * PI * 9040.0 * t) * 0.18) * gate2 * 0.36
                    val env = RemotionDspSynth.adsr(t, durationSec, 0.05, 0.1, 0.85, 0.18)
                    left[i] = (sL + sR * 0.22) * env
                    right[i] = (sR + sL * 0.22) * env
                }
            }
            "slap" -> {
                hp.configure("hp", 620.0, 0.9)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val crack = hp.process(rng.white()) * exp(-t * 48.0) * 1.1
                    val thump = sin(2.0 * PI * (240.0 * exp(-t * 22.0) + 90.0) * t) * exp(-t * 32.0) * 0.55
                    val s = (crack + thump) * min(1.0, t / 0.002)
                    left[i] = s * 0.92
                    right[i] = s * 1.05
                }
            }
            "awkward-silence" -> {
                // Soft vinyl/room hush + subtle eerie high glass ring to emphasize awkward pause
                bp.configure("bp", 420.0, 0.8)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val hush = bp.process(rng.pink()) * 0.18
                    val sting = sin(2.0 * PI * 1975.5 * t) * exp(-t * 3.8) * min(1.0, t / 0.04) * 0.12
                    val env = RemotionDspSynth.adsr(t, durationSec, 0.03, 0.15, 0.65, 0.25)
                    left[i] = (hush + sting * 0.9) * env
                    right[i] = (hush * 0.85 + sting * 1.1) * env
                }
            }
            "motor-hum" -> {
                // Realistic electric motor spin-up hum (e.g., washing machine / fan / turbine)
                lp.configure("lp", 920.0, 1.3)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val norm = t / durationSec
                    val rpmFreq = 48.0 + 96.0 * (1.0 - exp(-norm * 3.2))
                    phase += 2.0 * PI * rpmFreq / sampleRate
                    phase2 += 2.0 * PI * rpmFreq * 2.5 / sampleRate
                    val body = sin(phase) * 0.45 + RemotionDspSynth.warmSaw(phase * 2.0) * 0.22 + sin(phase2) * 0.14
                    val air = lp.process(rng.brown()) * 0.28
                    val env = RemotionDspSynth.adsr(t, durationSec, 0.08, 0.1, 0.85, 0.22)
                    val s = (body + air) * env * 0.82
                    left[i] = s * (0.94 + 0.06 * sin(2.0 * PI * 3.5 * t))
                    right[i] = s * (0.94 - 0.06 * sin(2.0 * PI * 3.5 * t))
                }
            }
            "gear-click" -> {
                bp.configure("bp", 1680.0, 2.8)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val click1 = (RemotionDspSynth.fmVoice(1180.0, t, 2.7, 2.4, 42.0, 52.0, 0.001) +
                        bp.process(rng.white()) * exp(-t * 95.0) * 0.55)
                    val t2 = t - 0.055
                    val click2 = if (t2 >= 0.0) {
                        RemotionDspSynth.fmVoice(1420.0, t2, 2.3, 1.8, 48.0, 60.0, 0.001) * 0.65
                    } else 0.0
                    val s = (click1 + click2) * 0.88
                    left[i] = s
                    right[i] = s * 0.92
                }
            }
            "water-flow" -> {
                bp.configure("bp", 980.0, 0.9)
                hp.configure("hp", 280.0, 0.7)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val ripple = 0.68 + 0.32 * sin(2.0 * PI * 4.2 * t + sin(2.0 * PI * 1.1 * t))
                    val streamL = bp.process(rng.pink()) * ripple * 0.85
                    val streamR = hp.process(rng.pink()) * (0.68 + 0.32 * sin(2.0 * PI * 4.7 * t + 1.4)) * 0.72
                    val droplet = if (((t * 9.0).toInt() % 3) == 0) {
                        val lt = t % (1.0 / 9.0)
                        sin(2.0 * PI * (560.0 + 780.0 * lt * 9.0) * lt) * exp(-lt * 48.0) * 0.16
                    } else 0.0
                    val env = RemotionDspSynth.adsr(t, durationSec, 0.08, 0.12, 0.86, 0.22)
                    left[i] = (streamL + droplet) * env * 0.88
                    right[i] = (streamR + droplet * 0.75) * env * 0.88
                }
            }
            "bubble-pop" -> {
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val norm = t / durationSec
                    val f = 310.0 + 720.0 * norm * norm
                    phase += 2.0 * PI * f / sampleRate
                    val env = exp(-t * 22.0) * min(1.0, t / 0.004)
                    val s = (sin(phase) * 0.82 + rng.pink() * 0.12 * exp(-t * 45.0)) * env * 0.88
                    left[i] = s
                    right[i] = s * 0.96
                }
            }
            "solenoid-click" -> {
                // Crisp electromechanical relay / valve actuation click
                bp.configure("bp", 2200.0, 2.0)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val metal = RemotionDspSynth.fmVoice(940.0, t, 3.1, 2.8, 65.0, 58.0, 0.001)
                    val coil = sin(2.0 * PI * 180.0 * t) * exp(-t * 44.0) * 0.45
                    val snap = bp.process(rng.white()) * exp(-t * 110.0) * 0.65
                    val s = (metal * 0.6 + coil + snap) * 0.92
                    left[i] = s * 0.95
                    right[i] = s * 1.05
                }
            }
            "steam-hiss" -> {
                hp.configure("hp", 2100.0, 0.8)
                hpR.configure("hp", 2100.0, 0.8)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val norm = t / durationSec
                    val env = RemotionDspSynth.adsr(t, durationSec, 0.04, 0.18, 0.72, 0.28)
                    val raw = hp.process(rng.pink() * 0.9 + rng.white() * 0.45)
                    val shimmer = 0.82 + 0.18 * sin(2.0 * PI * 7.0 * t)
                    left[i] = raw * shimmer * env * (0.9 + 0.1 * (1.0 - norm)) * 0.78
                    right[i] = hpR.process(rng.white() * 0.5) * env * 0.72
                }
            }
            "hydraulic-whoosh" -> {
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val norm = t / durationSec
                    val swell = sin(PI * norm).coerceAtLeast(0.0)
                    bp.configure("bp", 220.0 + 1450.0 * swell, 1.5)
                    val hiss = bp.process(rng.pink() * 1.1 + rng.white() * 0.35)
                    val sub = sin(2.0 * PI * (68.0 + 55.0 * swell) * t) * 0.35
                    val s = (hiss * 0.82 + sub) * swell * 0.88
                    val pan = norm
                    left[i] = s * (1.05 - 0.35 * pan)
                    right[i] = s * (0.70 + 0.35 * pan)
                }
            }
            "electric-spark" -> {
                hp.configure("hp", 1800.0, 1.4)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val crackle = if (rng.white() > 0.62) rng.white() * 1.2 else rng.white() * 0.2
                    val zap = RemotionDspSynth.warmSaw(2.0 * PI * (120.0 + 820.0 * (if ((i / 90) % 2 == 0) 1.0 else 0.3)) * t) * 0.38
                    val env = exp(-t * 8.2) * min(1.0, t / 0.002)
                    val s = (hp.process(crackle) * 0.75 + zap) * env * 0.88
                    left[i] = s
                    right[i] = s * 0.86
                }
            }
            else -> return null
        }

        // Apply subtle acoustic room tail on select sounds
        val wet = when (style) {
            "sad-trombone", "crowd-laugh", "crickets", "awkward-silence", "water-flow", "hydraulic-whoosh" -> 0.22
            "boing", "slide-whistle", "steam-hiss" -> 0.14
            else -> 0.08
        }
        val rev = RemotionDspSynth.StereoReverb(sampleRate, roomSize = 0.48, damping = 0.42)
        for (i in 0 until total) {
            val (rl, rr) = rev.process(left[i], right[i], wet)
            left[i] = rl
            right[i] = rr
        }
        return left to right
    }

    /** Synthesizes seamless looping stereo ambience / room tone beds. */
    fun synthesizeAmbienceStereo(
        style: String,
        sampleRate: Int,
        durationSec: Double,
    ): Pair<DoubleArray, DoubleArray> {
        val total = (durationSec * sampleRate).roundToInt().coerceAtLeast(sampleRate)
        val left = DoubleArray(total)
        val right = DoubleArray(total)
        val rngL = RemotionDspSynth.NoiseRng(3101u)
        val rngR = RemotionDspSynth.NoiseRng(7919u)
        val lpL = RemotionDspSynth.BiquadFilter(sampleRate)
        val lpR = RemotionDspSynth.BiquadFilter(sampleRate)
        val hpL = RemotionDspSynth.BiquadFilter(sampleRate)
        val hpR = RemotionDspSynth.BiquadFilter(sampleRate)

        when (style) {
            "warm-room" -> {
                lpL.configure("lp", 420.0, 0.7)
                lpR.configure("lp", 460.0, 0.7)
                hpL.configure("hp", 55.0, 0.7)
                hpR.configure("hp", 55.0, 0.7)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val hum = sin(2.0 * PI * 60.0 * t) * 0.035 + sin(2.0 * PI * 120.0 * t) * 0.015
                    left[i] = (hpL.process(lpL.process(rngL.brown())) * 0.42 + hum) * 0.55
                    right[i] = (hpR.process(lpR.process(rngR.brown())) * 0.42 + hum * 0.9) * 0.55
                }
            }
            "soft-rain" -> {
                lpL.configure("lp", 2600.0, 0.65)
                lpR.configure("lp", 2900.0, 0.65)
                hpL.configure("hp", 260.0, 0.6)
                hpR.configure("hp", 280.0, 0.6)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val swell = 0.85 + 0.15 * sin(2.0 * PI * 0.18 * t)
                    val dropL = if (rngL.white() > 0.9965) rngL.white() * 0.42 else 0.0
                    val dropR = if (rngR.white() > 0.9965) rngR.white() * 0.42 else 0.0
                    left[i] = (hpL.process(lpL.process(rngL.pink())) * 0.68 + dropL) * swell * 0.60
                    right[i] = (hpR.process(lpR.process(rngR.pink())) * 0.68 + dropR) * swell * 0.60
                }
            }
            "mechanical-bed" -> {
                lpL.configure("lp", 540.0, 1.1)
                lpR.configure("lp", 590.0, 1.1)
                for (i in 0 until total) {
                    val t = i.toDouble() / sampleRate
                    val lfo = 0.82 + 0.18 * sin(2.0 * PI * 1.3 * t)
                    val turbine = sin(2.0 * PI * 54.0 * t) * 0.12 + sin(2.0 * PI * 108.0 * t) * 0.05
                    left[i] = (lpL.process(rngL.brown()) * 0.42 + turbine * lfo) * 0.58
                    right[i] = (lpR.process(rngR.brown()) * 0.42 + turbine * (1.0 - 0.1 * sin(2.0 * PI * 1.3 * t))) * 0.58
                }
            }
            else -> {
                // studio-air: ultra-clean subtle room tone bed preventing sterile digital dead silence
                lpL.configure("lp", 880.0, 0.7)
                lpR.configure("lp", 920.0, 0.7)
                hpL.configure("hp", 90.0, 0.7)
                hpR.configure("hp", 90.0, 0.7)
                for (i in 0 until total) {
                    left[i] = hpL.process(lpL.process(rngL.pink())) * 0.34
                    right[i] = hpR.process(lpR.process(rngR.pink())) * 0.34
                }
            }
        }

        // Crossfade head & tail for seamless loop wrap
        val fadeSamples = (0.25 * sampleRate).roundToInt().coerceIn(64, total / 4)
        for (i in 0 until fadeSamples) {
            val g = i.toDouble() / fadeSamples.toDouble()
            left[i] *= g
            right[i] *= g
            left[total - 1 - i] *= g
            right[total - 1 - i] *= g
        }
        return left to right
    }
}
