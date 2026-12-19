import { noise2D } from '@remotion/noise';
import { interpolate } from 'remotion';
import type { WordCaptionCue } from './captions';
import { resolveEffectiveDirectorProfile, type DirectorProfileOverride } from './director';
import type { VideoGenreProfile, VideoLayoutMode } from './types';

export interface EdlReframeKeyframe {
  timeSec: number;
  focusX: number;
  focusY: number;
  confidence?: number;
}

export interface EdlReframe {
  focusX: number;
  focusY: number;
  zoom?: number;
  objectFit?: 'cover' | 'contain';
  keyframes?: EdlReframeKeyframe[];
}

export type EdlSegmentTransition =
  | 'cut'
  | 'fade'
  | 'wipe-left'
  | 'slide-up'
  | 'zoom-punch';

export interface EdlClipSegment {
  id: string;
  sourcePath: string;
  proxyPath?: string;
  trimBeforeSec: number;
  durationSec: number;
  playbackRate?: number;
  volume?: number;
  muted?: boolean;
  reframe?: EdlReframe;
  label?: string;
  transition?: EdlSegmentTransition;
  transitionDurationSec?: number;
}

export interface EdlZoomEvent {
  id: string;
  fromSec: number;
  durationSec: number;
  scale: number;
  shakeIntensity?: number;
  easing?: 'snap' | 'smooth';
}

export interface EdlSfxEvent {
  id: string;
  fromSec: number;
  durationSec?: number;
  src: string;
  volume?: number;
}

export interface EdlCalloutEvent {
  id: string;
  fromSec: number;
  durationSec: number;
  text: string;
  badge?: string;
  position?: 'top' | 'center' | 'bottom';
  accentHex?: string;
}

export type RoughAnnotationKind =
  | 'circle'
  | 'ellipse'
  | 'underline'
  | 'box'
  | 'highlight'
  | 'arrow';

export interface EdlAnnotationEvent {
  id: string;
  kind: RoughAnnotationKind;
  fromSec: number;
  durationSec: number;
  x: number;
  y: number;
  width: number;
  height: number;
  color?: string;
  strokeWidth?: number;
  roughness?: number;
  seed?: number;
  label?: string;
}

export type BuiltinStickerPreset =
  | 'fire'
  | 'check'
  | 'alert'
  | 'laugh'
  | 'sparkle'
  | 'arrow-up'
  | 'star'
  | 'mindblown';

export interface EdlStickerEvent {
  id: string;
  fromSec: number;
  durationSec: number;
  x: number;
  y: number;
  size?: number;
  src?: string;
  animationData?: Record<string, unknown>;
  preset?: BuiltinStickerPreset;
  label?: string;
  color?: string;
  rotationDeg?: number;
  loop?: boolean;
  playbackRate?: number;
}

export interface EdlGenreEffects {
  flashOnZoom?: boolean;
  letterbox?: boolean;
}

export interface EdlColorGrade {
  contrast?: number;
  saturate?: number;
  brightness?: number;
  tintHex?: string;
  tintOpacity?: number;
  vignette?: number;
  /** True when contrast/saturate/brightness were already baked via FFmpeg cut_clip. */
  baked?: boolean;
}

export type EdlCutawayKind =
  | 'steps'
  | 'stat'
  | 'compare'
  | 'quote'
  | 'bar-chart'
  | 'custom';

export type EdlCutawayTransition = 'cut' | 'fade' | 'wipe' | 'slide' | 'zoom';

export interface EdlCutawayItem {
  badge?: string;
  title: string;
  subtitle?: string;
  value?: number;
  valueLabel?: string;
  accentHex?: string;
}

export interface EdlCutawayScene {
  id: string;
  kind: EdlCutawayKind;
  fromSec: number;
  durationSec: number;
  eyebrow?: string;
  title?: string;
  subtitle?: string;
  leftLabel?: string;
  leftTitle?: string;
  rightLabel?: string;
  rightTitle?: string;
  source?: string;
  items?: EdlCutawayItem[];
  accentHex?: string;
  secondaryHex?: string;
  backgroundHex?: string;
  customKey?: string;
  transition?: EdlCutawayTransition;
}

