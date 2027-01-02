import { createTikTokStyleCaptions, type Caption, type TikTokPage } from '@remotion/captions';
import { fitText } from '@remotion/layout-utils';
import { makeTransform, rotate, scale, translate } from '@remotion/animation-utils';
import type { WordCaptionCue } from './captions';
import type { VideoGenreProfile } from './types';

export {
  buildTwoStopContrastGradient,
  computeContrastRatio,
  normalizeHexColor,
  parseHexLuminance,
  parseHexRgb,
  validateContrastGradient,
  validateScenePalette,
  type ContrastGradientValidationResult,
  type ScenePaletteValidationResult,
} from './director/directorPalette';
export {
  planEmotionalArcSegments,
  type EmotionalArcMood,
  type EmotionalArcSegment,
} from './director/directorArc';

export const DEFAULT_VIDEO_FONT_FAMILY =
  'Inter, -apple-system, BlinkMacSystemFont, sans-serif';

/**
 * Computes WCAG-safe foreground text color (dark ink on bright fills, crisp light ink on dark fills).
 */
export function getReadableTextColor(
  bgHex: string | undefined,
  darkFallback = '#090d16',
  lightFallback = '#f8fafc',
): string {
  const raw = (bgHex ?? '').trim().replace(/^#/, '');
  const full =
    raw.length === 3
      ? `${raw[0]}${raw[0]}${raw[1]}${raw[1]}${raw[2]}${raw[2]}`
      : raw.length >= 6
        ? raw.slice(0, 6)
        : '';
  if (!/^[0-9a-fA-F]{6}$/.test(full)) {
    return lightFallback;
  }
  const r = parseInt(full.slice(0, 2), 16) / 255;
  const g = parseInt(full.slice(2, 4), 16) / 255;
  const b = parseInt(full.slice(4, 6), 16) / 255;
  const toLinear = (c: number) =>
    c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
  const lum = 0.2126 * toLinear(r) + 0.7152 * toLinear(g) + 0.0722 * toLinear(b);
  return lum > 0.21 ? darkFallback : lightFallback;
}

export type CaptionStyleVariant =
  | 'edu-pill'
  | 'meme-pop'
  | 'news-bar'
  | 'cinematic-minimal'
  | 'podcast-highlight'
  | 'poster-editorial'
  | 'saas-mixed';

export type BackdropStyleVariant =
  | 'dotted-grid'
  | 'broadcast-strip'
  | 'comic-hatch'
  | 'editorial-hairline'
  | 'paper-grain'
  | 'spotlight-v';

export interface DirectorSpringConfig {
  damping: number;
  stiffness: number;
  mass: number;
}

export interface DirectorProfile {
  id: VideoGenreProfile;
  label: string;
  captionStyle: CaptionStyleVariant;
  captionWindowMs: number;
  captionUppercase: boolean;
  captionFontWeight: 600 | 700 | 800 | 900;
  captionLetterSpacing: string;
  captionActiveScale: number;
  captionStroke: boolean;
  captionBg: string;
  captionHighlightHex: string;
  cardBg: string;
  cardBorderHex: string;
  backdropStyle: BackdropStyleVariant;
  fontFamily: string;
  cameraPushStart: number;
  cameraPushEnd: number;
  punchInScale: number;
  floatAmplitude: number;
  springConfig: DirectorSpringConfig;
  transitionFrames: number;
  bgmDuckFactor: number;
  sfxVolumeScale: number;
  silenceThresholdSec: number;
  recommendedBgmPath: string;
  recommendedSfx: readonly string[];
  recommendedLocalSfx: readonly string[];
  pacingNote: string;
  defaultSurfaceTheme: Exclude<SurfaceThemeMode, 'auto'>;
}

export type SurfaceThemeMode =
  | 'auto'
  | 'dark'
  | 'light'
  | 'warm'
  | 'editorial-ink'
  | 'paper'
  | 'noir-spotlight';

export interface ResolvedSurfacePalette {
  mode: Exclude<SurfaceThemeMode, 'auto'>;
  backdropBg: string;
  cardBg: string;
  cardBgMuted: string;
  cardBorder: string;
  textPrimary: string;
  textSecondary: string;
  textMuted: string;
  captionBg: string;
  captionBorder: string;
  captionInactiveText: string;
  scrimColor: string;
  tileBg: string;
  isLight: boolean;
}

export function resolveSurfacePalette(
  mode: SurfaceThemeMode | undefined,
  genre?: VideoGenreProfile,
): ResolvedSurfacePalette {
  const resolvedMode: Exclude<SurfaceThemeMode, 'auto'> =
    !mode || mode === 'auto'
      ? genre === 'cinematic'
        ? 'editorial-ink'
        : genre === 'podcast'
          ? 'warm'
          : 'dark'
      : mode;

  switch (resolvedMode) {
    case 'paper':
      return {
        mode: 'paper',
        backdropBg: '#f4f1ea',
        cardBg: 'rgba(251, 249, 244, 0.96)',
        cardBgMuted: 'rgba(237, 232, 221, 0.92)',
        cardBorder: 'rgba(10, 10, 10, 0.22)',
        textPrimary: '#0a0a0a',
        textSecondary: '#262626',
        textMuted: '#525252',
        captionBg: 'rgba(244, 241, 234, 0.96)',
        captionBorder: 'rgba(10, 10, 10, 0.26)',
        captionInactiveText: '#525252',
        scrimColor: 'rgba(244, 241, 234, 0.78)',
        tileBg: '#e7e2d7',
        isLight: true,
      };
    case 'noir-spotlight':
      return {
        mode: 'noir-spotlight',
        backdropBg: '#070a09',
        cardBg: 'rgba(15, 20, 18, 0.95)',
        cardBgMuted: 'rgba(10, 14, 12, 0.88)',
        cardBorder: 'rgba(255, 255, 255, 0.16)',
        textPrimary: '#f8fafc',
        textSecondary: '#d4d4d8',
        textMuted: '#a1a1aa',
        captionBg: 'rgba(9, 13, 11, 0.90)',
        captionBorder: 'rgba(255, 255, 255, 0.2)',
        captionInactiveText: 'rgba(228, 228, 231, 0.74)',
        scrimColor: 'rgba(4, 6, 5, 0.74)',
        tileBg: '#0a0e0c',
        isLight: false,
      };
    case 'light':
      return {
        mode: 'light',
        backdropBg: '#f1f5f9',
        cardBg: 'rgba(255, 255, 255, 0.94)',
        cardBgMuted: 'rgba(241, 245, 249, 0.88)',
        cardBorder: 'rgba(15, 23, 42, 0.16)',
        textPrimary: '#0f172a',
        textSecondary: '#334155',
        textMuted: '#64748b',
        captionBg: 'rgba(255, 255, 255, 0.92)',
        captionBorder: 'rgba(15, 23, 42, 0.18)',
        captionInactiveText: '#475569',
        scrimColor: 'rgba(241, 245, 249, 0.72)',
        tileBg: '#e2e8f0',
        isLight: true,
      };
    case 'warm':
      return {
        mode: 'warm',
        backdropBg: '#16110e',
        cardBg: 'rgba(28, 21, 16, 0.94)',
        cardBgMuted: 'rgba(22, 17, 14, 0.84)',
        cardBorder: 'rgba(253, 230, 138, 0.22)',
        textPrimary: '#fef9f0',
        textSecondary: '#f3e8d2',
        textMuted: '#cbbba0',
        captionBg: 'rgba(24, 18, 14, 0.92)',
        captionBorder: 'rgba(253, 230, 138, 0.24)',
        captionInactiveText: 'rgba(243, 232, 210, 0.76)',
        scrimColor: 'rgba(18, 12, 8, 0.68)',
        tileBg: '#130e0b',
        isLight: false,
      };
    case 'editorial-ink':
      return {
        mode: 'editorial-ink',
        backdropBg: '#0b0b0f',
        cardBg: 'rgba(17, 17, 22, 0.95)',
        cardBgMuted: 'rgba(12, 12, 16, 0.86)',
        cardBorder: 'rgba(255, 255, 255, 0.18)',
        textPrimary: '#fafafa',
        textSecondary: '#e4e4e7',
        textMuted: '#a1a1aa',
        captionBg: 'rgba(10, 10, 14, 0.84)',
        captionBorder: 'rgba(255, 255, 255, 0.2)',
        captionInactiveText: 'rgba(244, 244, 245, 0.72)',
        scrimColor: 'rgba(6, 6, 8, 0.72)',
        tileBg: '#09090b',
        isLight: false,
      };
    case 'dark':
    default:
      return {
        mode: 'dark',
        backdropBg: '#060913',
        cardBg: 'rgba(11, 16, 30, 0.95)',
        cardBgMuted: 'rgba(11, 15, 28, 0.82)',
        cardBorder: 'rgba(255, 255, 255, 0.16)',
        textPrimary: '#f8fafc',
        textSecondary: '#e2e8f0',
        textMuted: '#cbd5e1',
        captionBg: 'rgba(9, 13, 24, 0.92)',
        captionBorder: 'rgba(255, 255, 255, 0.18)',
        captionInactiveText: '#94a3b8',
        scrimColor: 'rgba(5, 7, 13, 0.68)',
        tileBg: '#070b14',
        isLight: false,
      };
  }
}

export const DIRECTOR_PROFILES: Record<VideoGenreProfile, DirectorProfile> = {
  education: {
    id: 'education',
    label: 'Education / Explainer',
    captionStyle: 'edu-pill',
    captionWindowMs: 900,
    captionUppercase: false,
    captionFontWeight: 800,
    captionLetterSpacing: '-0.02em',
    captionActiveScale: 1.06,
    captionStroke: false,
    captionBg: 'rgba(9, 13, 24, 0.92)',
    captionHighlightHex: '#38bdf8',
    cardBg: 'rgba(11, 16, 30, 0.95)',
    cardBorderHex: '#38bdf8',
    backdropStyle: 'dotted-grid',
    fontFamily: 'Plus Jakarta Sans, Inter, -apple-system, BlinkMacSystemFont, sans-serif',
    cameraPushStart: 1.0,
    cameraPushEnd: 1.05,
    punchInScale: 1.15,
    floatAmplitude: 0.008,
    springConfig: { damping: 15, stiffness: 165, mass: 0.85 },
    transitionFrames: 10,
    bgmDuckFactor: 0.38,
    sfxVolumeScale: 0.85,
    silenceThresholdSec: 0.45,
    recommendedBgmPath: 'audio/bgm-pulse.wav',
    recommendedSfx: ['pop', 'mouseClick', 'pageTurn', 'ding'],
    recommendedLocalSfx: ['audio/sfx-pop.wav', 'audio/sfx-highlight-swish.wav', 'audio/sfx-chime.wav', 'audio/sfx-whoosh.wav'],
    pacingNote: 'Keep sentences clear; trim dead air > 0.45s and highlight one keyword per beat.',
    defaultSurfaceTheme: 'dark',
  },
  meme: {
    id: 'meme',
    label: 'Meme / Comedy',
    captionStyle: 'meme-pop',
    captionWindowMs: 420,
    captionUppercase: true,
    captionFontWeight: 900,
    captionLetterSpacing: '0.02em',
    captionActiveScale: 1.16,
    captionStroke: true,
    captionBg: 'transparent',
    captionHighlightHex: '#facc15',
    cardBg: '#111116',
    cardBorderHex: '#facc15',
    backdropStyle: 'dotted-grid',
    fontFamily: 'Plus Jakarta Sans, Inter, -apple-system, BlinkMacSystemFont, sans-serif',
    cameraPushStart: 1.0,
    cameraPushEnd: 1.12,
    punchInScale: 1.28,
    floatAmplitude: 0.014,
    springConfig: { damping: 9, stiffness: 260, mass: 0.65 },
    transitionFrames: 6,
    bgmDuckFactor: 0.25,
    sfxVolumeScale: 1.25,
    silenceThresholdSec: 0.2,
    recommendedBgmPath: 'audio/bgm-comedy-quirky.wav',
    recommendedSfx: ['vineBoom', 'bruh', 'whip', 'whoosh'],
    recommendedLocalSfx: ['audio/sfx-vine-boom.wav', 'audio/sfx-record-scratch.wav', 'audio/sfx-rimshot.wav', 'audio/sfx-sad-deflate.wav'],
    pacingNote: 'Fast 1-2 word pops, aggressive dead-air cuts > 0.20s, and snappy zoom hits on punchlines.',
    defaultSurfaceTheme: 'dark',
  },
  podcast: {
    id: 'podcast',
    label: 'Podcast / Talking Head',
    captionStyle: 'podcast-highlight',
    captionWindowMs: 1200,
    captionUppercase: false,
    captionFontWeight: 800,
    captionLetterSpacing: '-0.015em',
    captionActiveScale: 1.05,
    captionStroke: false,
    captionBg: 'rgba(10, 12, 20, 0.90)',
    captionHighlightHex: '#34d399',
    cardBg: 'rgba(12, 16, 26, 0.94)',
    cardBorderHex: '#34d399',
    backdropStyle: 'dotted-grid',
    fontFamily: 'Inter, -apple-system, BlinkMacSystemFont, sans-serif',
    cameraPushStart: 1.0,
    cameraPushEnd: 1.04,
    punchInScale: 1.1,
    floatAmplitude: 0.005,
    springConfig: { damping: 18, stiffness: 150, mass: 0.9 },
    transitionFrames: 10,
    bgmDuckFactor: 0.28,
    sfxVolumeScale: 0.65,
    silenceThresholdSec: 0.35,
    recommendedBgmPath: 'audio/bgm-lofi-chill.wav',
    recommendedSfx: ['uiSwitch', 'mouseClick', 'whoosh'],
    recommendedLocalSfx: ['audio/sfx-pop.wav', 'audio/sfx-whoosh.wav', 'audio/sfx-typewriter-tick.wav'],
    pacingNote: 'Preserve natural laughter/reactions; steady 3-4 word karaoke captions and soft punch-ins.',
    defaultSurfaceTheme: 'warm',
  },
  cinematic: {
    id: 'cinematic',
    label: 'Cinematic / Story',
    captionStyle: 'cinematic-minimal',
    captionWindowMs: 1800,
    captionUppercase: false,
    captionFontWeight: 600,
    captionLetterSpacing: '0.04em',
    captionActiveScale: 1.02,
    captionStroke: false,
    captionBg: 'rgba(6, 8, 14, 0.72)',
    captionHighlightHex: '#f59e0b',
    cardBg: 'rgba(10, 10, 14, 0.94)',
    cardBorderHex: '#f59e0b',
    backdropStyle: 'editorial-hairline',
    fontFamily: 'Playfair Display, Georgia, Times New Roman, serif',
    cameraPushStart: 1.06,
    cameraPushEnd: 1.0,
    punchInScale: 1.04,
    floatAmplitude: 0.006,
    springConfig: { damping: 24, stiffness: 110, mass: 1.1 },
    transitionFrames: 16,
    bgmDuckFactor: 0.55,
    sfxVolumeScale: 0.55,
    silenceThresholdSec: 0.9,
    recommendedBgmPath: 'audio/bgm-cinematic-rise.wav',
    recommendedSfx: ['whoosh', 'pageTurn', 'shutterModern'],
    recommendedLocalSfx: ['audio/sfx-cinematic-riser.wav', 'audio/sfx-sub-impact.wav', 'audio/sfx-heartbeat-pulse.wav'],
    pacingNote: 'Let emotional beats breathe; smooth Ken Burns drift and understated tracking.',
    defaultSurfaceTheme: 'editorial-ink',
  },
};

export function getDirectorProfile(genre?: VideoGenreProfile): DirectorProfile {
  if (genre && genre in DIRECTOR_PROFILES) {
    return DIRECTOR_PROFILES[genre];
  }
  return DIRECTOR_PROFILES.education;
}

export type DirectorProfileOverride = Partial<
  Omit<DirectorProfile, 'id' | 'label' | 'springConfig' | 'defaultSurfaceTheme'>
> & {
  label?: string;
  springConfig?: Partial<DirectorSpringConfig>;
  surfaceTheme?: SurfaceThemeMode;
};

/**
 * Merges a project-specific override onto a starting DirectorProfile so the
 * agent is never locked into the 4 base presets (e.g., a funny podcast can keep
 * `podcast` as its base while using faster captions, punchier zooms, and SFX).
 */
export function resolveEffectiveDirectorProfile(
  genre?: VideoGenreProfile,
  override?: DirectorProfileOverride,
): DirectorProfile {
  const base = getDirectorProfile(genre);
  if (!override) {
    return base;
  }
  return {
    ...base,
    ...override,
    label: override.label?.trim() ? override.label.trim() : base.label,
    defaultSurfaceTheme:
      override.surfaceTheme && override.surfaceTheme !== 'auto'
        ? override.surfaceTheme
        : base.defaultSurfaceTheme,
    springConfig: override.springConfig
      ? {
          damping: override.springConfig.damping ?? base.springConfig.damping,
          stiffness: override.springConfig.stiffness ?? base.springConfig.stiffness,
          mass: override.springConfig.mass ?? base.springConfig.mass,
        }
      : base.springConfig,
    recommendedSfx: override.recommendedSfx ?? base.recommendedSfx,
    recommendedLocalSfx: override.recommendedLocalSfx ?? base.recommendedLocalSfx,
  };
}

export interface AdaptiveSfxCue {
  id: string;
  fromFrame: number;
  durationFrames: number;
  src: string;
  volumeScale: number;
}

export interface AdaptiveMotionTimeline {
  hookFrames: number;
  showcaseFrames: number;
  ctaFrames: number;
  transitionFrames: number;
  hookTransition: 'fade' | 'wipe' | 'slide';
  showcaseTransition: 'fade' | 'wipe' | 'slide';
  sfxCues: AdaptiveSfxCue[];
}

/**
 * Computes proportional standalone motion-graphics scene durations, genre-matched
 * transitions, and staggered SFX cues from the real voiceover/composition duration
 * instead of locking every video to hardcoded frame numbers.
 */
export function resolveAdaptiveMotionTimeline(opts: {
  totalFrames: number;
  fps: number;
  voiceoverFrames?: number;
  genre?: VideoGenreProfile;
  override?: DirectorProfileOverride;
  ctaFallbackFrames?: number;
  captions?: readonly { text: string; startMs: number; endMs: number; startFrame?: number; endFrame?: number }[];
}): AdaptiveMotionTimeline {
  const safeFps = Math.max(15, Math.round(opts.fps || 30));
  const profile = resolveEffectiveDirectorProfile(opts.genre, opts.override);
  const minTotal = Math.round(safeFps * 5);
  const voTotal = opts.voiceoverFrames && opts.voiceoverFrames > 0 ? opts.voiceoverFrames + Math.round(safeFps * 0.65) : 0;
  const effectiveTotal = Math.max(minTotal, Math.round(Math.max(opts.totalFrames || 0, voTotal)));
  const trFrames = Math.max(6, Math.min(20, Math.round(profile.transitionFrames)));

  const hookRatio = profile.id === 'meme' ? 0.28 : profile.id === 'cinematic' ? 0.32 : 0.3;
  const ctaRatio = profile.id === 'meme' ? 0.24 : 0.26;
  const paddedTotal = effectiveTotal + trFrames * 2;
  const minHookFrames = Math.round(safeFps * 1.4);
  const minShowcaseFrames = Math.round(safeFps * 1.8);
  const minCtaFrames = opts.ctaFallbackFrames ?? Math.round(safeFps * 1.8);

  let hookFrames = Math.max(minHookFrames, Math.round(paddedTotal * hookRatio));
  let ctaFrames = Math.max(minCtaFrames, Math.round(paddedTotal * ctaRatio));
  let showcaseFrames = Math.max(minShowcaseFrames, paddedTotal - hookFrames - ctaFrames);

  // Snap scene cut frames onto real voiceover sentence or pause boundaries when captions exist
  // so visual scene changes stay locked to spoken phrasing instead of cutting mid-word.
  const cues = opts.captions ?? [];
  if (cues.length >= 4) {
    const boundaryFrames: number[] = [];
    for (let i = 0; i < cues.length - 1; i++) {
      const cur = cues[i];
      const next = cues[i + 1];
      const text = (cur.text || '').trim();
      const gapMs = Math.max(0, (next.startMs || 0) - (cur.endMs || 0));
      const isSentenceEnd = /[.!?…]$/.test(text);
      const isClausePause = /[,;:—]$/.test(text) && gapMs >= 160;
      const isLongPause = gapMs >= 260;
      if (isSentenceEnd || isClausePause || isLongPause) {
        const nextFrame = typeof next.startFrame === 'number' && Number.isFinite(next.startFrame)
          ? Math.round(next.startFrame)
          : Math.round(((next.startMs || 0) / 1000) * safeFps);
        if (nextFrame > 0 && nextFrame < effectiveTotal) {
          boundaryFrames.push(nextFrame);
        }
      }
    }
    const pickNearestBoundary = (targetFrame: number, minF: number, maxF: number): number | null => {
      let best: number | null = null;
      let bestDist = Infinity;
      for (const bf of boundaryFrames) {
        if (bf < minF || bf > maxF) continue;
        const dist = Math.abs(bf - targetFrame);
        if (dist < bestDist) {
          bestDist = dist;
          best = bf;
        }
      }
      return best;
    };

    const targetHookCut = Math.max(minHookFrames - trFrames, hookFrames - trFrames);
    const maxHookCut = Math.max(
      minHookFrames - trFrames,
      effectiveTotal - minShowcaseFrames - minCtaFrames + trFrames,
    );
    const snappedHookCut = pickNearestBoundary(
      targetHookCut,
      Math.max(Math.round(safeFps * 1.1), minHookFrames - trFrames),
      maxHookCut,
    );
    if (snappedHookCut !== null) {
      hookFrames = Math.max(minHookFrames, snappedHookCut + trFrames);
    }

    const hookOutputEnd = Math.max(0, hookFrames - trFrames);
    const targetCtaStart = Math.max(
      hookOutputEnd + Math.max(Math.round(safeFps * 1.2), minShowcaseFrames - trFrames),
      effectiveTotal - ctaFrames + trFrames,
    );
    const snappedCtaStart = pickNearestBoundary(
      targetCtaStart,
      hookOutputEnd + Math.max(Math.round(safeFps * 1.2), minShowcaseFrames - trFrames),
      Math.max(hookOutputEnd + 1, effectiveTotal - Math.max(Math.round(safeFps * 1.2), minCtaFrames - trFrames)),
    );
    if (snappedCtaStart !== null) {
      const nextShowcaseFrames = Math.max(minShowcaseFrames, snappedCtaStart - hookOutputEnd + trFrames);
      const nextCtaFrames = Math.max(minCtaFrames, paddedTotal - hookFrames - nextShowcaseFrames);
      showcaseFrames = nextShowcaseFrames;
      ctaFrames = nextCtaFrames;
    } else {
      showcaseFrames = Math.max(minShowcaseFrames, paddedTotal - hookFrames - ctaFrames);
    }
  }

  const hookTransition: AdaptiveMotionTimeline['hookTransition'] =
    profile.id === 'cinematic' ? 'fade' : profile.id === 'meme' ? 'slide' : 'wipe';
  const showcaseTransition: AdaptiveMotionTimeline['showcaseTransition'] =
    profile.id === 'cinematic' ? 'fade' : profile.id === 'education' ? 'slide' : 'wipe';

  const localSfx = profile.recommendedLocalSfx;
  const openerSfx = localSfx[0] || 'audio/sfx-pop.wav';
  const midSfx = localSfx[1] || 'audio/sfx-whoosh.wav';
  const ctaSfx = localSfx[2] || midSfx;
  const hookHit = Math.max(4, Math.min(18, Math.round(safeFps * 0.2)));
  const midCutFrame = Math.max(hookHit + 6, hookFrames - trFrames);
  const ctaCutFrame = Math.max(midCutFrame + 8, hookFrames + showcaseFrames - trFrames * 2);

  return {
    hookFrames,
    showcaseFrames,
    ctaFrames,
    transitionFrames: trFrames,
    hookTransition,
    showcaseTransition,
    sfxCues: [
      { id: 'adaptive-open', fromFrame: hookHit, durationFrames: Math.round(safeFps * 0.55), src: openerSfx, volumeScale: 0.78 },
      { id: 'adaptive-mid', fromFrame: midCutFrame, durationFrames: Math.round(safeFps * 0.65), src: midSfx, volumeScale: 0.92 },
      { id: 'adaptive-cta', fromFrame: ctaCutFrame, durationFrames: Math.round(safeFps * 0.7), src: ctaSfx, volumeScale: 0.85 },
    ],
  };
}

export type CreativePacingDial = 'calm' | 'steady' | 'fast' | 'hyper';
export type CreativePaletteDial =
  | 'clean-light'
  | 'dark-luxury'
  | 'tri-tone-poster'
  | 'vintage-warm'
  | 'high-contrast';
export type CreativeVisualLeadDial =
  | 'speaker'
  | 'typography'
  | 'ui-mockup'
  | 'metaphor-broll'
  | 'hybrid';
export type CreativeEmotionDial =
  | 'comedy'
  | 'authoritative'
  | 'luxury'
  | 'nostalgia'
  | 'tension'
  | 'educational'
  | 'calm'
  | 'energetic';

export interface CreativeStyleArchetype {
  id: string;
  label?: string;
  baseGenre: VideoGenreProfile;
  captionStyle: CaptionStyleVariant;
  backdropStyle: BackdropStyleVariant;
  surfaceTheme?: Exclude<SurfaceThemeMode, 'auto'>;
  surfaceStyle?: 'solid' | 'liquid-glass';
  accentHex: string;
  secondaryHex: string;
  fontFamily: string;
  mixedSerifItalic?: boolean;
  pacing?: CreativePacingDial;
  paletteRule?: CreativePaletteDial;
  visualLead?: CreativeVisualLeadDial;
  emotion?: CreativeEmotionDial;
  recommendedCutaways?: readonly string[];
  storyboardHint?: string;
  recommendedBgmPath: string;
  recommendedLocalSfx: readonly string[];
  visualLanguage: string;
  recommendedMotion: string;
  recommendedVideoEffects: readonly string[];
  defaultIntroStyle: string;
  defaultOutroStyle: string;
  officialAiCtaHandle: string;
  recommendedLibraries: readonly string[];
  keywords: readonly string[];
}

/**
 * Adaptive Free Will starting archetypes covering the full spectrum of modern
 * video editing styles (16 curated archetypes mapped to the 4-Dial Director
 * matrix). The agent may pick, hybridize, or override freely in
 * `src/remotion/cutaways/` and `src/remotion/overlays/`.
 */
export const STYLE_ARCHETYPES: readonly CreativeStyleArchetype[] = [
  {
    id: 'comedy-podcast',
    label: 'Comedy Podcast / Hyper-Reaction',
    baseGenre: 'podcast',
    captionStyle: 'meme-pop',
    backdropStyle: 'dotted-grid',
    surfaceTheme: 'dark',
    surfaceStyle: 'solid',
    accentHex: '#fbbf24',
    secondaryHex: '#f97316',
    fontFamily: 'Plus Jakarta Sans, Inter, -apple-system, BlinkMacSystemFont, sans-serif',
    pacing: 'fast',
    paletteRule: 'high-contrast',
    visualLead: 'speaker',
    emotion: 'comedy',
    recommendedCutaways: [],
    storyboardHint: 'Preserve setup -> laughter -> punchline; punch-in + freeze/bw-dramatic strictly on reaction beats.',
    recommendedBgmPath: 'audio/bgm-comedy-quirky.wav',
    recommendedLocalSfx: ['audio/sfx-vine-boom.wav', 'audio/sfx-record-scratch.wav', 'audio/sfx-rimshot.wav', 'audio/sfx-sad-deflate.wav'],
    visualLanguage: 'Snappy punch-in zooms, bold modern high-contrast captions, dark studio cards with amber accents, freeze-reaction beats, zero cluttered boxes.',
    recommendedMotion: 'short kinetic slam titles on punchlines, subtle flash beats, vine-boom/rimshot/record-scratch SFX (avoid distracting glitch lines or recap stat cards).',
    recommendedVideoEffects: ['bw-dramatic', 'freeze-reaction'],
    defaultIntroStyle: 'headline-slam',
    defaultOutroStyle: 'subscribe-pill',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['@remotion/sfx', '@remotion/lottie', 'roughjs'],
    keywords: ['lucu', 'ngakak', 'komedi', 'roasting', 'receh', 'meme', 'joke', 'funny', 'comedy', 'prank', 'ketawa', 'cringe'],
  },
  {
    id: 'politics-news',
    label: 'Broadcast News / Debate',
    baseGenre: 'education',
    captionStyle: 'news-bar',
    backdropStyle: 'broadcast-strip',
    surfaceTheme: 'dark',
    surfaceStyle: 'solid',
    accentHex: '#ef4444',
    secondaryHex: '#f8fafc',
    fontFamily: 'Space Grotesk, Inter, Arial, sans-serif',
    pacing: 'steady',
    paletteRule: 'high-contrast',
    visualLead: 'hybrid',
    emotion: 'authoritative',
    recommendedCutaways: ['quote', 'bar-chart'],
    storyboardHint: 'Open with breaking-ticker, introduce speakers via lower-third, back claims with quote/bar-chart cutaways.',
    recommendedBgmPath: 'audio/bgm-investigative-tension.wav',
    recommendedLocalSfx: ['audio/sfx-news-stinger.wav', 'audio/sfx-typewriter-tick.wav', 'audio/sfx-camera-shutter.wav', 'audio/sfx-sub-impact.wav'],
    visualLanguage: 'Authoritative broadcast look, crisp lower-third speaker bars, source-attributed quotes, clean data bars.',
    recommendedMotion: 'lower-third entrances, quote & bar-chart cutaways, understated camera pushes, news-stinger/typewriter-tick SFX.',
    recommendedVideoEffects: ['black-and-white', 'red-alert', 'bw-to-color-reveal'],
    defaultIntroStyle: 'breaking-ticker',
    defaultOutroStyle: 'minimal-banner',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['recharts', 'd3', 'roughjs'],
    keywords: ['politik', 'berita', 'debat', 'investigasi', 'pemilu', 'dpr', 'menteri', 'presiden', 'hukum', 'news', 'politics', 'ekonomi', 'kasus'],
  },
  {
    id: 'motivation',
    label: 'Motivation / Mindset',
    baseGenre: 'cinematic',
    captionStyle: 'cinematic-minimal',
    backdropStyle: 'editorial-hairline',
    surfaceTheme: 'editorial-ink',
    surfaceStyle: 'solid',
    accentHex: '#f59e0b',
    secondaryHex: '#fef3c7',
    fontFamily: 'Playfair Display, Georgia, Times New Roman, serif',
    mixedSerifItalic: true,
    pacing: 'steady',
    paletteRule: 'dark-luxury',
    visualLead: 'hybrid',
    emotion: 'luxury',
    recommendedCutaways: ['steps', 'visual-metaphor', 'stat'],
    storyboardHint: 'Let key emotional pauses breathe; pair breakthrough lines with depth-poster behind-subject & bw-to-color-reveal.',
    recommendedBgmPath: 'audio/bgm-motivation-piano-drive.wav',
    recommendedLocalSfx: ['audio/sfx-cinematic-riser.wav', 'audio/sfx-sub-impact.wav', 'audio/sfx-heartbeat-pulse.wav', 'audio/sfx-chime.wav'],
    visualLanguage: 'Bold hero stats, split contrast headlines, dramatic mood-tint beats, dark editorial hairline cutaways.',
    recommendedMotion: 'steps diagram cutaway (01 -> 02 -> 03) over continuous voice audio, hero-stat overlays, motivation-piano-drive BGM.',
    recommendedVideoEffects: ['bw-to-color-reveal', 'warm-nostalgia', 'tension-pulse'],
    defaultIntroStyle: 'question-card',
    defaultOutroStyle: 'official-ai-card',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['@remotion/paths', '@remotion/shapes', '@remotion/sfx'],
    keywords: ['motivasi', 'inspirasi', 'sukses', 'disiplin', 'mindset', 'hidup', 'bangkit', 'motivation', 'discipline', 'struggle', 'impian'],
  },
  {
    id: 'explainer-tech',
    label: 'Tech Explainer / Structured Learning',
    baseGenre: 'education',
    captionStyle: 'edu-pill',
    backdropStyle: 'dotted-grid',
    surfaceTheme: 'dark',
    surfaceStyle: 'solid',
    accentHex: '#38bdf8',
    secondaryHex: '#a78bfa',
    fontFamily: 'Plus Jakarta Sans, Inter, -apple-system, BlinkMacSystemFont, sans-serif',
    pacing: 'steady',
    paletteRule: 'dark-luxury',
    visualLead: 'hybrid',
    emotion: 'educational',
    recommendedCutaways: ['steps', 'compare', 'bar-chart', 'ui-mockup'],
    storyboardHint: 'Anchor every concept with one clear diagram or compare card while voice keeps running smoothly.',
    recommendedBgmPath: 'audio/bgm-pulse.wav',
    recommendedLocalSfx: ['audio/sfx-pop.wav', 'audio/sfx-highlight-swish.wav', 'audio/sfx-chime.wav', 'audio/sfx-tick.wav'],
    visualLanguage: 'Structured diagrams, crisp syntax/formula cards, animated connectors, steady readable pacing.',
    recommendedMotion: 'steps/compare/bar-chart cutaways, hand-drawn roughjs callouts, clear keyword highlights, highlight-swish SFX.',
    recommendedVideoEffects: ['bw-to-color-reveal', 'glitch-snap'],
    defaultIntroStyle: 'question-card',
    defaultOutroStyle: 'official-ai-card',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['shiki', 'katex', 'roughjs', 'recharts'],
    keywords: ['edukasi', 'tutorial', 'belajar', 'cara', 'tips', 'teknologi', 'coding', 'ai', 'sains', 'fisika', 'explain', 'learn', 'howto'],
  },
  {
    id: 'storytelling',
    label: 'Cinematic Documentary / Storytelling',
    baseGenre: 'cinematic',
    captionStyle: 'cinematic-minimal',
    backdropStyle: 'editorial-hairline',
    surfaceTheme: 'editorial-ink',
    surfaceStyle: 'solid',
    accentHex: '#d97706',
    secondaryHex: '#fde68a',
    fontFamily: 'Playfair Display, Georgia, Times New Roman, serif',
    mixedSerifItalic: true,
    pacing: 'calm',
    paletteRule: 'vintage-warm',
    visualLead: 'metaphor-broll',
    emotion: 'nostalgia',
    recommendedCutaways: ['visual-metaphor', 'quote'],
    storyboardHint: 'Slow Ken Burns drift, warm/sepia flashbacks on memories, ambient soundscape ducking.',
    recommendedBgmPath: 'audio/bgm-cinematic-rise.wav',
    recommendedLocalSfx: ['audio/sfx-cinematic-riser.wav', 'audio/sfx-heartbeat-pulse.wav', 'audio/sfx-whoosh.wav'],
    visualLanguage: 'Breathing space, warm/moody color grading, smooth Ken Burns drift, subtle letterbox framing.',
    recommendedMotion: 'gentle fade transitions, restrained kinetic quotes, ambient soundscape ducking, heartbeat-pulse/cinematic-riser.',
    recommendedVideoEffects: ['sepia-flashback', 'warm-nostalgia', 'bw-to-color-reveal'],
    defaultIntroStyle: 'minimal-badge',
    defaultOutroStyle: 'minimal-banner',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['@remotion/light-leaks', '@remotion/noise'],
    keywords: ['cerita', 'kisah', 'story', 'nostalgia', 'sejarah', 'dokumenter', 'cinematic', 'film', 'perjalanan', 'refleksi'],
  },
  {
    id: 'product-promo',
    label: 'Product Promo / Commercial Launch',
    baseGenre: 'education',
    captionStyle: 'podcast-highlight',
    backdropStyle: 'dotted-grid',
    surfaceTheme: 'dark',
    surfaceStyle: 'liquid-glass',
    accentHex: '#6366f1',
    secondaryHex: '#06b6d4',
    fontFamily: 'Plus Jakarta Sans, Inter, -apple-system, BlinkMacSystemFont, sans-serif',
    pacing: 'fast',
    paletteRule: 'dark-luxury',
    visualLead: 'ui-mockup',
    emotion: 'energetic',
    recommendedCutaways: ['ui-mockup', 'stat', 'compare'],
    storyboardHint: 'Hook inside 1.5s, showcase 1 core benefit via stat/compare/ui-mockup, close with crisp CTA card.',
    recommendedBgmPath: 'audio/bgm-upbeat-pop.wav',
    recommendedLocalSfx: ['audio/sfx-camera-shutter.wav', 'audio/sfx-bass-drop.wav', 'audio/sfx-pop.wav', 'audio/sfx-chime.wav'],
    visualLanguage: 'Sharp hook within 1.5s, metric counters, crisp feature reveals, high-contrast Official AI CTA card.',
    recommendedMotion: 'hero-stat + compare cutaways, smooth slide/wipe transitions, upbeat SFX accents, camera-shutter.',
    recommendedVideoEffects: ['bw-to-color-reveal', 'glitch-snap'],
    defaultIntroStyle: 'headline-slam',
    defaultOutroStyle: 'official-ai-card',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['@remotion/transitions', '@remotion/three', '@remotion/rive'],
    keywords: ['promo', 'produk', 'iklan', 'launch', 'diskon', 'review', 'brand', 'jualan', 'product', 'startup', 'app'],
  },
  {
    id: 'editorial-poster-cutout',
    label: 'Editorial Kinetic Poster (3-Color Cutout)',
    baseGenre: 'cinematic',
    captionStyle: 'poster-editorial',
    backdropStyle: 'paper-grain',
    surfaceTheme: 'paper',
    surfaceStyle: 'solid',
    accentHex: '#e11d48',
    secondaryHex: '#0a0a0a',
    fontFamily: 'Plus Jakarta Sans, Inter, -apple-system, BlinkMacSystemFont, sans-serif',
    pacing: 'fast',
    paletteRule: 'tri-tone-poster',
    visualLead: 'metaphor-broll',
    emotion: 'authoritative',
    recommendedCutaways: ['visual-metaphor', 'quote'],
    storyboardHint: 'Strict 3-color rule (paper #f4f1ea, ink #0a0a0a, 1 crimson accent). Cutout B&W speaker over giant behind-subject word + circle shape, alternating with literal metaphor B-roll images per key noun.',
    recommendedBgmPath: 'audio/bgm-motivation-piano-drive.wav',
    recommendedLocalSfx: ['audio/sfx-whoosh.wav', 'audio/sfx-camera-shutter.wav', 'audio/sfx-sub-impact.wav', 'audio/sfx-typewriter-tick.wav'],
    visualLanguage: 'Magazine poster aesthetic: strict paper off-white, deep black, and single crimson accent; high-contrast B&W speaker cutout behind giant depth-poster headline; literal visual-metaphor B-roll frames.',
    recommendedMotion: 'crisp wipe/cut transitions, depth-poster with backdropShape circle/rect behind isolated subject, kinetic 2-tier editorial captions, Ken Burns metaphor cutaways.',
    recommendedVideoEffects: ['bw-dramatic', 'black-and-white', 'bw-to-color-reveal'],
    defaultIntroStyle: 'minimal-badge',
    defaultOutroStyle: 'minimal-banner',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['@remotion/paths', 'roughjs'],
    keywords: ['poster', 'editorial', 'majalah', 'kinetik', 'kinetic', 'cutout', 'aneh', 'jujur', 'karakter', 'reflektif', 'kertas', 'merah', 'monokrom', 'filosofi', 'opini', 'personal branding'],
  },
  {
    id: 'apple-glass-ui',
    label: 'Apple Keynote / Glassmorphic UI',
    baseGenre: 'education',
    captionStyle: 'edu-pill',
    backdropStyle: 'dotted-grid',
    surfaceTheme: 'dark',
    surfaceStyle: 'liquid-glass',
    accentHex: '#38bdf8',
    secondaryHex: '#f8fafc',
    fontFamily: 'Inter, -apple-system, BlinkMacSystemFont, sans-serif',
    pacing: 'steady',
    paletteRule: 'dark-luxury',
    visualLead: 'ui-mockup',
    emotion: 'luxury',
    recommendedCutaways: ['ui-mockup', 'stat', 'compare'],
    storyboardHint: 'Translate spoken concepts into clean floating liquid-glass UI cards (poll, rating slider, mini-timeline, CTA follow click) with smooth gentle springs.',
    recommendedBgmPath: 'audio/bgm-pulse.wav',
    recommendedLocalSfx: ['audio/sfx-pop.wav', 'audio/sfx-chime.wav', 'audio/sfx-whoosh.wav', 'audio/sfx-tick.wav'],
    visualLanguage: 'Clean keynote-inspired floating specular glass cards over deep navy dot-grid, crisp sans-serif hierarchy, interactive UI simulations (poll, slider, follow button).',
    recommendedMotion: 'soft damped springs, subtle vertical float, clean wipe/fade transitions, zero chaotic shake.',
    recommendedVideoEffects: ['bw-to-color-reveal'],
    defaultIntroStyle: 'minimal-badge',
    defaultOutroStyle: 'official-ai-card',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['@remotion/transitions', '@remotion/paths'],
    keywords: ['apple', 'keynote', 'glass', 'liquid glass', 'glassmorphism', 'elegan', 'iphone', 'minimalis mewah', 'ui bersih', 'gadget', 'clean ui'],
  },
  {
    id: 'dark-saas-motion',
    label: 'Dark SaaS / Bento UI Product Launch',
    baseGenre: 'education',
    captionStyle: 'saas-mixed',
    backdropStyle: 'spotlight-v',
    surfaceTheme: 'noir-spotlight',
    surfaceStyle: 'solid',
    accentHex: '#10b981',
    secondaryHex: '#f8fafc',
    fontFamily: 'Plus Jakarta Sans, Inter, -apple-system, BlinkMacSystemFont, sans-serif',
    mixedSerifItalic: true,
    pacing: 'fast',
    paletteRule: 'dark-luxury',
    visualLead: 'ui-mockup',
    emotion: 'energetic',
    recommendedCutaways: ['ui-mockup', 'steps', 'stat'],
    storyboardHint: 'Pair bold sans with serif italic emphasis words; show prompt-box, multitrack mini-timeline, star rating, and rounded framed footage under subtle V-spotlight backdrop.',
    recommendedBgmPath: 'audio/bgm-pulse.wav',
    recommendedLocalSfx: ['audio/sfx-tick.wav', 'audio/sfx-pop.wav', 'audio/sfx-highlight-swish.wav', 'audio/sfx-whoosh.wav'],
    visualLanguage: 'Dark charcoal + single emerald neon hairline accent, V-shaped achromatic spotlight cone, mixed sans-bold + serif-italic typography, sleek software UI mockups.',
    recommendedMotion: 'snappy precision springs, animated prompt typing, timeline playhead sweeps, crisp star/follow micro-interactions.',
    recommendedVideoEffects: ['glitch-snap', 'bw-to-color-reveal'],
    defaultIntroStyle: 'headline-slam',
    defaultOutroStyle: 'official-ai-card',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['@remotion/transitions', '@remotion/paths', 'shiki'],
    keywords: ['saas', 'linear', 'vercel', 'stripe', 'bento', 'dashboard', 'software', 'workflow', 'prompt', 'claude', 'chatgpt', 'automation', 'ai agent', 'developer', 'devtools'],
  },
  {
    id: 'vox-visual-essay',
    label: 'Visual Essay / Explainer Journalism',
    baseGenre: 'education',
    captionStyle: 'news-bar',
    backdropStyle: 'paper-grain',
    surfaceTheme: 'paper',
    surfaceStyle: 'solid',
    accentHex: '#d97706',
    secondaryHex: '#0f172a',
    fontFamily: 'Space Grotesk, Inter, Arial, sans-serif',
    pacing: 'steady',
    paletteRule: 'tri-tone-poster',
    visualLead: 'metaphor-broll',
    emotion: 'educational',
    recommendedCutaways: ['visual-metaphor', 'bar-chart', 'quote', 'compare'],
    storyboardHint: 'Build analytical clarity: combine highlighted documents/metaphor B-roll, annotated timelines, roughjs circles/arrows, and source-cited bar charts.',
    recommendedBgmPath: 'audio/bgm-investigative-tension.wav',
    recommendedLocalSfx: ['audio/sfx-typewriter-tick.wav', 'audio/sfx-highlight-swish.wav', 'audio/sfx-camera-shutter.wav', 'audio/sfx-whoosh.wav'],
    visualLanguage: 'Journalistic visual essay: textured paper backdrop, yellow/amber marker highlights, annotated evidence cards, clean data charts, crisp source citations.',
    recommendedMotion: 'methodical wipe transitions, hand-drawn roughjs underline/arrow reveals, calm push-ins on documents.',
    recommendedVideoEffects: ['black-and-white', 'sepia-flashback'],
    defaultIntroStyle: 'question-card',
    defaultOutroStyle: 'minimal-banner',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['roughjs', 'recharts', 'd3'],
    keywords: ['vox', 'essay', 'jurnalisme', 'analisis', 'riset', 'data', 'peta', 'geopolitik', 'fakta', 'dokumen', 'penjelasan mendalam', 'investigative'],
  },
  {
    id: 'dark-parallax-25d',
    label: 'Dark 2.5D / Mystery & Business History',
    baseGenre: 'cinematic',
    captionStyle: 'cinematic-minimal',
    backdropStyle: 'spotlight-v',
    surfaceTheme: 'noir-spotlight',
    surfaceStyle: 'solid',
    accentHex: '#f59e0b',
    secondaryHex: '#e2e8f0',
    fontFamily: 'Playfair Display, Georgia, Times New Roman, serif',
    mixedSerifItalic: true,
    pacing: 'steady',
    paletteRule: 'dark-luxury',
    visualLead: 'metaphor-broll',
    emotion: 'tension',
    recommendedCutaways: ['visual-metaphor', 'stat', 'quote'],
    storyboardHint: 'Use dramatic spotlight visual-metaphor frames with slow zoom push, tension-pulse vignettes, deep sub-impacts, and bold tabular metrics for turning points.',
    recommendedBgmPath: 'audio/bgm-investigative-tension.wav',
    recommendedLocalSfx: ['audio/sfx-cinematic-riser.wav', 'audio/sfx-sub-impact.wav', 'audio/sfx-heartbeat-pulse.wav', 'audio/sfx-whoosh.wav'],
    visualLanguage: 'Atmospheric noir storytelling: deep charcoal shadows, amber/gold highlights, slow-zoom metaphor stills, dramatic serif numbers and turning-point chapters.',
    recommendedMotion: 'slow parallax-style Ken Burns scaling, vignette-pulse on reveals, crisp chapter pills.',
    recommendedVideoEffects: ['bw-dramatic', 'tension-pulse', 'red-alert'],
    defaultIntroStyle: 'question-card',
    defaultOutroStyle: 'minimal-banner',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['@remotion/noise', '@remotion/paths'],
    keywords: ['misteri', 'kriminal', 'true crime', 'horor', 'konspirasi', 'skandal', 'tragedi', 'jatuh', 'bangkrut', 'empire', 'magnates', 'kekayaan', 'uang', 'bisnis gelap', 'sejarah perusahaan'],
  },
  {
    id: 'velocity-montage',
    label: 'Velocity / Beat-Sync Montage',
    baseGenre: 'meme',
    captionStyle: 'poster-editorial',
    backdropStyle: 'spotlight-v',
    surfaceTheme: 'dark',
    surfaceStyle: 'solid',
    accentHex: '#06b6d4',
    secondaryHex: '#f8fafc',
    fontFamily: 'Space Grotesk, Inter, Arial, sans-serif',
    pacing: 'hyper',
    paletteRule: 'high-contrast',
    visualLead: 'typography',
    emotion: 'energetic',
    recommendedCutaways: ['stat', 'visual-metaphor'],
    storyboardHint: 'Run analyze_audio_beats first; snap every cut, flash-cut, and speedRamp transition onto real beatMarkersSec.',
    recommendedBgmPath: 'audio/bgm-upbeat-pop.wav',
    recommendedLocalSfx: ['audio/sfx-bass-drop.wav', 'audio/sfx-whoosh.wav', 'audio/sfx-sub-impact.wav', 'audio/sfx-camera-shutter.wav'],
    visualLanguage: 'High-energy rhythmic cuts synced to audio beats, punch-fast-in/slow-mo-reveal ramps, sharp flash-cut frames, oversized kinetic words.',
    recommendedMotion: 'tight beat-locked zoom-punch transitions, micro-shake on drops, bars-snap framing.',
    recommendedVideoEffects: ['glitch-snap', 'bw-to-color-reveal'],
    defaultIntroStyle: 'headline-slam',
    defaultOutroStyle: 'subscribe-pill',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['@remotion/noise', '@remotion/transitions'],
    keywords: ['velocity', 'beat', 'montage', 'otomotif', 'mobil', 'motor', 'gym', 'fitness', 'workout', 'olahraga', 'event', 'konser', 'highlight', 'transisi cepat', 'jedag jedug'],
  },
  {
    id: 'paper-collage',
    label: 'Mixed-Media Paper Collage / Scrapbook',
    baseGenre: 'cinematic',
    captionStyle: 'poster-editorial',
    backdropStyle: 'paper-grain',
    surfaceTheme: 'paper',
    surfaceStyle: 'solid',
    accentHex: '#ea580c',
    secondaryHex: '#18181b',
    fontFamily: 'Space Grotesk, Inter, Arial, sans-serif',
    pacing: 'fast',
    paletteRule: 'vintage-warm',
    visualLead: 'metaphor-broll',
    emotion: 'nostalgia',
    recommendedCutaways: ['visual-metaphor', 'quote'],
    storyboardHint: 'Use stepped 12fps tactile motion on paper-frame metaphor cutaways with roughjs taped/scribbled annotations and tilted cutout frames.',
    recommendedBgmPath: 'audio/bgm-lofi-chill.wav',
    recommendedLocalSfx: ['audio/sfx-camera-shutter.wav', 'audio/sfx-typewriter-tick.wav', 'audio/sfx-pop.wav', 'audio/sfx-whoosh.wav'],
    visualLanguage: 'Tactile analog zine/scrapbook look: warm paper grain, angled photo frames, hand-drawn roughjs arrows and circles, stepped stop-motion rhythm.',
    recommendedMotion: 'stepped 12fps posterized motion for collage cutaways, playful tilt springs, camera-shutter snaps.',
    recommendedVideoEffects: ['sepia-flashback', 'warm-nostalgia'],
    defaultIntroStyle: 'minimal-badge',
    defaultOutroStyle: 'minimal-banner',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['roughjs', '@remotion/noise'],
    keywords: ['kolase', 'collage', 'scrapbook', 'zine', 'stop motion', 'guntingan', 'kliping', 'analog', 'retro', 'kreatif', 'seni', 'fashion', 'art', 'musik indie'],
  },
  {
    id: 'screencast-demo',
    label: 'Screencast / Interactive App Demo',
    baseGenre: 'education',
    captionStyle: 'saas-mixed',
    backdropStyle: 'dotted-grid',
    surfaceTheme: 'dark',
    surfaceStyle: 'liquid-glass',
    accentHex: '#818cf8',
    secondaryHex: '#38bdf8',
    fontFamily: 'JetBrains Mono, ui-monospace, SFMono-Regular, Menlo, monospace',
    mixedSerifItalic: false,
    pacing: 'steady',
    paletteRule: 'dark-luxury',
    visualLead: 'ui-mockup',
    emotion: 'educational',
    recommendedCutaways: ['ui-mockup', 'steps', 'compare'],
    storyboardHint: 'Highlight UI clicks with zoomEvents focused on action areas, pair code/commands with mono styling and numbered step cutaways.',
    recommendedBgmPath: 'audio/bgm-pulse.wav',
    recommendedLocalSfx: ['audio/sfx-tick.wav', 'audio/sfx-pop.wav', 'audio/sfx-chime.wav', 'audio/sfx-highlight-swish.wav'],
    visualLanguage: 'Clean developer demo look: crisp rounded app frames, monospace command accents, cursor-focused punch-ins, concise step indicators.',
    recommendedMotion: 'smooth focus zoom into UI regions, slide transitions between steps, crisp pop ticks on clicks.',
    recommendedVideoEffects: [],
    defaultIntroStyle: 'question-card',
    defaultOutroStyle: 'official-ai-card',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['shiki', 'katex', 'roughjs'],
    keywords: ['screencast', 'demo', 'screen recording', 'rekam layar', 'walkthrough', 'onboarding', 'fitur', 'ui demo', 'code demo', 'tutorial aplikasi', 'web app'],
  },
  {
    id: 'minimal-talking-head',
    label: 'Clean Minimalist Talking Head',
    baseGenre: 'podcast',
    captionStyle: 'podcast-highlight',
    backdropStyle: 'editorial-hairline',
    surfaceTheme: 'light',
    surfaceStyle: 'solid',
    accentHex: '#0284c7',
    secondaryHex: '#0f172a',
    fontFamily: 'Plus Jakarta Sans, Inter, -apple-system, BlinkMacSystemFont, sans-serif',
    pacing: 'steady',
    paletteRule: 'clean-light',
    visualLead: 'speaker',
    emotion: 'calm',
    recommendedCutaways: ['steps', 'quote', 'compare'],
    storyboardHint: 'Keep the speaker front and center; use crisp minimal light-surface pop-in cards and gentle jump-cuts only on dead air.',
    recommendedBgmPath: 'audio/bgm-lofi-chill.wav',
    recommendedLocalSfx: ['audio/sfx-pop.wav', 'audio/sfx-whoosh.wav', 'audio/sfx-chime.wav'],
    visualLanguage: 'Bright, approachable creator aesthetic (Ali Abdaal-inspired): airy off-white cards, readable dark ink, soft accent highlights, zero visual clutter.',
    recommendedMotion: 'gentle damped springs, subtle camera breathing, rare crisp full-screen diagram pauses.',
    recommendedVideoEffects: [],
    defaultIntroStyle: 'minimal-badge',
    defaultOutroStyle: 'official-ai-card',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['roughjs', '@remotion/paths'],
    keywords: ['minimalis', 'bersih', 'clean', 'santai', 'ali abdaal', 'produktivitas', 'productivity', 'curhat ringan', 'sharing', 'talk', 'vlog ngomong', 'self improvement'],
  },
  {
    id: 'calm-aesthetic',
    label: 'Calm Slow-Living / Vintage Film',
    baseGenre: 'cinematic',
    captionStyle: 'cinematic-minimal',
    backdropStyle: 'paper-grain',
    surfaceTheme: 'warm',
    surfaceStyle: 'solid',
    accentHex: '#d97706',
    secondaryHex: '#fef3c7',
    fontFamily: 'Playfair Display, Georgia, Times New Roman, serif',
    mixedSerifItalic: true,
    pacing: 'calm',
    paletteRule: 'vintage-warm',
    visualLead: 'speaker',
    emotion: 'calm',
    recommendedCutaways: ['quote', 'visual-metaphor'],
    storyboardHint: 'Minimize overlays and SFX; let natural sound, warm tones, long shots, and whisper-quiet minimal subtitles carry the mood.',
    recommendedBgmPath: 'audio/bgm-lofi-chill.wav',
    recommendedLocalSfx: ['audio/sfx-whoosh.wav'],
    visualLanguage: 'Warm unhurried film tone, understated serif captions, gentle nostalgia grade, generous breathing space.',
    recommendedMotion: 'very slow drift, soft cross-fades, zero aggressive zooms or pop SFX.',
    recommendedVideoEffects: ['warm-nostalgia', 'sepia-flashback'],
    defaultIntroStyle: 'minimal-badge',
    defaultOutroStyle: 'minimal-banner',
    officialAiCtaHandle: '@adamofficialai',
    recommendedLibraries: ['@remotion/light-leaks'],
    keywords: ['tenang', 'calm', 'aesthetic', 'slow living', 'kopi', 'kafe', 'kuliner', 'travel santai', 'asmr', 'hujan', 'study', 'morning routine', 'vintage', 'vhs', 'hangat', 'damai'],
  },
];

export interface AutoStyleDirectionBrief {
  archetype: CreativeStyleArchetype;
  matchedKeywords: string[];
  pacing: CreativePacingDial;
  paletteRule: CreativePaletteDial;
  visualLead: CreativeVisualLeadDial;
  emotion: CreativeEmotionDial;
  surfaceTheme: Exclude<SurfaceThemeMode, 'auto'>;
}

function matchesKeyword(lower: string, kw: string): boolean {
  const escaped = kw.toLowerCase().trim().replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  if (!escaped) return false;
  return new RegExp(`(?:^|[^a-z0-9])${escaped}(?:$|[^a-z0-9])`, 'i').test(lower);
}

export function autoDetectStyleArchetype(
  textHint: string,
  fallbackGenre?: VideoGenreProfile,
): CreativeStyleArchetype {
  const lower = (textHint ?? '').toLowerCase();
  let best: CreativeStyleArchetype | null = null;
  let bestScore = 0;
  for (const arch of STYLE_ARCHETYPES) {
    let score = 0;
    for (const kw of arch.keywords) {
      if (matchesKeyword(lower, kw)) {
        // Slightly reward multi-word / specific keywords (e.g. 'true crime', 'liquid glass')
        score += kw.includes(' ') ? 2 : 1;
      }
    }
    if (score > bestScore) {
      bestScore = score;
      best = arch;
    }
  }
  if (best) return best;
  if (fallbackGenre) {
    return STYLE_ARCHETYPES.find((a) => a.baseGenre === fallbackGenre) ?? STYLE_ARCHETYPES[3];
  }
  return STYLE_ARCHETYPES[3];
}

export function buildAutoStyleBrief(
  textHint: string,
  fallbackGenre?: VideoGenreProfile,
): AutoStyleDirectionBrief {
  const lower = (textHint ?? '').toLowerCase();
  const archetype = autoDetectStyleArchetype(textHint, fallbackGenre);
  const matchedKeywords = archetype.keywords.filter((kw) => matchesKeyword(lower, kw));
  return {
    archetype,
    matchedKeywords,
    pacing: archetype.pacing ?? 'steady',
    paletteRule: archetype.paletteRule ?? 'dark-luxury',
    visualLead: archetype.visualLead ?? 'hybrid',
    emotion: archetype.emotion ?? 'educational',
    surfaceTheme: archetype.surfaceTheme ?? 'dark',
  };
}

export function mergeHyphenatedCaptionCues(
  cues: readonly WordCaptionCue[],
): WordCaptionCue[] {
  const merged: WordCaptionCue[] = [];
  for (const cue of cues) {
    const token = cue.text.trim();
    if (!token || token === '-') {
      continue;
    }
    const startMs = Math.max(0, cue.startMs);
    const endMs = Math.max(startMs + 1, cue.endMs);
    const prev = merged[merged.length - 1];
    if (prev && (token.startsWith('-') || prev.text.endsWith('-'))) {
      prev.text = `${prev.text}${token}`;
      prev.endMs = Math.max(prev.endMs, endMs);
    } else {
      merged.push({ text: token, startMs, endMs });
    }
  }
  return merged;
}

export function buildCaptionPages(
  cues: readonly WordCaptionCue[],
  genre?: VideoGenreProfile,
  override?: DirectorProfileOverride,
): TikTokPage[] {
  const nonEmpty = mergeHyphenatedCaptionCues(cues);
  if (nonEmpty.length === 0) {
    return [];
  }
  const profile = resolveEffectiveDirectorProfile(genre, override);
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
  overrideCurrentMs?: number,
): TikTokPage | null {
  if (pages.length === 0) {
    return null;
  }
  const currentMs =
    typeof overrideCurrentMs === 'number' && Number.isFinite(overrideCurrentMs)
      ? Math.max(0, overrideCurrentMs)
      : (Math.max(0, frame) / Math.max(1, fps)) * 1000;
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
