export interface EdlBgmDrop {
  id?: string;
  fromSec: number;
  durationSec: number;
  /** Target multiplier during the drop window (0 = full silence before impact, 0.08 = subtle hush). */
  level?: number;
  /** Smooth ramp-down fade before drop starts (seconds). */
  fadeDownSec?: number;
  /** Smooth ramp-up recovery after drop ends (seconds). */
  fadeUpSec?: number;
}

export interface EdlBgmSegment {
  id?: string;
  fromSec: number;
  durationSec: number;
  src: string;
  volume?: number;
  fadeInSec?: number;
  fadeOutSec?: number;
  loop?: boolean;
}

export interface EdlAmbienceTrack {
  src: string;
  volume?: number;
  fadeInSec?: number;
  fadeOutSec?: number;
  /** Duck ambience gently under active speech while keeping room tone alive. */
  duckFactor?: number;
  loop?: boolean;
}

export interface EdlAudioKeyframe {
  timeSec: number;
  /** Volume multiplier (0..1.5) interpolated cleanly between keyframes. */
  volume: number;
  curve?: 'linear' | 'ease-in' | 'ease-out' | 'ease-in-out';
}

const clamp01 = (v: number): number => Math.max(0, Math.min(1, v));

const applySimpleCurve = (
  t: number,
  curve: EdlAudioKeyframe['curve'] = 'linear',
): number => {
  const p = clamp01(t);
  switch (curve) {
    case 'ease-in':
      return p * p;
    case 'ease-out':
      return 1 - (1 - p) * (1 - p);
    case 'ease-in-out':
      return p < 0.5 ? 2 * p * p : 1 - Math.pow(-2 * p + 2, 2) / 2;
    case 'linear':
    default:
      return p;
  }
};

/**
 * Evaluates all `bgmDrops` ("Silence Before Impact") at a given time in seconds.
 * Returns a multiplier in [0, 1] where 0 silences BGM completely and 1 leaves BGM untouched.
 */
export function resolveBgmDropsMultiplierAtSec(
  drops: readonly EdlBgmDrop[] | undefined,
  timeSec: number,
): number {
  if (!Array.isArray(drops) || drops.length === 0 || !Number.isFinite(timeSec)) {
    return 1;
  }
  const t = Math.max(0, timeSec);
  let mult = 1;
  for (let i = 0; i < drops.length; i += 1) {
    const d = drops[i];
    if (!d || !Number.isFinite(d.fromSec) || !Number.isFinite(d.durationSec)) continue;
    const start = Math.max(0, d.fromSec);
    const dur = Math.max(0.05, d.durationSec);
    const end = start + dur;
    const targetLevel =
      typeof d.level === 'number' && Number.isFinite(d.level)
        ? clamp01(d.level)
        : 0;
    const fadeDown = Math.max(
      0.02,
      Math.min(dur * 0.4, d.fadeDownSec ?? 0.14),
    );
    const fadeUp = Math.max(
      0.02,
      Math.min(dur * 0.4, d.fadeUpSec ?? 0.18),
    );
    if (t < start - fadeDown || t > end + fadeUp) {
      continue;
    }
    let dropMult = targetLevel;
    if (t < start) {
      const p = clamp01((t - (start - fadeDown)) / fadeDown);
      dropMult = 1 - (1 - targetLevel) * applySimpleCurve(p, 'ease-out');
    } else if (t > end) {
      const p = clamp01((t - end) / fadeUp);
      dropMult = targetLevel + (1 - targetLevel) * applySimpleCurve(p, 'ease-in-out');
    }
    mult = Math.min(mult, dropMult);
  }
  return clamp01(mult);
}

/**
 * Evaluates piecewise BGM volume automation keyframes at a given time in seconds.
 */
export function resolveAudioKeyframesAtSec(
  keyframes: readonly EdlAudioKeyframe[] | undefined,
  timeSec: number,
  fallback = 1,
): number {
  if (!Array.isArray(keyframes) || keyframes.length === 0) {
    return Math.max(0, Math.min(1.5, fallback));
  }
  const valid = keyframes
    .filter((k) => k && Number.isFinite(k.timeSec) && Number.isFinite(k.volume))
    .slice()
    .sort((a, b) => a.timeSec - b.timeSec);
  if (valid.length === 0) {
    return Math.max(0, Math.min(1.5, fallback));
  }
  const t = Math.max(0, Number.isFinite(timeSec) ? timeSec : 0);
  const first = valid[0];
  if (t <= first.timeSec) {
    return Math.max(0, Math.min(1.5, first.volume));
  }
  const last = valid[valid.length - 1];
  if (t >= last.timeSec) {
    return Math.max(0, Math.min(1.5, last.volume));
  }
  for (let i = 0; i < valid.length - 1; i += 1) {
    const k0 = valid[i];
    const k1 = valid[i + 1];
    if (t >= k0.timeSec && t <= k1.timeSec) {
      const dt = k1.timeSec - k0.timeSec;
      if (dt <= 0.0001) {
        return Math.max(0, Math.min(1.5, k1.volume));
      }
      const p = applySimpleCurve((t - k0.timeSec) / dt, k1.curve ?? k0.curve ?? 'linear');
      return Math.max(0, Math.min(1.5, k0.volume + (k1.volume - k0.volume) * p));
    }
  }
  return Math.max(0, Math.min(1.5, fallback));
}

