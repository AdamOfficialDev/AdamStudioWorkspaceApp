import { createTikTokStyleCaptions, type Caption, type TikTokPage } from '@remotion/captions';
import { fitText } from '@remotion/layout-utils';
import { makeTransform, rotate, scale, translate } from '@remotion/animation-utils';
import type { WordCaptionCue } from './captions';
import type { VideoGenreProfile } from './types';

export const DEFAULT_VIDEO_FONT_FAMILY =
  'Inter, -apple-system, BlinkMacSystemFont, sans-serif';

export interface DirectorSpringConfig {
  damping: number;
  stiffness: number;
  mass: number;
}

export interface DirectorProfile {
  id: VideoGenreProfile;
  label: string;
  captionWindowMs: number;
  captionUppercase: boolean;
  captionFontWeight: 600 | 700 | 800 | 900;
  captionLetterSpacing: string;
  captionActiveScale: number;
  captionStroke: boolean;
  captionBg: string;
  cameraPushStart: number;
  cameraPushEnd: number;
  punchInScale: number;
  floatAmplitude: number;
  springConfig: DirectorSpringConfig;
  transitionFrames: number;
  bgmDuckFactor: number;
  sfxVolumeScale: number;
  silenceThresholdSec: number;
  recommendedSfx: readonly string[];
  pacingNote: string;
}

export const DIRECTOR_PROFILES: Record<VideoGenreProfile, DirectorProfile> = {
  education: {
    id: 'education',
    label: 'Education / Explainer',
    captionWindowMs: 900,
    captionUppercase: false,
    captionFontWeight: 800,
    captionLetterSpacing: '-0.02em',
    captionActiveScale: 1.06,
    captionStroke: false,
    captionBg: 'rgba(7, 8, 15, 0.88)',
    cameraPushStart: 1.0,
    cameraPushEnd: 1.05,
    punchInScale: 1.15,
    floatAmplitude: 0.008,
    springConfig: { damping: 15, stiffness: 165, mass: 0.85 },
    transitionFrames: 10,
    bgmDuckFactor: 0.38,
    sfxVolumeScale: 0.85,
    silenceThresholdSec: 0.45,
    recommendedSfx: ['pop', 'mouseClick', 'pageTurn', 'ding'],
    pacingNote: 'Keep sentences clear; trim dead air > 0.45s and highlight one keyword per beat.',
  },
  meme: {
    id: 'meme',
    label: 'Meme / Comedy',
    captionWindowMs: 420,
    captionUppercase: true,
    captionFontWeight: 900,
    captionLetterSpacing: '-0.01em',
    captionActiveScale: 1.14,
    captionStroke: true,
    captionBg: 'transparent',
    cameraPushStart: 1.0,
    cameraPushEnd: 1.12,
    punchInScale: 1.28,
    floatAmplitude: 0.014,
    springConfig: { damping: 9, stiffness: 260, mass: 0.65 },
    transitionFrames: 6,
    bgmDuckFactor: 0.25,
    sfxVolumeScale: 1.25,
    silenceThresholdSec: 0.2,
    recommendedSfx: ['vineBoom', 'bruh', 'whip', 'whoosh'],
    pacingNote: 'Fast 1-2 word pops, aggressive dead-air cuts > 0.20s, and snappy zoom hits on punchlines.',
  },
  podcast: {
    id: 'podcast',
    label: 'Podcast / Talking Head',
    captionWindowMs: 1200,
    captionUppercase: false,
    captionFontWeight: 800,
    captionLetterSpacing: '-0.015em',
    captionActiveScale: 1.05,
    captionStroke: false,
    captionBg: 'rgba(7, 8, 15, 0.86)',
    cameraPushStart: 1.0,
    cameraPushEnd: 1.04,
    punchInScale: 1.1,
    floatAmplitude: 0.005,
    springConfig: { damping: 18, stiffness: 150, mass: 0.9 },
    transitionFrames: 10,
    bgmDuckFactor: 0.28,
    sfxVolumeScale: 0.65,
    silenceThresholdSec: 0.35,
    recommendedSfx: ['uiSwitch', 'mouseClick', 'whoosh'],
    pacingNote: 'Preserve natural laughter/reactions; steady 3-4 word karaoke captions and soft punch-ins.',
  },
  cinematic: {
    id: 'cinematic',
    label: 'Cinematic / Story',
    captionWindowMs: 1800,
    captionUppercase: false,
    captionFontWeight: 600,
    captionLetterSpacing: '0.04em',
    captionActiveScale: 1.02,
    captionStroke: false,
    captionBg: 'rgba(7, 8, 15, 0.72)',
    cameraPushStart: 1.06,
    cameraPushEnd: 1.0,
    punchInScale: 1.04,
    floatAmplitude: 0.006,
    springConfig: { damping: 24, stiffness: 110, mass: 1.1 },
    transitionFrames: 16,
    bgmDuckFactor: 0.55,
    sfxVolumeScale: 0.55,
    silenceThresholdSec: 0.9,
    recommendedSfx: ['whoosh', 'pageTurn', 'shutterModern'],
    pacingNote: 'Let emotional beats breathe; smooth Ken Burns drift and understated tracking.',
  },
};