export type EdlKineticTitleLayout =
  | 'hero-stat'
  | 'split'
  | 'slam'
  | 'lower-third'
  | 'chapter';

export interface EdlKineticTitle {
  id: string;
  fromSec: number;
  durationSec: number;
  layout: EdlKineticTitleLayout;
  primaryText: string;
  secondaryText?: string;
  eyebrow?: string;
  accentHex?: string;
  position?: 'top' | 'center' | 'bottom';
  scale?: number;
}

export type EdlBeatEffectKind =
  | 'mood-tint'
  | 'flash-cut'
  | 'vignette-pulse'
  | 'bars-snap';

export interface EdlBeatEffect {
  id: string;
  fromSec: number;
  durationSec: number;
  kind: EdlBeatEffectKind;
  colorHex?: string;
  intensity?: number;
}

export interface EdlClipSpec {
  id: string;
  title: string;
  hookScore?: number;
  hookReason?: string;
  genreProfile?: VideoGenreProfile;
  layoutMode?: VideoLayoutMode;
  directorOverride?: DirectorProfileOverride;
  captions?: WordCaptionCue[];
  segments: EdlClipSegment[];
  zoomEvents?: EdlZoomEvent[];
  sfxEvents?: EdlSfxEvent[];
  callouts?: EdlCalloutEvent[];
  annotations?: EdlAnnotationEvent[];
  stickers?: EdlStickerEvent[];
  cutaways?: EdlCutawayScene[];
  kineticTitles?: EdlKineticTitle[];
  beatEffects?: EdlBeatEffect[];
  colorGrade?: EdlColorGrade;
  showProgressBar?: boolean;
  genreEffects?: EdlGenreEffects;
}

export interface EdlDocument {
  version: 1;
  sourceRemotePath?: string;
  fps: number;
  activeClipId: string;
  sceneCutsSec?: number[];
  clips: EdlClipSpec[];
}

export interface ResolvedEdlSegment {
  segment: EdlClipSegment;
  index: number;
  fromFrame: number;
  durationInFrames: number;
  trimBeforeFrames: number;
  playbackRate: number;
}

export interface EdlCameraState {
  scale: number;
  offsetX: number;
  offsetY: number;
  rotateDeg: number;
}

export const DEFAULT_EDL: EdlDocument = {
  version: 1,
  fps: 30,
  activeClipId: 'clip-1',
  clips: [],
};

export function getActiveEdlClip(
  doc: EdlDocument,
  clipId?: string,
): EdlClipSpec | null {
  if (!doc || !Array.isArray(doc.clips) || doc.clips.length === 0) {
    return null;
  }
  const targetId = (clipId ?? doc.activeClipId).trim();
  if (targetId.length > 0) {
    const matched = doc.clips.find((c) => c.id === targetId);
    if (matched) {
      return matched;
    }
  }
  return doc.clips[0] ?? null;
}

export function getEdlSegmentTimeline(
  clip: EdlClipSpec | null,
  fps: number,
): ResolvedEdlSegment[] {
  if (!clip || !Array.isArray(clip.segments) || clip.segments.length === 0) {
    return [];
  }
  const safeFps = Math.max(1, Math.round(fps || 30));
  const resolved: ResolvedEdlSegment[] = [];
  let cursor = 0;
  for (let i = 0; i < clip.segments.length; i += 1) {
    const segment = clip.segments[i];
    if (!segment || !segment.sourcePath || !segment.sourcePath.trim()) {
      continue;
    }
    const rawDurSec = Number.isFinite(segment.durationSec) ? segment.durationSec : 0;
    const rawRate =
      segment.playbackRate !== undefined && Number.isFinite(segment.playbackRate)
        ? segment.playbackRate
        : 1;
    const playbackRate = Math.max(0.25, Math.min(4, rawRate));
    const effectiveDurSec = rawDurSec / playbackRate;
    const durationInFrames = Math.max(1, Math.round(effectiveDurSec * safeFps));
    if (rawDurSec <= 0.02) {
      continue;
    }
    const trimBeforeSec = Number.isFinite(segment.trimBeforeSec)
      ? Math.max(0, segment.trimBeforeSec)
      : 0;
    const trimBeforeFrames = Math.max(0, Math.round(trimBeforeSec * safeFps));
    resolved.push({
      segment,
      index: i,
      fromFrame: cursor,
      durationInFrames,
      trimBeforeFrames,
      playbackRate,
    });
    cursor += durationInFrames;
  }
  return resolved;
}

