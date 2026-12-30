package com.adamstudio.workspace.audio

import com.adamstudio.workspace.data.model.LiveVoiceEffect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Active audio source currently driving the Live J.A.R.V.I.S. waveform visualizer.
 */
enum class LiveAudioSource {
    IDLE,
    AI,
    USER,
}

/**
 * Real-time 12-band speech frequency analyzer (Goertzel DFT over speech formants 110Hz..5800Hz)
 * with smooth attack/decay ballistics and RMS amplitude tracking.
 * Also supports scalar amplitude updates for native WebRTC playback where raw PCM isn't exposed.
 */
class LiveAudioSpectrumAnalyzer(
    val bandCount: Int = DEFAULT_BAND_COUNT,
) {
    private val centerFreqsHz = FloatArray(bandCount) { idx ->
        if (bandCount <= 1) {
            800f
        } else {
            val t = idx.toFloat() / (bandCount - 1).toFloat()
            // Logarithmic distribution across speech fundamental + formant + crispness bands
            (110.0 * Math.pow(5800.0 / 110.0, t.toDouble())).toFloat()
        }
    }

    private val smoothedBands = FloatArray(bandCount)
    private var smoothedLevel: Float = 0f
    private var scalarPhase: Float = 0f

    @Synchronized
    fun analyzePcm(
        pcmBytes: ByteArray,
        sampleRateHz: Int,
        offset: Int = 0,
        length: Int = pcmBytes.size - offset,
    ): FloatArray {
        val safeRate = sampleRateHz.coerceIn(8_000, 48_000)
        val safeOffset = offset.coerceIn(0, pcmBytes.size)
        val safeLen = length.coerceIn(0, pcmBytes.size - safeOffset)
        val availableSamples = safeLen / 2
        if (availableSamples <= 0) {
            return decaySilenceLocked()
        }

        // Subsample long buffers into a crisp analysis window (max 512 samples) for zero UI lag.
        val windowSize = minOf(availableSamples, MAX_ANALYSIS_SAMPLES)
        val startByte = safeOffset + (availableSamples - windowSize) * 2
        val samples = FloatArray(windowSize)
        var sumSq = 0.0
        for (i in 0 until windowSize) {
            val lo = pcmBytes[startByte + i * 2].toInt() and 0xFF
            val hi = pcmBytes[startByte + i * 2 + 1].toInt()
            val signed = ((hi shl 8) or lo).toShort()
            val norm = signed / 32768f
            // Hann window reduces spectral leakage between adjacent speech bands
            val w = 0.5f * (1f - cos((2.0 * PI * i) / maxOf(1, windowSize - 1)).toFloat())
            samples[i] = norm * w
            sumSq += (norm * norm).toDouble()
        }

        val rms = sqrt(sumSq / windowSize).toFloat()
        val normRms = ((rms * 3.8f)).coerceIn(0f, 1f)
        val nyquist = safeRate * 0.48f

        var rawPeak = 0f
        val rawBands = FloatArray(bandCount)
        for (b in 0 until bandCount) {
            val targetFreq = centerFreqsHz[b].coerceAtMost(nyquist)
            val omega = (2.0 * PI * targetFreq) / safeRate
            val coeff = 2.0 * cos(omega)
            var q0 = 0.0
            var q1 = 0.0
            var q2 = 0.0
            for (i in 0 until windowSize) {
                q0 = coeff * q1 - q2 + samples[i]
                q2 = q1
                q1 = q0
            }
            val mag = hypot(q1 - q2 * cos(omega), q2 * sin(omega))
            // Compensate slightly for Hann window (factor 2) & higher-frequency roll-off in human speech
            val tiltBoost = 1.0f + (b.toFloat() / bandCount.toFloat()) * 1.15f
            val normalized = ((mag / windowSize) * 14.5 * tiltBoost).toFloat().coerceIn(0f, 1f)
            val energy = sqrt(normalized.toDouble()).toFloat().coerceIn(0f, 1f)
            rawBands[b] = energy
            if (energy > rawPeak) rawPeak = energy
        }

        // Apply fast attack / smooth decay so bars jump briskly on syllables and fall gracefully
        val targetLevel = maxOf(normRms, rawPeak * 0.72f).coerceIn(0f, 1f)
        smoothedLevel = if (targetLevel >= smoothedLevel) {
            smoothedLevel + (targetLevel - smoothedLevel) * ATTACK_COEFF
        } else {
            smoothedLevel * DECAY_COEFF
        }
        if (smoothedLevel < 0.004f) smoothedLevel = 0f

        for (b in 0 until bandCount) {
            val target = rawBands[b].coerceIn(0f, 1f)
            val cur = smoothedBands[b]
            val next = if (target >= cur) {
                cur + (target - cur) * ATTACK_COEFF
            } else {
                cur * DECAY_COEFF
            }
            smoothedBands[b] = if (next < 0.004f || !next.isFinite()) 0f else next.coerceIn(0f, 1f)
        }
        return smoothedBands.copyOf()
    }

    /**
     * Shapes a real WebRTC scalar audioLevel (0.0..1.0) into an expressive speech-formant contour
     * without fabricating energy when the remote speaker is silent.
     */
    @Synchronized
    fun pushScalarLevel(rawLevel: Float): FloatArray {
        val clamped = if (rawLevel.isFinite()) rawLevel.coerceIn(0f, 1f) else 0f
        // WebRTC audioLevel is typically 0.01..0.35 for conversational speech; gently lift small amplitudes.
        val boosted = if (clamped < 0.002f) 0f else sqrt((clamped * 3.1f).coerceIn(0f, 1f).toDouble()).toFloat()
        if (boosted <= 0.002f) {
            return decaySilenceLocked()
        }
        scalarPhase = (scalarPhase + 0.75f) % (2f * PI.toFloat())
        smoothedLevel = if (boosted >= smoothedLevel) {
            smoothedLevel + (boosted - smoothedLevel) * ATTACK_COEFF
        } else {
            smoothedLevel * SCALAR_DECAY_COEFF
        }
        val center = (bandCount - 1) * 0.42f
        for (b in 0 until bandCount) {
            val dist = (b - center) / maxOf(1f, bandCount * 0.52f)
            val formantShape = (1f - dist * dist * 0.62f).coerceIn(0.28f, 1f)
            val ripple = 0.78f + 0.22f * ((sin(scalarPhase + b * 0.85f) + 1f) * 0.5f)
            val target = (boosted * formantShape * ripple).coerceIn(0f, 1f)
            val cur = smoothedBands[b]
            val next = if (target >= cur) {
                cur + (target - cur) * ATTACK_COEFF
            } else {
                cur * SCALAR_DECAY_COEFF
            }
            smoothedBands[b] = if (next < 0.004f || !next.isFinite()) 0f else next.coerceIn(0f, 1f)
        }
        return smoothedBands.copyOf()
    }

    @Synchronized
    fun currentLevel(): Float = smoothedLevel

    @Synchronized
    fun decaySilence(): FloatArray = decaySilenceLocked()

    private fun decaySilenceLocked(): FloatArray {
        smoothedLevel *= DECAY_COEFF
        if (smoothedLevel < 0.004f) smoothedLevel = 0f
        for (b in 0 until bandCount) {
            smoothedBands[b] *= DECAY_COEFF
            if (smoothedBands[b] < 0.004f) smoothedBands[b] = 0f
        }
        return smoothedBands.copyOf()
    }

    @Synchronized
    fun reset() {
        smoothedBands.fill(0f)
        smoothedLevel = 0f
        scalarPhase = 0f
    }

    companion object {
        const val DEFAULT_BAND_COUNT = 12
        private const val MAX_ANALYSIS_SAMPLES = 512
        private const val ATTACK_COEFF = 0.68f
        private const val DECAY_COEFF = 0.72f
        private const val SCALAR_DECAY_COEFF = 0.64f
    }
}

