import type { VideoGenreProfile } from './types';

export interface BuiltinLutPresetEntry {
  id: string;
  label: string;
  mood: string;
  genres: readonly string[];
}

/**
 * 12 built-in 3D LUT (.cube) presets generated on-the-fly in Daytona VM when passed
 * to `sandbox_video_clipper(action="cut_clip", lutPreset="<id>", lutIntensity=0.85)`.
 * Baked in a single fast FFmpeg `lut3d` pass with zero runtime CPU cost in Remotion.
 */
export const BUILTIN_LUT_CATALOG: readonly BuiltinLutPresetEntry[] = [
  { id: 'kodak-2383', label: 'Kodak 2383 Print', mood: 'Rich cinematic film print with warm highlights and anchored shadows', genres: ['cinematic', 'storytelling', 'motivation'] },
  { id: 'fuji-eternal', label: 'Fuji Eterna Soft', mood: 'Gentle cyan-emerald shadows and flattering soft skin tones', genres: ['documentary', 'podcast', 'calm-aesthetic'] },
  { id: 'teal-orange-cinema', label: 'Teal & Orange Cinema', mood: 'Blockbuster teal shadows balanced against warm amber highlights', genres: ['cinematic', 'product-promo', 'velocity-montage'] },
  { id: 'moody-noir', label: 'Moody Noir Ink', mood: 'Deep crushed shadows, cool slate mids, dramatic contrast', genres: ['politics-news', 'debate', 'cinematic'] },
  { id: 'golden-hour', label: 'Golden Hour Glow', mood: 'Warm sunset amber lift with gentle nostalgic fade', genres: ['storytelling', 'lifestyle', 'motivation'] },
  { id: 'warm-documentary', label: 'Warm Documentary', mood: 'Balanced editorial warmth with authentic skin tones', genres: ['education', 'podcast', 'vox-visual-essay'] },
  { id: 'clean-saas-crisp', label: 'Clean SaaS Crisp', mood: 'Neutral bright whites, subtle cool precision, sharp midtones', genres: ['explainer-tech', 'dark-saas-motion', 'screencast-demo'] },
  { id: 'vintage-polaroid', label: 'Vintage Polaroid', mood: 'Faded creamy blacks, nostalgic yellow-warm highlights', genres: ['meme', 'paper-collage', 'storytelling'] },
  { id: 'cyber-cool-night', label: 'Cyber Cool Night', mood: 'Deep electric blue-cyan shadows with crisp high contrast', genres: ['dark-parallax-25d', 'product-promo', 'explainer-tech'] },
  { id: 'editorial-matte', label: 'Editorial Matte', mood: 'Magazine matte tone curve with restrained greens and crisp ink', genres: ['editorial-poster-cutout', 'vox-visual-essay', 'podcast'] },
  { id: 'horror-desat-cold', label: 'Cold Suspense', mood: 'Desaturated steel teal-green shadows for tension and news', genres: ['politics-news', 'debate', 'investigative'] },
  { id: 'bleach-bypass', label: 'Bleach Bypass', mood: 'Gritty high-contrast silver retention with muted saturation', genres: ['cinematic', 'motivation', 'politics-news'] },
];

export const BUILTIN_VIDEO_FX_PRESETS: readonly string[] = [
  'bw-dramatic',
  'sepia-vintage',
  'high-contrast-news',
  'rgb-split',
  'film-grain',
  'vhs-retro',
  'crisp-sharpen',
  'duotone-cobalt',
  'duotone-crimson',
  'dreamy-soft',
];

export const BUILTIN_AUDIO_FX_PRESETS: readonly string[] = [
  'radio-eq',
  'dramatic-echo',
  'podcast-warm',
  'deep-voice',
  'chipmunk',
  'megaphone',
  'hall-reverb',
  'underwater-muffled',
];

export function resolveRecommendedLutPreset(genre?: VideoGenreProfile | string): string {
  switch ((genre ?? '').toLowerCase()) {
    case 'cinematic':
    case 'motivation':
      return 'kodak-2383';
    case 'meme':
    case 'comedy-podcast':
      return 'vintage-polaroid';
    case 'politics-news':
    case 'news':
    case 'debate':
      return 'horror-desat-cold';
    case 'podcast':
    case 'storytelling':
      return 'warm-documentary';
    case 'explainer-tech':
    case 'dark-saas-motion':
    case 'product-promo':
      return 'clean-saas-crisp';
    default:
      return 'editorial-matte';
  }
}
