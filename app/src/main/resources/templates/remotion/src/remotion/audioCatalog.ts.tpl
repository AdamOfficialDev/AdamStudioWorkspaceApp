import type { VideoGenreProfile } from './types';

export type AudioLibraryKind = 'bgm' | 'sfx';

export interface PrebundledAudioEntry {
  id: string;
  kind: AudioLibraryKind;
  path: string;
  label: string;
  genres: readonly string[];
  mood: string;
}

/**
 * Complete pre-bundled local audio kit scaffolded under `public/audio/`.
 * Every entry is immediately playable via `staticFile(entry.path)` with zero
 * network dependency and zero extra generation rounds.
 */
export const PREBUNDLED_BGM_LIBRARY: readonly PrebundledAudioEntry[] = [
  {
    id: 'tech-pulse',
    kind: 'bgm',
    path: 'audio/bgm-pulse.wav',
    label: 'Tech Pulse',
    genres: ['education', 'explainer-tech', 'product-promo'],
    mood: 'Modern crisp pulse with steady drive',
  },
  {
    id: 'comedy-quirky',
    kind: 'bgm',
    path: 'audio/bgm-comedy-quirky.wav',
    label: 'Comedy Quirky',
    genres: ['meme', 'comedy-podcast'],
    mood: 'Playful bouncy pizzicato groove',
  },
  {
    id: 'investigative-tension',
    kind: 'bgm',
    path: 'audio/bgm-investigative-tension.wav',
    label: 'Investigative Tension',
    genres: ['politics-news', 'news', 'debate', 'documentary'],
    mood: 'Dark suspense pulse with broadcast tick',
  },
  {
    id: 'motivation-piano-drive',
    kind: 'bgm',
    path: 'audio/bgm-motivation-piano-drive.wav',
    label: 'Motivation Piano Drive',
    genres: ['motivation', 'education', 'storytelling'],
    mood: 'Rising emotional chords with warm lift',
  },
  {
    id: 'cinematic-rise',
    kind: 'bgm',
    path: 'audio/bgm-cinematic-rise.wav',
    label: 'Cinematic Rise',
    genres: ['cinematic', 'storytelling', 'motivation'],
    mood: 'Slow dramatic swell for emotional arcs',
  },
  {
    id: 'lofi-chill',
    kind: 'bgm',
    path: 'audio/bgm-lofi-chill.wav',
    label: 'Lo-Fi Chill',
    genres: ['podcast', 'storytelling', 'education'],
    mood: 'Warm relaxed crackle loop under speech',
  },
  {
    id: 'upbeat-pop',
    kind: 'bgm',
    path: 'audio/bgm-upbeat-pop.wav',
    label: 'Upbeat Pop',
    genres: ['product-promo', 'meme', 'lifestyle'],
    mood: 'Energetic bright hook and bounce',
  },
];