export function getDirectorProfile(genre?: VideoGenreProfile): DirectorProfile {
  if (genre && genre in DIRECTOR_PROFILES) {
    return DIRECTOR_PROFILES[genre];
  }
  return DIRECTOR_PROFILES.education;
}

export function buildCaptionPages(
  cues: readonly WordCaptionCue[],
  genre?: VideoGenreProfile,
): TikTokPage[] {
  const nonEmpty = cues.filter((cue) => cue.text.trim().length > 0);
  if (nonEmpty.length === 0) {
    return [];
  }
  const profile = getDirectorProfile(genre);
  const captions: Caption[] = nonEmpty.map((cue, idx) => {
    const startMs = Math.max(0, cue.startMs);
    const endMs = Math.max(startMs + 1, cue.endMs);
    return {
      text: idx === 0 ? cue.text.trim() : ` ${cue.text.trim()}`,
      startMs,
      endMs,
      timestampMs: Math.round((startMs + endMs) / 2),
      confidence: 1,
    };
  });
  const { pages } = createTikTokStyleCaptions({
    captions,
    combineTokensWithinMilliseconds: profile.captionWindowMs,
  });
  return pages;
}

export function getActiveCaptionPage(
  pages: readonly TikTokPage[],
  frame: number,
  fps: number,
): TikTokPage | null {
  if (pages.length === 0) {
    return null;
  }
  const currentMs = (Math.max(0, frame) / Math.max(1, fps)) * 1000;
  for (let i = 0; i < pages.length; i += 1) {
    const page = pages[i];
    const nextPage = pages[i + 1];
    const naturalEndMs = page.startMs + Math.max(1, page.durationMs);
    const hasLaterNext = nextPage !== undefined && nextPage.startMs > page.startMs;
    const endMs = hasLaterNext ? Math.min(naturalEndMs, nextPage.startMs) : naturalEndMs;
    if (currentMs >= page.startMs && (hasLaterNext ? currentMs < endMs : currentMs <= endMs)) {
      return page;
    }
  }
  return null;
}

type FitTextInput = Parameters<typeof fitText>[0];

export interface FitTextToWidthOptions {
  text: string;
  withinWidth: number;
  fontFamily?: string;
  fontWeight?: FitTextInput['fontWeight'];
  letterSpacing?: FitTextInput['letterSpacing'];
  textTransform?: FitTextInput['textTransform'];
  minFontSize: number;
  maxFontSize: number;
  fallbackFontSize: number;
}

export function fitTextToWidth(opts: FitTextToWidthOptions): number {
  const lo = Math.max(1, Math.min(opts.minFontSize, opts.maxFontSize));
  const hi = Math.max(lo, opts.maxFontSize);
  const fallback = Math.max(lo, Math.min(hi, opts.fallbackFontSize));
  const trimmed = opts.text.trim();
  if (!trimmed || !Number.isFinite(opts.withinWidth) || opts.withinWidth <= 0) {
    return Math.round(fallback);
  }
  try {
    const result = fitText({
      text: trimmed,
      withinWidth: opts.withinWidth,
      fontFamily: opts.fontFamily ?? DEFAULT_VIDEO_FONT_FAMILY,
      ...(opts.fontWeight !== undefined ? { fontWeight: opts.fontWeight } : {}),
      ...(opts.letterSpacing !== undefined ? { letterSpacing: opts.letterSpacing } : {}),
      ...(opts.textTransform !== undefined ? { textTransform: opts.textTransform } : {}),
      validateFontIsLoaded: false,
    });
    if (!Number.isFinite(result.fontSize) || result.fontSize <= 0) {
      return Math.round(fallback);
    }
    return Math.round(Math.max(lo, Math.min(hi, result.fontSize)));
  } catch {
    return Math.round(fallback);
  }
}

export interface CameraTransformOptions {
  scale: number;
  offsetX?: number;
  offsetY?: number;
  rotateDeg?: number;
}

export function buildCameraTransform(opts: CameraTransformOptions): string {
  const safeScale = Number.isFinite(opts.scale) && opts.scale > 0 ? opts.scale : 1;
  const dx = Number.isFinite(opts.offsetX ?? 0) ? (opts.offsetX ?? 0) : 0;
  const dy = Number.isFinite(opts.offsetY ?? 0) ? (opts.offsetY ?? 0) : 0;
  const deg = Number.isFinite(opts.rotateDeg ?? 0) ? (opts.rotateDeg ?? 0) : 0;
  const transforms: string[] = [scale(safeScale)];
  if (dx !== 0 || dy !== 0) {
    transforms.push(translate(dx, dy));
  }
  if (deg !== 0) {
    transforms.push(rotate(deg));
  }
  return makeTransform(transforms);
}
