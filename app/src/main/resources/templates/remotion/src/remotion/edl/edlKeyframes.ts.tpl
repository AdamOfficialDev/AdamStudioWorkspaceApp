export type EdlNamedEasing =
  | 'linear'
  | 'ease-in'
  | 'ease-out'
  | 'ease-in-out'
  | 'snappy'
  | 'cinematic'
  | 'overshoot'
  | 'elastic-soft'
  | 'hold';

export type EdlEasingSpec =
  | EdlNamedEasing
  | readonly [number, number, number, number];

export interface EdlPropertyKeyframe {
  timeSec: number;
  value: number;
  easing?: EdlEasingSpec;
}

export interface EdlKeyframeTracks {
  /** Optional explicit unit for x/y tracks. When omitted, inferred once per track so animation never jumps across 1.5. */
  unit?: 'normalized' | 'px';
  x?: readonly EdlPropertyKeyframe[];
  y?: readonly EdlPropertyKeyframe[];
  scale?: readonly EdlPropertyKeyframe[];
  rotate?: readonly EdlPropertyKeyframe[];
  opacity?: readonly EdlPropertyKeyframe[];
  exposure?: readonly EdlPropertyKeyframe[];
}

export interface EvaluatedCameraKeyframes {
  offsetX: number;
  offsetY: number;
  scale: number;
  rotateDeg: number;
  opacity: number;
  exposure: number;
  hasKeyframes: boolean;
}

const NAMED_BEZIERS: Record<
  Exclude<EdlNamedEasing, 'hold'>,
  readonly [number, number, number, number]
> = {
  linear: [0, 0, 1, 1],
  'ease-in': [0.42, 0, 1, 1],
  'ease-out': [0, 0, 0.58, 1],
  'ease-in-out': [0.42, 0, 0.58, 1],
  snappy: [0.16, 1, 0.3, 1],
  cinematic: [0.22, 0.61, 0.36, 1],
  overshoot: [0.34, 1.56, 0.64, 1],
  'elastic-soft': [0.2, 1.35, 0.38, 0.98],
};

export function resolveNamedBezier(
  easing: EdlEasingSpec | undefined,
): readonly [number, number, number, number] | 'hold' {
  if (!easing) return NAMED_BEZIERS['ease-in-out'];
  if (easing === 'hold') return 'hold';
  if (Array.isArray(easing) && easing.length === 4) {
    const [x1, y1, x2, y2] = easing;
    return [
      Math.max(0, Math.min(1, Number.isFinite(x1) ? x1 : 0)),
      Number.isFinite(y1) ? Math.max(-1, Math.min(2.2, y1)) : 0,
      Math.max(0, Math.min(1, Number.isFinite(x2) ? x2 : 1)),
      Number.isFinite(y2) ? Math.max(-1, Math.min(2.2, y2)) : 1,
    ];
  }
  if (typeof easing === 'string' && easing in NAMED_BEZIERS) {
    return NAMED_BEZIERS[easing as Exclude<EdlNamedEasing, 'hold'>];
  }
  return NAMED_BEZIERS['ease-in-out'];
}

function cubicSample(u: number, p1: number, p2: number): number {
  const inv = 1 - u;
  return 3 * inv * inv * u * p1 + 3 * inv * u * u * p2 + u * u * u;
}

function cubicDerivative(u: number, p1: number, p2: number): number {
  const inv = 1 - u;
  return 3 * inv * inv * p1 + 6 * inv * u * (p2 - p1) + 3 * u * u * (1 - p2);
}

/**
 * Evaluates a CSS/After-Effects cubic-bezier(x1, y1, x2, y2) curve at progress `t` in [0, 1].
 * Supports overshoot/elastic y control points outside [0, 1].
 */
export function evaluateCubicBezier(
  t: number,
  x1: number,
  y1: number,
  x2: number,
  y2: number,
): number {
  if (!Number.isFinite(t)) return 0;
  if (t <= 0) return 0;
  if (t >= 1) return 1;
  if (Math.abs(x1 - y1) < 1e-6 && Math.abs(x2 - y2) < 1e-6) {
    return t;
  }
  const cx1 = Math.max(0, Math.min(1, x1));
  const cx2 = Math.max(0, Math.min(1, x2));
  let u = t;
  // Newton-Raphson iterations with bisection safety
  for (let i = 0; i < 6; i += 1) {
    const xErr = cubicSample(u, cx1, cx2) - t;
    if (Math.abs(xErr) < 1e-6) {
      return cubicSample(u, y1, y2);
    }
    const dx = cubicDerivative(u, cx1, cx2);
    if (Math.abs(dx) < 1e-6) break;
    u -= xErr / dx;
  }
  let lo = 0;
  let hi = 1;
  u = t;
  for (let i = 0; i < 12; i += 1) {
    const x = cubicSample(u, cx1, cx2);
    if (Math.abs(x - t) < 1e-6) break;
    if (x < t) lo = u;
    else hi = u;
    u = 0.5 * (lo + hi);
  }
  return cubicSample(u, y1, y2);
}