export const PREBUNDLED_SFX_LIBRARY: readonly PrebundledAudioEntry[] = [
  { id: 'whoosh', kind: 'sfx', path: 'audio/sfx-whoosh.wav', label: 'Whoosh', genres: ['education', 'podcast', 'cinematic', 'meme'], mood: 'Smooth scene transition sweep' },
  { id: 'pop', kind: 'sfx', path: 'audio/sfx-pop.wav', label: 'Pop', genres: ['education', 'meme', 'product-promo'], mood: 'Crisp UI / callout pop' },
  { id: 'chime', kind: 'sfx', path: 'audio/sfx-chime.wav', label: 'Chime', genres: ['education', 'motivation', 'product-promo'], mood: 'Bright takeaway / positive reveal' },
  { id: 'bass-drop', kind: 'sfx', path: 'audio/sfx-bass-drop.wav', label: 'Bass Drop', genres: ['meme', 'product-promo', 'cinematic'], mood: 'Heavy hook drop' },
  { id: 'tick', kind: 'sfx', path: 'audio/sfx-tick.wav', label: 'Tick', genres: ['education', 'politics-news'], mood: 'Subtle countdown / step tick' },
  { id: 'vine-boom', kind: 'sfx', path: 'audio/sfx-vine-boom.wav', label: 'Vine Boom', genres: ['meme', 'comedy-podcast'], mood: 'Classic punchline shock boom' },
  { id: 'record-scratch', kind: 'sfx', path: 'audio/sfx-record-scratch.wav', label: 'Record Scratch', genres: ['meme', 'comedy-podcast'], mood: 'Sudden freeze / plot-twist stop' },
  { id: 'sad-deflate', kind: 'sfx', path: 'audio/sfx-sad-deflate.wav', label: 'Sad Deflate', genres: ['meme', 'comedy-podcast'], mood: 'Comedic fail / wah-wah reaction' },
  { id: 'rimshot', kind: 'sfx', path: 'audio/sfx-rimshot.wav', label: 'Rimshot', genres: ['meme', 'comedy-podcast'], mood: 'Ba-dum-tss joke tag' },
  { id: 'censor-bleep', kind: 'sfx', path: 'audio/sfx-censor-bleep.wav', label: 'Censor Bleep', genres: ['meme', 'comedy-podcast', 'podcast'], mood: '1kHz comedic bleep' },
  { id: 'news-stinger', kind: 'sfx', path: 'audio/sfx-news-stinger.wav', label: 'News Stinger', genres: ['politics-news', 'news', 'debate'], mood: 'Authoritative broadcast chord stab' },
  { id: 'typewriter-tick', kind: 'sfx', path: 'audio/sfx-typewriter-tick.wav', label: 'Typewriter Tick', genres: ['politics-news', 'education', 'explainer-tech'], mood: 'Crisp quote / lower-third click' },
  { id: 'camera-shutter', kind: 'sfx', path: 'audio/sfx-camera-shutter.wav', label: 'Camera Shutter', genres: ['politics-news', 'product-promo', 'meme'], mood: 'Snapshot / freeze-frame click' },
  { id: 'highlight-swish', kind: 'sfx', path: 'audio/sfx-highlight-swish.wav', label: 'Highlight Swish', genres: ['education', 'explainer-tech', 'motivation'], mood: 'Clean diagram / keyword reveal' },
  { id: 'cinematic-riser', kind: 'sfx', path: 'audio/sfx-cinematic-riser.wav', label: 'Cinematic Riser', genres: ['cinematic', 'motivation', 'storytelling'], mood: 'Building tension before reveal' },
  { id: 'sub-impact', kind: 'sfx', path: 'audio/sfx-sub-impact.wav', label: 'Sub Impact', genres: ['cinematic', 'motivation', 'politics-news'], mood: 'Metallic deep dramatic hit' },
  { id: 'heartbeat-pulse', kind: 'sfx', path: 'audio/sfx-heartbeat-pulse.wav', label: 'Heartbeat Pulse', genres: ['cinematic', 'storytelling', 'politics-news'], mood: 'Emotional tension double-beat' },
];

export const AUDIO_LIBRARY_CATALOG: readonly PrebundledAudioEntry[] = [
  ...PREBUNDLED_BGM_LIBRARY,
  ...PREBUNDLED_SFX_LIBRARY,
];

export function resolveRecommendedBgmPath(genre?: VideoGenreProfile | string): string {
  switch ((genre ?? '').toLowerCase()) {
    case 'meme':
    case 'comedy-podcast':
      return 'audio/bgm-comedy-quirky.wav';
    case 'politics-news':
    case 'news':
    case 'debate':
      return 'audio/bgm-investigative-tension.wav';
    case 'motivation':
      return 'audio/bgm-motivation-piano-drive.wav';
    case 'cinematic':
    case 'storytelling':
      return 'audio/bgm-cinematic-rise.wav';
    case 'podcast':
      return 'audio/bgm-lofi-chill.wav';
    case 'product-promo':
      return 'audio/bgm-upbeat-pop.wav';
    default:
      return 'audio/bgm-pulse.wav';
  }
}

export function resolveRecommendedSfxPath(name: string): string {
  const clean = name.trim().toLowerCase();
  const hit = PREBUNDLED_SFX_LIBRARY.find((e) => e.id === clean);
  return hit ? hit.path : 'audio/sfx-pop.wav';
}