/**
 * Real-time on-device 16-bit LE mono PCM voice DSP for J.A.R.V.I.S. / Robotic vocal styles.
 * Safe across chunk boundaries (maintains delay lines & oscillator phase continuously).
 * Always bounded within [-32768, 32767] via soft-clip saturation limiting.
 */
class LiveJarvisVoiceDsp(
    initialEffect: LiveVoiceEffect = LiveVoiceEffect.NATURAL,
) {
    @Volatile
    private var activeEffect: LiveVoiceEffect = initialEffect

    private var lastSampleRateHz: Int = 24_000
    private var combA: FloatArray = FloatArray(1)
    private var combAIdx: Int = 0
    private var combB: FloatArray = FloatArray(1)
    private var combBIdx: Int = 0
    private var lowPassState: Float = 0f
    private var highPassPrevIn: Float = 0f
    private var highPassPrevOut: Float = 0f
    private var ringPhase: Double = 0.0

    fun currentEffect(): LiveVoiceEffect = activeEffect

    @Synchronized
    fun setEffect(effect: LiveVoiceEffect) {
        if (activeEffect != effect) {
            activeEffect = effect
            resetInternal()
        }
    }

    @Synchronized
    fun reset() {
        resetInternal()
    }

    private fun resetInternal() {
        combA.fill(0f)
        combAIdx = 0
        combB.fill(0f)
        combBIdx = 0
        lowPassState = 0f
        highPassPrevIn = 0f
        highPassPrevOut = 0f
        ringPhase = 0.0
    }

    private fun ensureDelayLines(sampleRateHz: Int) {
        val rate = sampleRateHz.coerceIn(8_000, 48_000)
        if (rate != lastSampleRateHz || combA.size <= 1 || combB.size <= 1) {
            lastSampleRateHz = rate
            combA = FloatArray((rate * 0.009f).toInt().coerceAtLeast(32)) // ~9ms metallic shimmer
            combB = FloatArray((rate * 0.014f).toInt().coerceAtLeast(48)) // ~14ms secondary harmonic
            combAIdx = 0
            combBIdx = 0
        }
    }

    @Synchronized
    fun processPcm(pcmBytes: ByteArray, sampleRateHz: Int): ByteArray {
        val effect = activeEffect
        if (effect == LiveVoiceEffect.NATURAL || pcmBytes.size < 2) {
            return pcmBytes
        }
        val rate = sampleRateHz.coerceIn(8_000, 48_000)
        ensureDelayLines(rate)

        val out = pcmBytes.copyOf()
        val sampleCount = out.size / 2
        val hpAlpha = 0.94f
        val lpAlpha = when (effect) {
            LiveVoiceEffect.JARVIS_TACTICAL -> 0.56f
            LiveVoiceEffect.ROBOTIC_SYNTH -> 0.48f
            LiveVoiceEffect.NATURAL -> 1f
        }
        val ringStep = (2.0 * PI * ROBOT_RING_MOD_HZ) / rate

        for (i in 0 until sampleCount) {
            val byteIdx = i * 2
            val lo = out[byteIdx].toInt() and 0xFF
            val hi = out[byteIdx + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort() / 32768f

            // High-pass clears muddy sub-bass rumble so voice cuts crisply through phone speaker
            val hp = hpAlpha * (highPassPrevOut + sample - highPassPrevIn)
            highPassPrevIn = sample
            highPassPrevOut = hp

            // Smooth presence emphasis via split low/high band
            lowPassState += lpAlpha * (hp - lowPassState)
            val highDetail = hp - lowPassState

            val processed = when (effect) {
                LiveVoiceEffect.JARVIS_TACTICAL -> {
                    val delayedA = combA[combAIdx]
                    val eq = lowPassState * 1.06f + highDetail * 1.48f
                    combA[combAIdx] = eq + delayedA * 0.22f
                    combAIdx = (combAIdx + 1) % combA.size
                    // Subtle metallic helmet-HUD resonance + warm holographic presence
                    val mixed = eq * 0.80f + delayedA * 0.26f
                    tanh((mixed * 1.18f).toDouble()).toFloat()
                }
                LiveVoiceEffect.ROBOTIC_SYNTH -> {
                    val delayedA = combA[combAIdx]
                    val delayedB = combB[combBIdx]
                    val eq = lowPassState * 0.94f + highDetail * 1.55f
                    combA[combAIdx] = eq + delayedA * 0.34f
                    combAIdx = (combAIdx + 1) % combA.size
                    combB[combBIdx] = eq + delayedB * 0.28f
                    combBIdx = (combBIdx + 1) % combB.size
                    val carrier = sin(ringPhase).toFloat()
                    ringPhase = (ringPhase + ringStep) % (2.0 * PI)
                    val ringWet = eq * carrier
                    val resonator = delayedA * 0.34f + delayedB * 0.22f
                    // Keep dry intelligible core dominant enough that every word stays effortless to understand
                    val mixed = eq * 0.56f + ringWet * 0.36f + resonator * 0.32f
                    tanh((mixed * 1.24f).toDouble()).toFloat()
                }
                LiveVoiceEffect.NATURAL -> sample
            }

            val intVal = (processed * 32767f).toInt().coerceIn(-32768, 32767)
            out[byteIdx] = (intVal and 0xFF).toByte()
            out[byteIdx + 1] = ((intVal shr 8) and 0xFF).toByte()
        }
        return out
    }

    companion object {
        private const val ROBOT_RING_MOD_HZ = 68.0
    }
}

/**
 * Process-wide reactive telemetry bus feeding real-time audio spectrum bands from both
 * WebSocket PCM (`LiveDuplexAudioEngine`) and WebRTC stats (`GeminiLiveWebRtcClient`)
 * into Compose HUD visualizers and the floating J.A.R.V.I.S. overlay.
 */
object LiveAudioTelemetry {
    const val BAND_COUNT = LiveAudioSpectrumAnalyzer.DEFAULT_BAND_COUNT

    private val analyzer = LiveAudioSpectrumAnalyzer(BAND_COUNT)
    private val _spectrumBands = MutableStateFlow(FloatArray(BAND_COUNT))
    val spectrumBands: StateFlow<FloatArray> = _spectrumBands.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _source = MutableStateFlow(LiveAudioSource.IDLE)
    val source: StateFlow<LiveAudioSource> = _source.asStateFlow()

    @Volatile
    private var lastUpdateMs: Long = 0L

    fun pushPcm(
        pcmBytes: ByteArray,
        sampleRateHz: Int,
        audioSource: LiveAudioSource,
        offset: Int = 0,
        length: Int = pcmBytes.size - offset,
    ) {
        if (audioSource == LiveAudioSource.USER && _source.value == LiveAudioSource.AI) {
            val ageMs = System.currentTimeMillis() - lastUpdateMs
            if (ageMs < AI_HOLD_MS) return
        }
        val bands = analyzer.analyzePcm(pcmBytes, sampleRateHz, offset, length)
        val level = analyzer.currentLevel()
        lastUpdateMs = System.currentTimeMillis()
        _spectrumBands.value = bands
        _audioLevel.value = level
        _source.value = if (level > 0.015f) audioSource else LiveAudioSource.IDLE
    }

    fun pushScalarLevel(
        rawLevel: Float,
        audioSource: LiveAudioSource,
    ) {
        val bands = if (audioSource == LiveAudioSource.IDLE) {
            analyzer.decaySilence()
        } else {
            analyzer.pushScalarLevel(rawLevel)
        }
        val level = analyzer.currentLevel()
        lastUpdateMs = System.currentTimeMillis()
        _spectrumBands.value = bands
        _audioLevel.value = level
        _source.value = if (level > 0.015f) audioSource else LiveAudioSource.IDLE
    }

    fun clearSource(audioSource: LiveAudioSource) {
        if (_source.value == audioSource) {
            reset()
        }
    }

    fun setBandsForTest(bands: FloatArray, level: Float, audioSource: LiveAudioSource) {
        val sized = FloatArray(BAND_COUNT) { idx ->
            if (idx < bands.size) bands[idx].coerceIn(0f, 1f) else 0f
        }
        _spectrumBands.value = sized
        _audioLevel.value = level.coerceIn(0f, 1f)
        _source.value = audioSource
    }

    fun reset() {
        analyzer.reset()
        lastUpdateMs = 0L
        _spectrumBands.value = FloatArray(BAND_COUNT)
        _audioLevel.value = 0f
        _source.value = LiveAudioSource.IDLE
    }

    private const val AI_HOLD_MS = 280L
}
