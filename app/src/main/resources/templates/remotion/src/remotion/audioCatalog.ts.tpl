import type { VideoGenreProfile } from './types';

export type AudioLibraryKind = 'bgm' | 'sfx' | 'ambience';

export interface PrebundledAudioEntry {
  id: string;
  kind: AudioLibraryKind;
  path: string;
  label: string;
  genres: readonly string[];
  mood: string;
}

/**
 * Complete pre-bundled local stereo audio kit scaffolded under `public/audio/`.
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
  {
    id: 'corporate-clean',
    kind: 'bgm',
    path: 'audio/bgm-corporate-clean.wav',
    label: 'Corporate Clean',
    genres: ['explainer-tech', 'dark-saas-motion', 'product-promo'],
    mood: 'Optimistic modern brand presentation groove',
  },
  {
    id: 'dark-synthwave',
    kind: 'bgm',
    path: 'audio/bgm-dark-synthwave.wav',
    label: 'Dark Synthwave',
    genres: ['dark-parallax-25d', 'velocity-montage', 'explainer-tech'],
    mood: 'Moody retro-futuristic night pulse',
  },
  {
    id: 'acoustic-warm',
    kind: 'bgm',
    path: 'audio/bgm-acoustic-warm.wav',
    label: 'Acoustic Warm',
    genres: ['storytelling', 'lifestyle', 'calm-aesthetic', 'podcast'],
    mood: 'Intimate organic warmth for authentic stories',
  },
  {
    id: 'epic-trailer',
    kind: 'bgm',
    path: 'audio/bgm-epic-trailer.wav',
    label: 'Epic Trailer',
    genres: ['cinematic', 'motivation', 'product-promo'],
    mood: 'Heavy dramatic build for trailer-grade moments',
  },
  {
    id: 'ambient-pad',
    kind: 'bgm',
    path: 'audio/bgm-ambient-pad.wav',
    label: 'Ambient Pad',
    genres: ['calm-aesthetic', 'documentary', 'podcast', 'vox-visual-essay'],
    mood: 'Airy minimalist bed under reflective speech',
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
  { id: 'swoosh-fast', kind: 'sfx', path: 'audio/sfx-swoosh-fast.wav', label: 'Swoosh Fast', genres: ['velocity-montage', 'product-promo', 'meme'], mood: 'Snappy whip-pan / fast cut swoosh' },
  { id: 'glitch-zap', kind: 'sfx', path: 'audio/sfx-glitch-zap.wav', label: 'Glitch Zap', genres: ['dark-parallax-25d', 'explainer-tech', 'meme'], mood: 'Digital stutter / RGB glitch hit' },
  { id: 'cash-register', kind: 'sfx', path: 'audio/sfx-cash-register.wav', label: 'Cash Register', genres: ['product-promo', 'education', 'meme'], mood: 'Classic ka-ching revenue / money reveal' },
  { id: 'notification-ping', kind: 'sfx', path: 'audio/sfx-notification-ping.wav', label: 'Notification Ping', genres: ['explainer-tech', 'dark-saas-motion', 'product-promo'], mood: 'Clean two-tone mobile alert ping' },
  { id: 'page-flip', kind: 'sfx', path: 'audio/sfx-page-flip.wav', label: 'Page Flip', genres: ['paper-collage', 'vox-visual-essay', 'education'], mood: 'Tactile paper / chapter turn' },
  { id: 'keyboard-tap', kind: 'sfx', path: 'audio/sfx-keyboard-tap.wav', label: 'Keyboard Tap', genres: ['screencast-demo', 'dark-saas-motion', 'explainer-tech'], mood: 'Mechanical key click accent' },
  { id: 'alarm-buzz', kind: 'sfx', path: 'audio/sfx-alarm-buzz.wav', label: 'Alarm Buzz', genres: ['politics-news', 'meme', 'education'], mood: 'Urgent warning / red-alert buzz' },
  { id: 'clock-tick', kind: 'sfx', path: 'audio/sfx-clock-tick.wav', label: 'Clock Tick', genres: ['storytelling', 'cinematic', 'politics-news'], mood: 'Crisp suspense countdown tick' },
  { id: 'level-up', kind: 'sfx', path: 'audio/sfx-level-up.wav', label: 'Level Up', genres: ['education', 'meme', 'product-promo'], mood: 'Ascending 4-note achievement chime' },
  { id: 'error-buzz', kind: 'sfx', path: 'audio/sfx-error-buzz.wav', label: 'Error Buzz', genres: ['meme', 'education', 'screencast-demo'], mood: 'Double low buzzer for wrong answer / myth' },
  { id: 'sad-trombone', kind: 'sfx', path: 'audio/sfx-sad-trombone.wav', label: 'Sad Trombone', genres: ['meme', 'comedy-podcast'], mood: 'Classic descending brass fail cue' },
  { id: 'slide-whistle', kind: 'sfx', path: 'audio/sfx-slide-whistle.wav', label: 'Slide Whistle', genres: ['meme', 'comedy-podcast'], mood: 'Playful rising/falling comedy whistle' },
  { id: 'boing', kind: 'sfx', path: 'audio/sfx-boing.wav', label: 'Boing', genres: ['meme', 'comedy-podcast'], mood: 'Bouncy cartoon spring reaction' },
  { id: 'crowd-laugh', kind: 'sfx', path: 'audio/sfx-crowd-laugh.wav', label: 'Crowd Laugh', genres: ['meme', 'comedy-podcast', 'podcast'], mood: 'Warm studio chuckle reaction burst' },
  { id: 'crickets', kind: 'sfx', path: 'audio/sfx-crickets.wav', label: 'Crickets', genres: ['meme', 'comedy-podcast'], mood: 'Awkward silence cricket chirps' },
  { id: 'slap', kind: 'sfx', path: 'audio/sfx-slap.wav', label: 'Slap', genres: ['meme', 'comedy-podcast'], mood: 'Sharp punchy comedy impact snap' },
  { id: 'awkward-silence', kind: 'sfx', path: 'audio/sfx-awkward-silence.wav', label: 'Awkward Silence', genres: ['meme', 'comedy-podcast', 'podcast'], mood: 'Subtle tense hush + glass ring sting' },
  { id: 'motor-hum', kind: 'sfx', path: 'audio/sfx-motor-hum.wav', label: 'Motor Hum', genres: ['education', 'explainer-tech'], mood: 'Electric motor / drum spin-up hum' },
  { id: 'gear-click', kind: 'sfx', path: 'audio/sfx-gear-click.wav', label: 'Gear Click', genres: ['education', 'explainer-tech'], mood: 'Precision ratchet / mechanical gear click' },
  { id: 'water-flow', kind: 'sfx', path: 'audio/sfx-water-flow.wav', label: 'Water Flow', genres: ['education', 'explainer-tech', 'calm-aesthetic'], mood: 'Running water stream & subtle droplets' },
  { id: 'bubble-pop', kind: 'sfx', path: 'audio/sfx-bubble-pop.wav', label: 'Bubble Pop', genres: ['education', 'meme', 'explainer-tech'], mood: 'Crisp soap/liquid bubble pop' },
  { id: 'solenoid-click', kind: 'sfx', path: 'audio/sfx-solenoid-click.wav', label: 'Solenoid Click', genres: ['education', 'explainer-tech'], mood: 'Electromechanical relay/valve snap' },
  { id: 'steam-hiss', kind: 'sfx', path: 'audio/sfx-steam-hiss.wav', label: 'Steam Hiss', genres: ['education', 'explainer-tech', 'cinematic'], mood: 'Pressurized steam / air release hiss' },
  { id: 'hydraulic-whoosh', kind: 'sfx', path: 'audio/sfx-hydraulic-whoosh.wav', label: 'Hydraulic Whoosh', genres: ['education', 'explainer-tech', 'cinematic'], mood: 'Heavy mechanical piston sweep' },
  { id: 'electric-spark', kind: 'sfx', path: 'audio/sfx-electric-spark.wav', label: 'Electric Spark', genres: ['explainer-tech', 'education', 'meme'], mood: 'Crisp electrical arc/spark zap' },
];

export const PREBUNDLED_AMBIENCE_LIBRARY: readonly PrebundledAudioEntry[] = [
  { id: 'studio-air', kind: 'ambience', path: 'audio/amb-studio-air.wav', label: 'Studio Air', genres: ['podcast', 'education', 'politics-news'], mood: 'Clean subtle room tone bed' },
  { id: 'warm-room', kind: 'ambience', path: 'audio/amb-warm-room.wav', label: 'Warm Room', genres: ['podcast', 'storytelling', 'motivation'], mood: 'Intimate low warm room ambience' },
  { id: 'soft-rain', kind: 'ambience', path: 'audio/amb-soft-rain.wav', label: 'Soft Rain', genres: ['cinematic', 'calm-aesthetic', 'storytelling'], mood: 'Gentle stereo rainfall bed' },
  { id: 'mechanical-bed', kind: 'ambience', path: 'audio/amb-mechanical-bed.wav', label: 'Mechanical Bed', genres: ['education', 'explainer-tech'], mood: 'Steady quiet appliance/turbine hum' },
];

export const AUDIO_LIBRARY_CATALOG: readonly PrebundledAudioEntry[] = [
  ...PREBUNDLED_BGM_LIBRARY,
  ...PREBUNDLED_SFX_LIBRARY,
  ...PREBUNDLED_AMBIENCE_LIBRARY,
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
    case 'dark-saas-motion':
    case 'screencast-demo':
      return 'audio/bgm-corporate-clean.wav';
    case 'dark-parallax-25d':
    case 'velocity-montage':
      return 'audio/bgm-dark-synthwave.wav';
    case 'calm-aesthetic':
      return 'audio/bgm-ambient-pad.wav';
    default:
      return 'audio/bgm-pulse.wav';
  }
}

export function resolveRecommendedSfxPath(name: string): string {
  const clean = name.trim().toLowerCase();
  const hit = PREBUNDLED_SFX_LIBRARY.find((e) => e.id === clean);
  return hit ? hit.path : 'audio/sfx-pop.wav';
}

export function resolveRecommendedAmbiencePath(genre?: VideoGenreProfile | string): string {
  switch ((genre ?? '').toLowerCase()) {
    case 'cinematic':
    case 'storytelling':
    case 'calm-aesthetic':
      return 'audio/amb-soft-rain.wav';
    case 'explainer-tech':
      return 'audio/amb-mechanical-bed.wav';
    case 'motivation':
      return 'audio/amb-warm-room.wav';
    default:
      return 'audio/amb-studio-air.wav';
  }
}