export interface ResolvedEdlBgmSegmentWindow {
  id: string;
  src: string;
  fromFrame: number;
  durationInFrames: number;
  volumeScale: number;
  fadeInFrames: number;
  fadeOutFrames: number;
  loop: boolean;
}

/**
 * Resolves multi-mood 3-Act BGM segments into Remotion frame windows.
 */
export function resolveActiveBgmSegments(
  segments: readonly EdlBgmSegment[] | undefined,
  fps: number,
  totalFrames: number,
): ResolvedEdlBgmSegmentWindow[] {
  if (!Array.isArray(segments) || segments.length === 0) {
    return [];
  }
  const safeFps = Math.max(1, fps || 30);
  const safeTotal = Math.max(1, totalFrames);
  const out: ResolvedEdlBgmSegmentWindow[] = [];
  for (let i = 0; i < segments.length; i += 1) {
    const seg = segments[i];
    if (!seg || !seg.src || !seg.src.trim()) continue;
    const fromFrame = Math.max(0, Math.round(Math.max(0, seg.fromSec) * safeFps));
    if (fromFrame >= safeTotal) continue;
    const rawDurFrames = Math.max(4, Math.round(Math.max(0.1, seg.durationSec) * safeFps));
    const durationInFrames = Math.max(1, Math.min(safeTotal - fromFrame, rawDurFrames));
    const fadeInFrames = Math.max(
      2,
      Math.min(Math.floor(durationInFrames * 0.45), Math.round((seg.fadeInSec ?? 0.5) * safeFps)),
    );
    const fadeOutFrames = Math.max(
      2,
      Math.min(Math.floor(durationInFrames * 0.45), Math.round((seg.fadeOutSec ?? 0.6) * safeFps)),
    );
    out.push({
      id: seg.id?.trim() || `bgm-seg-${i}`,
      src: seg.src.trim(),
      fromFrame,
      durationInFrames,
      volumeScale:
        typeof seg.volume === 'number' && Number.isFinite(seg.volume)
          ? Math.max(0, Math.min(1, seg.volume))
          : 1,
      fadeInFrames,
      fadeOutFrames,
      loop: seg.loop !== false,
    });
  }
  return out;
}

/**
 * Computes frame gain for a dedicated stereo ambience / room-tone bed.
 */
export function resolveAmbienceGainAtFrame(opts: {
  frame: number;
  durationInFrames: number;
  fps: number;
  track: EdlAmbienceTrack | undefined;
  muted?: boolean;
  masterScale?: number;
  isSpeechActive?: boolean;
}): number {
  if (opts.muted || !opts.track || !opts.track.src?.trim()) return 0;
  const safeDur = Math.max(1, opts.durationInFrames);
  const safeFps = Math.max(1, opts.fps || 30);
  const baseVol = Math.max(0, Math.min(1, opts.track.volume ?? 0.16));
  const master = Math.max(0, Math.min(1, opts.masterScale ?? 1));
  const duck = opts.isSpeechActive
    ? Math.max(0.25, Math.min(1, opts.track.duckFactor ?? 0.72))
    : 1;
  const fadeInF = Math.max(2, Math.min(safeDur * 0.4, Math.round((opts.track.fadeInSec ?? 0.4) * safeFps)));
  const fadeOutF = Math.max(2, Math.min(safeDur * 0.4, Math.round((opts.track.fadeOutSec ?? 0.5) * safeFps)));
  const f = Math.max(0, Math.min(safeDur, opts.frame));
  let env = 1;
  if (f < fadeInF) {
    env = Math.min(env, f / fadeInF);
  }
  if (f > safeDur - fadeOutF) {
    env = Math.min(env, Math.max(0, (safeDur - f) / fadeOutF));
  }
  return Math.max(0, Math.min(1, baseVol * master * duck * env));
}

/**
 * Builds a valid FFmpeg pitch-preserving `atempo` filter chain for any speed ratio.
 */
export function buildAtempoChain(speedFactor: number): string {
  const safe = Number.isFinite(speedFactor) ? Math.max(0.25, Math.min(4.0, speedFactor)) : 1;
  const stages: number[] = [];
  let rem = safe;
  while (rem > 2.0 + 1e-6) {
    stages.push(2.0);
    rem /= 2.0;
  }
  while (rem < 0.5 - 1e-6) {
    stages.push(0.5);
    rem /= 0.5;
  }
  stages.push(rem);
  return stages.map((s) => `atempo=${s.toFixed(4)}`).join(',');
}
