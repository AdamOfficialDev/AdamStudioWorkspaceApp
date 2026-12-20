import { noise2D } from '@remotion/noise';
import { interpolate } from 'remotion';
import type { WordCaptionCue } from './captions';
import { resolveEffectiveDirectorProfile, type DirectorProfileOverride } from './director';
import type { AspectPreset, VideoGenreProfile, VideoLayoutMode } from './types';

export interface EdlFaceBox {
  x: number;
  y: number;
  w: number;
  h: number;
}

export type EdlWideShotLayout = 'auto' | 'contain' | 'grid-2' | 'grid-3';

export interface EdlReframeKeyframe {
  timeSec: number;
  focusX: number;
  focusY: number;
  confidence?: number;
  faceCount?: number;
  faces?: EdlFaceBox[];
}

export interface EdlObjectFitRange {
  startSec: number;
  endSec: number;
  objectFit?: 'cover' | 'contain';
  layout?: 'contain' | 'grid-2' | 'grid-3';
  maxFaceCount?: number;
}

export interface EdlReframe {
  focusX: number;
  focusY: number;
  zoom?: number;
  objectFit?: 'cover' | 'contain';
  /** Automatically switches between 'grid-2'/'grid-3'/'contain' (multi-speaker wide-shot) and 'cover' (close-up). Defaults to true when wideShotRanges or faceCount keyframes exist. */
  autoObjectFit?: boolean;
  /** Preferred layout when multiple speakers share the frame ('auto' picks grid-3 for 3+, grid-2 for 2 when face boxes exist, else 'contain'). */
  wideShotLayout?: EdlWideShotLayout;
  wideShotRanges?: EdlObjectFitRange[];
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

export type EdlVideoEffectKind =
  | 'black-and-white'
  | 'bw-dramatic'
  | 'bw-to-color-reveal'
  | 'freeze-reaction'
  | 'sepia-flashback'
  | 'warm-nostalgia'
  | 'red-alert'
  | 'tension-pulse'
  | 'glitch-snap';

export interface EdlVideoEffect {
  id: string;
  fromSec: number;
  durationSec: number;
  kind: EdlVideoEffectKind;
  intensity?: number;
  freezeAtSec?: number;
  label?: string;
  colorHex?: string;
}

export type EdlIntroHookStyle =
  | 'headline-slam'
  | 'breaking-ticker'
  | 'question-card'
  | 'minimal-badge';

export interface EdlIntroHook {
  enabled?: boolean;
  style?: EdlIntroHookStyle;
  durationSec?: number;
  eyebrow?: string;
  title: string;
  subtitle?: string;
  accentHex?: string;
}

export type EdlOutroCtaStyle =
  | 'official-ai-card'
  | 'minimal-banner'
  | 'subscribe-pill';

export interface EdlOutroCta {
  enabled?: boolean;
  style?: EdlOutroCtaStyle;
  durationSec?: number;
  /** Defaults to '@adamofficialai' when rendered if omitted. */
  handle?: string;
  headline?: string;
  subtext?: string;
  badge?: string;
  accentHex?: string;
  secondaryHex?: string;
  sfxSrc?: string;
}

export interface EdlClipSpec {
  id: string;
  title: string;
  hookScore?: number;
  hookReason?: string;
  genreProfile?: VideoGenreProfile;
  layoutMode?: VideoLayoutMode;
  aspect?: AspectPreset;
  directorOverride?: DirectorProfileOverride;
  captionTimebase?: 'output' | 'source';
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
  videoEffects?: EdlVideoEffect[];
  introHook?: EdlIntroHook;
  outroCta?: EdlOutroCta;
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

export function resolveEdlClipAspect(
  clip: EdlClipSpec | null | undefined,
  fallbackAspect?: AspectPreset,
): AspectPreset {
  return clip?.aspect ?? fallbackAspect ?? '9:16';
}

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

export function resolveEdlCaptionTimeMs(
  timeline: readonly ResolvedEdlSegment[],
  frame: number,
  fps: number,
  timebase: 'output' | 'source' = 'output',
): number {
  const safeFps = Math.max(1, fps || 30);
  const clampedFrame = Math.max(0, frame);
  if (timebase !== 'source' || timeline.length === 0) {
    return (clampedFrame / safeFps) * 1000;
  }
  const active = timeline.find(
    (item) => clampedFrame >= item.fromFrame && clampedFrame < item.fromFrame + item.durationInFrames,
  );
  if (!active) {
    return (clampedFrame / safeFps) * 1000;
  }
  const localFrames = Math.max(0, clampedFrame - active.fromFrame);
  const trimBeforeSec = Math.max(0, active.segment.trimBeforeSec || 0);
  const sourceSec = trimBeforeSec + (localFrames / safeFps) * active.playbackRate;
  return Math.max(0, sourceSec * 1000);
}

export interface ResolvedEdlOutroTiming {
  enabled: boolean;
  fromFrame: number;
  durationInFrames: number;
}

export function getEdlContentFrames(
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

export function getEdlOutroTiming(
  clip: EdlClipSpec | null,
  fps: number,
): ResolvedEdlOutroTiming {
  const safeFps = Math.max(1, Math.round(fps || 30));
  const timeline = getEdlSegmentTimeline(clip, safeFps);
  const contentFrames = timeline.length === 0
    ? 0
    : Math.max(1, timeline[timeline.length - 1].fromFrame + timeline[timeline.length - 1].durationInFrames);
  const outro = clip?.outroCta;
  if (!outro || outro.enabled === false || contentFrames <= 0) {
    return { enabled: false, fromFrame: contentFrames, durationInFrames: 0 };
  }
  const rawSec =
    typeof outro.durationSec === 'number' && Number.isFinite(outro.durationSec)
      ? outro.durationSec
      : 2.4;
  const clampedSec = Math.max(1.2, Math.min(6.0, rawSec));
  return {
    enabled: true,
    fromFrame: contentFrames,
    durationInFrames: Math.max(12, Math.round(clampedSec * safeFps)),
  };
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
  const contentFrames = getEdlContentFrames(clip, fps, fallbackFrames);
  const outro = getEdlOutroTiming(clip, fps);
  return Math.max(1, contentFrames + outro.durationInFrames);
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

export function resolveEdlReframeObjectFit(
  reframe: EdlReframe | undefined,
  localTimeSec: number,
): 'cover' | 'contain' {
  const fallback: 'cover' | 'contain' = reframe?.objectFit === 'contain' ? 'contain' : 'cover';
  if (!reframe || reframe.autoObjectFit === false) {
    return fallback;
  }
  const t = Number.isFinite(localTimeSec) ? localTimeSec : 0;
  const ranges = reframe.wideShotRanges;
  if (Array.isArray(ranges) && ranges.length > 0) {
    for (let i = 0; i < ranges.length; i += 1) {
      const r = ranges[i];
      if (!r || !Number.isFinite(r.startSec) || !Number.isFinite(r.endSec)) continue;
      if (t >= r.startSec && t <= r.endSec) {
        return r.objectFit === 'cover' ? 'cover' : 'contain';
      }
    }
    return 'cover';
  }
  const keyframes = reframe.keyframes;
  if (Array.isArray(keyframes) && keyframes.some((k) => typeof k?.faceCount === 'number' && Number.isFinite(k.faceCount))) {
    let activeFaceCount: number | null = null;
    for (let i = 0; i < keyframes.length; i += 1) {
      const kf = keyframes[i];
      if (!kf || !Number.isFinite(kf.timeSec)) continue;
      if (kf.timeSec <= t) {
        if (typeof kf.faceCount === 'number' && Number.isFinite(kf.faceCount)) {
          activeFaceCount = kf.faceCount;
        }
      } else {
        break;
      }
    }
    if (activeFaceCount !== null) {
      return activeFaceCount >= 2 ? 'contain' : fallback;
    }
  }
  return fallback;
}

export function resolveEdlWideShotFaces(
  reframe: EdlReframe | undefined,
  localTimeSec: number,
): EdlFaceBox[] {
  const keyframes = reframe?.keyframes;
  if (!Array.isArray(keyframes) || keyframes.length === 0) {
    return [];
  }
  const t = Number.isFinite(localTimeSec) ? localTimeSec : 0;
  let chosen: EdlFaceBox[] = [];
  for (let i = 0; i < keyframes.length; i += 1) {
    const kf = keyframes[i];
    if (!kf || !Number.isFinite(kf.timeSec)) continue;
    if (kf.timeSec <= t) {
      if (Array.isArray(kf.faces) && kf.faces.length > 0) {
        chosen = kf.faces;
      }
    } else {
      break;
    }
  }
  if (chosen.length === 0) {
    const firstWithFaces = keyframes.find((k) => Array.isArray(k?.faces) && k.faces.length >= 2);
    if (firstWithFaces?.faces) {
      chosen = firstWithFaces.faces;
    }
  }
  return chosen
    .filter(
      (f) =>
        f &&
        Number.isFinite(f.x) &&
        Number.isFinite(f.y) &&
        Number.isFinite(f.w) &&
        Number.isFinite(f.h) &&
        f.w > 0.01 &&
        f.h > 0.01,
    )
    .slice(0, 4)
    .map((f) => ({
      x: Math.max(0, Math.min(1, f.x)),
      y: Math.max(0, Math.min(1, f.y)),
      w: Math.max(0.02, Math.min(1, f.w)),
      h: Math.max(0.02, Math.min(1, f.h)),
    }))
    .sort((a, b) => a.x + a.w * 0.5 - (b.x + b.w * 0.5));
}

function resolveGridOrContain(
  preferred: EdlWideShotLayout | undefined,
  faceBoxes: readonly EdlFaceBox[],
  maxFaceCount: number,
): 'contain' | 'grid-2' | 'grid-3' {
  if (preferred === 'contain') return 'contain';
  if (preferred === 'grid-3') {
    return faceBoxes.length >= 3 ? 'grid-3' : faceBoxes.length >= 2 ? 'grid-2' : 'contain';
  }
  if (preferred === 'grid-2') {
    return faceBoxes.length >= 2 ? 'grid-2' : 'contain';
  }
  // 'auto': pick split camera grid when speaker face boxes are tracked, else branded contain stage
  if (faceBoxes.length >= 3 || (maxFaceCount >= 3 && faceBoxes.length >= 3)) {
    return 'grid-3';
  }
  if (faceBoxes.length >= 2) {
    return 'grid-2';
  }
  return 'contain';
}

export function resolveEdlWideShotLayout(
  reframe: EdlReframe | undefined,
  localTimeSec: number,
): 'cover' | 'contain' | 'grid-2' | 'grid-3' {
  const fallback: 'cover' | 'contain' = reframe?.objectFit === 'contain' ? 'contain' : 'cover';
  if (!reframe) return 'cover';
  const t = Number.isFinite(localTimeSec) ? localTimeSec : 0;
  const faces = resolveEdlWideShotFaces(reframe, t);

  if (reframe.autoObjectFit === false) {
    if (reframe.wideShotLayout === 'grid-2' || reframe.wideShotLayout === 'grid-3') {
      return resolveGridOrContain(reframe.wideShotLayout, faces, faces.length);
    }
    return fallback;
  }

  const ranges = reframe.wideShotRanges;
  if (Array.isArray(ranges) && ranges.length > 0) {
    for (let i = 0; i < ranges.length; i += 1) {
      const r = ranges[i];
      if (!r || !Number.isFinite(r.startSec) || !Number.isFinite(r.endSec)) continue;
      if (t >= r.startSec && t <= r.endSec) {
        if (r.objectFit === 'cover') return 'cover';
        const requested = r.layout ?? reframe.wideShotLayout ?? 'auto';
        const maxCount = Math.max(faces.length, r.maxFaceCount ?? 0);
        return resolveGridOrContain(requested, faces, maxCount);
      }
    }
    // Single-speaker close-ups outside wide-shot ranges always fill the canvas
    return 'cover';
  }

  const keyframes = reframe.keyframes;
  if (
    Array.isArray(keyframes) &&
    keyframes.some((k) => typeof k?.faceCount === 'number' && Number.isFinite(k.faceCount))
  ) {
    let activeFaceCount: number | null = null;
    for (let i = 0; i < keyframes.length; i += 1) {
      const kf = keyframes[i];
      if (!kf || !Number.isFinite(kf.timeSec)) continue;
      if (kf.timeSec <= t) {
        if (typeof kf.faceCount === 'number' && Number.isFinite(kf.faceCount)) {
          activeFaceCount = kf.faceCount;
        }
      } else {
        break;
      }
    }
    if (activeFaceCount !== null) {
      if (activeFaceCount >= 2) {
        return resolveGridOrContain(reframe.wideShotLayout ?? 'auto', faces, activeFaceCount);
      }
      return 'cover';
    }
  }
  return fallback;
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

export function combineCssFilters(
  ...filters: Array<string | undefined | null>
): string | undefined {
  const valid = filters
    .map((f) => (typeof f === 'string' ? f.trim() : ''))
    .filter((f) => f.length > 0);
  return valid.length > 0 ? valid.join(' ') : undefined;
}

export interface ResolvedEdlVideoEffectState {
  filterCss?: string;
  cameraScaleBoost: number;
  offsetX: number;
  activeEffect: EdlVideoEffect | null;
  progress: number;
  isFrozen: boolean;
  freezeFrame: number | null;
}

/**
 * Resolves time-ranged CPU-safe visual effects (B&W, sepia, reveal, red-alert,
 * tension pulse, glitch snap, true freeze-reaction) strictly using contrast/
 * saturate/grayscale/sepia/hue-rotate + transforms — never blur shaders.
 */
export function resolveEdlVideoEffectsState(
  clip: EdlClipSpec | null,
  frame: number,
  fps: number,
): ResolvedEdlVideoEffectState {
  const effects = clip?.videoEffects ?? [];
  if (effects.length === 0) {
    return {
      cameraScaleBoost: 1,
      offsetX: 0,
      activeEffect: null,
      progress: 0,
      isFrozen: false,
      freezeFrame: null,
    };
  }
  const safeFps = Math.max(1, fps || 30);
  const filters: string[] = [];
  let cameraScaleBoost = 1;
  let offsetX = 0;
  let activeEffect: EdlVideoEffect | null = null;
  let activeProgress = 0;
  let isFrozen = false;
  let freezeFrame: number | null = null;

  for (let i = 0; i < effects.length; i += 1) {
    const eff = effects[i];
    if (!eff) continue;
    const fromF = Math.max(0, Math.round(eff.fromSec * safeFps));
    const durF = Math.max(2, Math.round(eff.durationSec * safeFps));
    if (frame < fromF || frame >= fromF + durF) continue;

    const local = frame - fromF;
    const progress = Math.max(0, Math.min(1, local / Math.max(1, durF - 1)));
    const strength =
      typeof eff.intensity === 'number' && Number.isFinite(eff.intensity)
        ? Math.max(0.1, Math.min(1, eff.intensity))
        : 0.9;

    activeEffect = eff;
    activeProgress = progress;

    switch (eff.kind) {
      case 'black-and-white': {
        filters.push(`grayscale(${strength.toFixed(2)})`);
        filters.push(`contrast(${(1 + 0.14 * strength).toFixed(2)})`);
        break;
      }
      case 'bw-dramatic': {
        filters.push(`grayscale(${strength.toFixed(2)})`);
        filters.push(`contrast(${(1 + 0.36 * strength).toFixed(2)})`);
        filters.push(`brightness(${(1 - 0.08 * strength).toFixed(2)})`);
        cameraScaleBoost = Math.max(cameraScaleBoost, 1 + 0.06 * strength);
        break;
      }
      case 'bw-to-color-reveal': {
        const revealCutoff = Math.max(2, Math.round(durF * 0.72));
        const grayAmount = interpolate(local, [0, revealCutoff], [strength, 0], {
          extrapolateLeft: 'clamp',
          extrapolateRight: 'clamp',
        });
        if (grayAmount > 0.01) {
          filters.push(`grayscale(${grayAmount.toFixed(2)})`);
          filters.push(`contrast(${(1 + 0.18 * grayAmount).toFixed(2)})`);
        }
        break;
      }
      case 'freeze-reaction': {
        const targetFreezeSec =
          typeof eff.freezeAtSec === 'number' && Number.isFinite(eff.freezeAtSec)
            ? Math.max(0, eff.freezeAtSec)
            : Math.max(0, eff.fromSec);
        isFrozen = true;
        freezeFrame = Math.max(0, Math.round(targetFreezeSec * safeFps));
        const zoomEnv = interpolate(
          local,
          [0, Math.min(5, Math.max(2, durF * 0.2))],
          [1, 1 + 0.14 * strength],
          { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
        );
        cameraScaleBoost = Math.max(cameraScaleBoost, zoomEnv);
        filters.push(`grayscale(${(0.92 * strength).toFixed(2)})`);
        filters.push(`contrast(${(1 + 0.26 * strength).toFixed(2)})`);
        break;
      }
      case 'sepia-flashback': {
        filters.push(`sepia(${(0.86 * strength).toFixed(2)})`);
        filters.push(`contrast(${(1 + 0.08 * strength).toFixed(2)})`);
        filters.push(`brightness(${(1 - 0.06 * strength).toFixed(2)})`);
        break;
      }
      case 'warm-nostalgia': {
        filters.push(`sepia(${(0.42 * strength).toFixed(2)})`);
        filters.push(`saturate(${(1 + 0.22 * strength).toFixed(2)})`);
        filters.push(`contrast(${(1 + 0.06 * strength).toFixed(2)})`);
        break;
      }
      case 'red-alert': {
        const pulse = (Math.sin(local * 0.65) + 1) * 0.5;
        filters.push(`contrast(${(1 + 0.22 * strength).toFixed(2)})`);
        filters.push(`saturate(${(1 + 0.3 * strength * (0.6 + 0.4 * pulse)).toFixed(2)})`);
        break;
      }
      case 'tension-pulse': {
        const pulse = (Math.sin(local * 0.42) + 1) * 0.5;
        cameraScaleBoost = Math.max(cameraScaleBoost, 1 + 0.04 * strength * pulse);
        filters.push(`contrast(${(1 + 0.18 * strength * (0.5 + 0.5 * pulse)).toFixed(2)})`);
        filters.push(`saturate(${(1 - 0.24 * strength).toFixed(2)})`);
        break;
      }
      case 'glitch-snap': {
        const jitter = noise2D('edl-glitch-x', local * 1.35, i * 0.7) * 14 * strength;
        offsetX += jitter;
        const hue = Math.round(noise2D('edl-glitch-hue', local * 0.9, i) * 35 * strength);
        filters.push(`contrast(${(1 + 0.28 * strength).toFixed(2)})`);
        if (Math.abs(hue) > 3) {
          filters.push(`hue-rotate(${hue}deg)`);
        }
        break;
      }
      default:
        break;
    }
  }

  return {
    filterCss: filters.length > 0 ? filters.join(' ') : undefined,
    cameraScaleBoost,
    offsetX,
    activeEffect,
    progress: activeProgress,
    isFrozen,
    freezeFrame,
  };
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