export function evaluateKeyframeTrackAtSec(
  track: readonly EdlPropertyKeyframe[] | undefined,
  timeSec: number,
  defaultValue: number,
): number {
  if (!Array.isArray(track) || track.length === 0) {
    return defaultValue;
  }
  const sorted = track
    .filter((k) => k && Number.isFinite(k.timeSec) && Number.isFinite(k.value))
    .slice()
    .sort((a, b) => a.timeSec - b.timeSec);
  if (sorted.length === 0) {
    return defaultValue;
  }
  const t = Number.isFinite(timeSec) ? timeSec : 0;
  const first = sorted[0];
  if (t <= first.timeSec) return first.value;
  const last = sorted[sorted.length - 1];
  if (t >= last.timeSec) return last.value;

  for (let i = 0; i < sorted.length - 1; i += 1) {
    const k0 = sorted[i];
    const k1 = sorted[i + 1];
    if (t >= k0.timeSec && t <= k1.timeSec) {
      const dt = k1.timeSec - k0.timeSec;
      if (dt <= 0.0001) return k1.value;
      const resolved = resolveNamedBezier(k1.easing ?? k0.easing);
      if (resolved === 'hold') {
        return k0.value;
      }
      const p = (t - k0.timeSec) / dt;
      const eased = evaluateCubicBezier(p, resolved[0], resolved[1], resolved[2], resolved[3]);
      return k0.value + (k1.value - k0.value) * eased;
    }
  }
  return defaultValue;
}

function resolvePositionTrackScale(
  track: readonly EdlPropertyKeyframe[] | undefined,
  explicitUnit: 'normalized' | 'px' | undefined,
  safeUnit: number,
): number {
  if (explicitUnit === 'px') return 1;
  if (explicitUnit === 'normalized') return safeUnit;
  if (!Array.isArray(track) || track.length === 0) return safeUnit;
  let maxAbs = 0;
  for (let i = 0; i < track.length; i += 1) {
    const v = track[i]?.value;
    if (typeof v === 'number' && Number.isFinite(v)) {
      const a = Math.abs(v);
      if (a > maxAbs) maxAbs = a;
    }
  }
  return maxAbs <= 1.5 ? safeUnit : 1;
}

/**
 * Evaluates all per-property camera keyframe tracks at `timeSec`.
 * `x` and `y` unit is determined once per track (explicit `tracks.unit` or max keyframe magnitude <= 1.5),
 * preventing any sudden jump when pixel animations cross 1.5.
 */
export function evaluateCameraKeyframesAtSec(
  tracks: EdlKeyframeTracks | undefined,
  timeSec: number,
  baseUnit = 1080,
): EvaluatedCameraKeyframes {
  if (!tracks) {
    return {
      offsetX: 0,
      offsetY: 0,
      scale: 1,
      rotateDeg: 0,
      opacity: 1,
      exposure: 1,
      hasKeyframes: false,
    };
  }
  const hasAny =
    Boolean(tracks.x?.length) ||
    Boolean(tracks.y?.length) ||
    Boolean(tracks.scale?.length) ||
    Boolean(tracks.rotate?.length) ||
    Boolean(tracks.opacity?.length) ||
    Boolean(tracks.exposure?.length);
  if (!hasAny) {
    return {
      offsetX: 0,
      offsetY: 0,
      scale: 1,
      rotateDeg: 0,
      opacity: 1,
      exposure: 1,
      hasKeyframes: false,
    };
  }
  const rawX = evaluateKeyframeTrackAtSec(tracks.x, timeSec, 0);
  const rawY = evaluateKeyframeTrackAtSec(tracks.y, timeSec, 0);
  const safeUnit = Math.max(100, baseUnit || 1080);
  const xScale = resolvePositionTrackScale(tracks.x, tracks.unit, safeUnit);
  const yScale = resolvePositionTrackScale(tracks.y, tracks.unit, safeUnit);
  const offsetX = rawX * xScale;
  const offsetY = rawY * yScale;
  const scale = Math.max(0.25, Math.min(4, evaluateKeyframeTrackAtSec(tracks.scale, timeSec, 1)));
  const rotateDeg = evaluateKeyframeTrackAtSec(tracks.rotate, timeSec, 0);
  const opacity = Math.max(0, Math.min(1, evaluateKeyframeTrackAtSec(tracks.opacity, timeSec, 1)));
  const exposure = Math.max(0.35, Math.min(2.2, evaluateKeyframeTrackAtSec(tracks.exposure, timeSec, 1)));
  return {
    offsetX,
    offsetY,
    scale,
    rotateDeg,
    opacity,
    exposure,
    hasKeyframes: true,
  };
}