export function getEdlTotalFrames(
  clip: EdlClipSpec | null,
  fps: number,
  fallbackFrames = 30,
): number {
  const timeline = getEdlSegmentTimeline(clip, fps);
  if (timeline.length === 0) {
    return Math.max(1, Math.round(fallbackFrames));
  }
  const last = timeline[timeline.length - 1];
  return Math.max(1, last.fromFrame + last.durationInFrames);
}

export function computeEdlCameraState(
  clip: EdlClipSpec | null,
  frame: number,
  fps: number,
  totalFrames: number,
  baseUnit: number,
  activeSegmentZoom = 1,
): EdlCameraState {
  const safeFps = Math.max(1, fps || 30);
  const safeTotal = Math.max(1, totalFrames);
  const clampedFrame = Math.max(0, Math.min(safeTotal, frame));
  const profile = resolveEffectiveDirectorProfile(clip?.genreProfile, clip?.directorOverride);

  const pushScale = interpolate(
    clampedFrame,
    [0, safeTotal],
    [profile.cameraPushStart, profile.cameraPushEnd],
    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
  );

  const segZoom =
    Number.isFinite(activeSegmentZoom) && activeSegmentZoom > 0.2
      ? Math.min(3, activeSegmentZoom)
      : 1;

  let zoomBoost = 1;
  let shakeAmount = 0;

  const events = clip?.zoomEvents ?? [];
  for (let i = 0; i < events.length; i += 1) {
    const ev = events[i];
    if (!ev) continue;
    const startF = Math.max(0, Math.round(ev.fromSec * safeFps));
    const durF = Math.max(2, Math.round(ev.durationSec * safeFps));
    const endF = startF + durF;
    if (clampedFrame < startF || clampedFrame > endF) continue;

    const targetScale =
      Number.isFinite(ev.scale) && ev.scale > 0.5 ? Math.min(2.5, ev.scale) : profile.punchInScale;
    const local = clampedFrame - startF;
    const isSnap = ev.easing !== 'smooth';
    const rampIn = isSnap
      ? Math.max(0.5, Math.min(3, durF * 0.25))
      : Math.max(0.5, Math.min(12, durF * 0.25));
    const rampOut = isSnap
      ? Math.max(0.5, Math.min(4, durF * 0.3))
      : Math.max(0.5, Math.min(14, durF * 0.28));
    const holdEnd = Math.max(rampIn + 0.01, durF - rampOut);

    const envelope = interpolate(
      local,
      [0, rampIn, holdEnd, durF],
      [0, 1, 1, 0],
      { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
    );
    const evScale = 1 + (targetScale - 1) * envelope;
    if (Math.abs(evScale - 1) > Math.abs(zoomBoost - 1)) {
      zoomBoost = evScale;
    }

    const rawShake =
      ev.shakeIntensity !== undefined && Number.isFinite(ev.shakeIntensity)
        ? Math.max(0, Math.min(1, ev.shakeIntensity))
        : 0;
    if (rawShake > 0) {
      const decay = interpolate(local, [0, Math.min(8, durF)], [1, 0], {
        extrapolateLeft: 'clamp',
        extrapolateRight: 'clamp',
      });
      shakeAmount = Math.max(shakeAmount, rawShake * decay);
    }
  }

  let offsetX = 0;
  let offsetY = 0;
  let rotateDeg = 0;
  if (shakeAmount > 0.001) {
    const t = clampedFrame * 0.45;
    const maxPx = Math.max(4, baseUnit * 0.018) * shakeAmount;
    offsetX = noise2D('edl-shake-x', t, 0) * maxPx;
    offsetY = noise2D('edl-shake-y', 0, t) * maxPx;
    rotateDeg = noise2D('edl-shake-r', t * 0.7, 1.3) * 1.8 * shakeAmount;
  }

  return {
    scale: pushScale * segZoom * zoomBoost,
    offsetX,
    offsetY,
    rotateDeg,
  };
}

const clampUnit = (value: number, fallback: number): number =>
  Number.isFinite(value) ? Math.max(0, Math.min(1, value)) : fallback;

export function resolveEdlReframeFocus(
  reframe: EdlReframe | undefined,
  localTimeSec: number,
): { focusX: number; focusY: number } {
  const baseX = clampUnit(reframe?.focusX ?? 0.5, 0.5);
  const baseY = clampUnit(reframe?.focusY ?? 0.5, 0.5);
  const keyframes = reframe?.keyframes;
  if (!Array.isArray(keyframes) || keyframes.length === 0) {
    return { focusX: baseX, focusY: baseY };
  }
  const t = Number.isFinite(localTimeSec) ? localTimeSec : 0;
  const first = keyframes[0];
  if (!first) {
    return { focusX: baseX, focusY: baseY };
  }
  if (keyframes.length === 1 || t <= first.timeSec) {
    return {
      focusX: clampUnit(first.focusX, baseX),
      focusY: clampUnit(first.focusY, baseY),
    };
  }
  const last = keyframes[keyframes.length - 1];
  if (last && t >= last.timeSec) {
    return {
      focusX: clampUnit(last.focusX, baseX),
      focusY: clampUnit(last.focusY, baseY),
    };
  }
  for (let i = 0; i < keyframes.length - 1; i += 1) {
    const k0 = keyframes[i];
    const k1 = keyframes[i + 1];
    if (!k0 || !k1) continue;
    if (t >= k0.timeSec && t <= k1.timeSec) {
      const dt = k1.timeSec - k0.timeSec;
      if (dt <= 0.005) {
        return {
          focusX: clampUnit(k1.focusX, baseX),
          focusY: clampUnit(k1.focusY, baseY),
        };
      }
      const ratio = Math.max(0, Math.min(1, (t - k0.timeSec) / dt));
      const x0 = clampUnit(k0.focusX, baseX);
      const y0 = clampUnit(k0.focusY, baseY);
      const x1 = clampUnit(k1.focusX, baseX);
      const y1 = clampUnit(k1.focusY, baseY);
      return {
        focusX: x0 + (x1 - x0) * ratio,
        focusY: y0 + (y1 - y0) * ratio,
      };
    }
  }
  return { focusX: baseX, focusY: baseY };
}

export function getEdlFps(doc: EdlDocument | null | undefined, fallbackFps = 30): number {
  const raw = doc?.fps;
  if (typeof raw === 'number' && Number.isFinite(raw) && raw >= 10 && raw <= 120) {
    return Math.round(raw);
  }
  return Math.max(1, Math.round(fallbackFps));
}

export function hasEdlClipProxy(clip: EdlClipSpec | null | undefined): boolean {
  if (!clip || !Array.isArray(clip.segments)) {
    return false;
  }
  return clip.segments.some(
    (seg) => typeof seg?.proxyPath === 'string' && seg.proxyPath.trim().length > 0,
  );
}

export function sortEdlClipsByHook(clips: readonly EdlClipSpec[] | null | undefined): EdlClipSpec[] {
  if (!Array.isArray(clips) || clips.length === 0) {
    return [];
  }
  const hasAnyScore = clips.some(
    (c) => typeof c?.hookScore === 'number' && Number.isFinite(c.hookScore),
  );
  if (!hasAnyScore) {
    return [...clips];
  }
  return clips
    .map((clip, idx) => ({ clip, idx }))
    .sort((a, b) => {
      const sa =
        typeof a.clip.hookScore === 'number' && Number.isFinite(a.clip.hookScore)
          ? a.clip.hookScore
          : -1;
      const sb =
        typeof b.clip.hookScore === 'number' && Number.isFinite(b.clip.hookScore)
          ? b.clip.hookScore
          : -1;
      if (sb !== sa) return sb - sa;
      return a.idx - b.idx;
    })
    .map((entry) => entry.clip);
}

/**
 * Returns a CPU-safe CSS filter string for subtle video color grading (strictly
 * contrast/saturate/brightness — never blur or heavy shaders).
 */
export function resolveColorGradeFilter(grade?: EdlColorGrade): string | undefined {
  if (!grade || grade.baked) return undefined;
  const parts: string[] = [];
  if (typeof grade.contrast === 'number' && Number.isFinite(grade.contrast) && Math.abs(grade.contrast - 1) > 0.01) {
    parts.push(`contrast(${Math.max(0.5, Math.min(1.8, grade.contrast)).toFixed(2)})`);
  }
  if (typeof grade.saturate === 'number' && Number.isFinite(grade.saturate) && Math.abs(grade.saturate - 1) > 0.01) {
    parts.push(`saturate(${Math.max(0, Math.min(2.2, grade.saturate)).toFixed(2)})`);
  }
  if (typeof grade.brightness === 'number' && Number.isFinite(grade.brightness) && Math.abs(grade.brightness - 1) > 0.01) {
    parts.push(`brightness(${Math.max(0.5, Math.min(1.6, grade.brightness)).toFixed(2)})`);
  }
  return parts.length > 0 ? parts.join(' ') : undefined;
}

export interface SegmentTransitionVisual {
  opacity: number;
  transform: string;
  clipPath?: string;
}

export function resolveSegmentTransitionVisual(
  transition: EdlSegmentTransition | undefined,
  localFrame: number,
  durationInFrames: number,
  fps: number,
  transitionDurationSec = 0.28,
): SegmentTransitionVisual {
  const kind = transition ?? 'cut';
  if (kind === 'cut' || durationInFrames <= 2) {
    return { opacity: 1, transform: 'none' };
  }
  const safeFps = Math.max(1, fps || 30);
  const trFrames = Math.max(2, Math.min(Math.floor(durationInFrames * 0.45), Math.round(transitionDurationSec * safeFps)));
  const p = interpolate(localFrame, [0, trFrames], [0, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  switch (kind) {
    case 'fade':
      return { opacity: p, transform: 'none' };
    case 'wipe-left':
      return {
        opacity: 1,
        transform: 'none',
        clipPath: `inset(0 ${((1 - p) * 100).toFixed(1)}% 0 0)`,
      };
    case 'slide-up':
      return {
        opacity: 0.3 + 0.7 * p,
        transform: `translateY(${((1 - p) * 6).toFixed(2)}%)`,
      };
    case 'zoom-punch':
      return {
        opacity: Math.min(1, p * 1.4),
        transform: `scale(${(1.12 - 0.12 * p).toFixed(3)})`,
      };
    default:
      return { opacity: 1, transform: 'none' };
  }
}

export interface CutawayEnvelopeVisual {
  opacity: number;
  transform: string;
  clipPath?: string;
}

export function resolveCutawayEnvelope(
  transition: EdlCutawayTransition | undefined,
  localFrame: number,
  durationInFrames: number,
): CutawayEnvelopeVisual {
  const kind = transition ?? 'fade';
  if (kind === 'cut' || durationInFrames <= 4) {
    return { opacity: 1, transform: 'none' };
  }
  const inFrames = Math.max(2, Math.min(8, Math.floor(durationInFrames * 0.2)));
  const outFrames = Math.max(2, Math.min(7, Math.floor(durationInFrames * 0.18)));
  const enter = interpolate(localFrame, [0, inFrames], [0, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const exit = interpolate(
    localFrame,
    [Math.max(inFrames + 0.01, durationInFrames - outFrames), Math.max(inFrames + 0.02, durationInFrames)],
    [1, 0],
    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
  );
  const alpha = Math.min(enter, exit);
  switch (kind) {
    case 'wipe':
      return {
        opacity: exit,
        transform: 'none',
        clipPath: `inset(0 ${((1 - enter) * 100).toFixed(1)}% 0 0)`,
      };
    case 'slide':
      return {
        opacity: alpha,
        transform: `translateY(${((1 - enter) * 5 - (1 - exit) * 3).toFixed(2)}%)`,
      };
    case 'zoom':
      return {
        opacity: alpha,
        transform: `scale(${(0.92 + 0.08 * enter).toFixed(3)})`,
      };
    case 'fade':
    default:
      return { opacity: alpha, transform: 'none' };
  }
}
