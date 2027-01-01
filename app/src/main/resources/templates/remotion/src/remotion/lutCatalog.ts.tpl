import type { VideoGenreProfile } from './types';

export interface BuiltinLutPresetEntry {
  id: string;
  label: string;
  mood: string;
  genres: readonly string[];
}

/**
 * 24 built-in 3D LUT (.cube) presets generated on-the-fly in Daytona VM when passed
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
  { id: 'kodak-portra-400', label: 'Kodak Portra 400', mood: 'Airy pastel film stock with flattering warm natural skin tones', genres: ['podcast', 'lifestyle', 'calm-aesthetic'] },
  { id: 'fuji-velvia-vivid', label: 'Fuji Velvia 50 Vivid', mood: 'Lush saturated slide film with deep greens and vibrant highlights', genres: ['travel', 'storytelling', 'product-promo'] },
  { id: 'cinestill-800t', label: 'CineStill 800T Night', mood: 'Tungsten cyan-blue shadows with warm amber-red night highlights', genres: ['cinematic', 'dark-parallax-25d', 'velocity-montage'] },
  { id: 'arri-log-neutral', label: 'ARRI Clean Rec.709', mood: 'Balanced cinema neutral transform with smooth highlight roll-off', genres: ['cinematic', 'education', 'podcast'] },
  { id: 'fuji-acros-bw', label: 'Fuji Acros 100 B&W', mood: 'Refined monochrome film grain curve with deep rich blacks', genres: ['cinematic', 'editorial-poster-cutout', 'motivation'] },
  { id: 'wes-pastel', label: 'Pastel Editorial', mood: 'Airy warm yellow-pastel highlights with soft matte shadows', genres: ['paper-collage', 'storytelling', 'calm-aesthetic'] },
  { id: 'cross-process-y2k', label: 'Cross Process Y2K', mood: 'Retro shifted teal shadows and punchy yellow-magenta highlights', genres: ['meme', 'velocity-montage', 'paper-collage'] },
  { id: 'cafe-cream-warm', label: 'Cafe Cream Warm', mood: 'Cozy lifted shadows and warm espresso-amber midtones', genres: ['calm-aesthetic', 'podcast', 'lifestyle'] },
  { id: 'matrix-green-tech', label: 'Tech Green Grade', mood: 'Cool phosphor-emerald shadows with crisp cybernetic contrast', genres: ['dark-saas-motion', 'explainer-tech', 'screencast-demo'] },
  { id: 'rose-gold-glam', label: 'Rose Gold Glam', mood: 'Warm peach-rose highlights and luminous smooth skin contrast', genres: ['product-promo', 'lifestyle', 'motivation'] },
  { id: 'arctic-blue-crisp', label: 'Arctic Blue Crisp', mood: 'Glacial crisp whites and airy cool blue shadows for tech & travel', genres: ['explainer-tech', 'screencast-demo', 'product-promo'] },
  { id: 'sunset-magenta-film', label: 'Sunset Magenta Film', mood: 'Deep plum shadows paired with warm coral-magenta sky highlights', genres: ['velocity-montage', 'storytelling', 'product-promo'] },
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
  'vignette-heavy',
  'cool-slate-news',
  'warm-halation',
  'posterize-pop',
  'night-vision',
  'negative-invert',
  'mirror-h',
  'scanline-crt',
  'comic-edge',
  'high-clarity-pop',
];

export const BUILTIN_LOOK_PRESETS: readonly string[] = [
  'teal-orange-subtle',
  'clean-editorial-warm',
  'crisp-tech-cool',
  'film-matte',
  'golden-hour-glow',
  'moody-emerald',
  'warm-sepia-matte',
  'high-fashion-bw',
  'tokyo-neon',
  'nordic-cold',
  'sunset-magenta',
  'indie-amber',
  'desert-ochre',
  'velvet-noir',
  'broadcast-neutral',
  'cafe-latte',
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
  'telephone-old',
  'stadium-pa',
  'vinyl-lofi',
  'studio-broadcast',
  'bass-boost',
  'de-mud-voice',
  'robot-flanger',
  'whisper-soft',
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
      return 'kodak-portra-400';
    case 'storytelling':
      return 'warm-documentary';
    case 'calm-aesthetic':
      return 'cafe-cream-warm';
    case 'velocity-montage':
      return 'cinestill-800t';
    case 'explainer-tech':
    case 'dark-saas-motion':
    case 'product-promo':
      return 'clean-saas-crisp';
    default:
      return 'editorial-matte';
  }
}
