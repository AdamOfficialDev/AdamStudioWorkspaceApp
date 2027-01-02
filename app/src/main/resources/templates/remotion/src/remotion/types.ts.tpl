import { VOICEOVER_AUDIO_PATH, VOICEOVER_DURATION_FRAMES } from './captions';
import type { DirectorProfileOverride, SurfaceThemeMode } from './director';

export type AspectPreset = '9:16' | '16:9' | '1:1' | '4:5';
export type VideoLayoutMode = 'standard' | 'social';
export type VideoGenreProfile = 'education' | 'meme' | 'podcast' | 'cinematic';

export interface SceneMarker {
  name: string;
  from: number;
  durationInFrames: number;
}

export type MainVideoProps = {
  title: string;
  subtitle: string;
  badgeText: string;
  ctaLabel: string;
  accentHex: string;
  secondaryHex: string;
  aspect: AspectPreset;
  layoutMode: VideoLayoutMode;
  genreProfile: VideoGenreProfile;
  surfaceTheme?: SurfaceThemeMode;
  directorOverride?: DirectorProfileOverride;
  bgmPath: string;
  bgmVolume: number;
  sfxVolume: number;
  voiceoverPath: string;
  voiceoverVolume: number;
  showCaptions: boolean;
  muted: boolean;
  showWaveform: boolean;
  activeClipId?: string;
  useProxy?: boolean;
  ambienceTrack?: import('./edl').EdlAmbienceTrack;
  bgmDrops?: import('./edl').EdlBgmDrop[];
  bgmSegments?: import('./edl').EdlBgmSegment[];
  bgmVolumeKeyframes?: import('./edl').EdlAudioKeyframe[];
  storyboard?: readonly import('./scenes/StoryboardEngine').StoryboardSceneSpec[];
}

export const DEFAULT_OFFICIAL_AI_CTA_HANDLE = '@adamofficialai';
export const DEFAULT_OFFICIAL_AI_CTA_TAGLINE = 'Ikuti @adamofficialai untuk video berikutnya';

export const ASPECT_DIMENSIONS: Record<AspectPreset, { width: number; height: number; label: string }> = {
  '9:16': { width: 1080, height: 1920, label: 'Reels / TikTok 9:16' },
  '16:9': { width: 1920, height: 1080, label: 'YouTube 16:9' },
  '1:1': { width: 1080, height: 1080, label: 'Square 1:1' },
  '4:5': { width: 1080, height: 1350, label: 'Feed 4:5' },
};

export const DEFAULT_VIDEO_PROPS: MainVideoProps = {
  title: {{ESCAPED_TITLE}},
  subtitle: 'Frame-accurate kinetic motion & synchronized audio built with Remotion',
  badgeText: 'REMOTION STUDIO',
  ctaLabel: 'Ikuti @adamofficialai',
  accentHex: '#6366f1',
  secondaryHex: '#06b6d4',
  aspect: '9:16',
  layoutMode: 'standard',
  genreProfile: 'education',
  bgmPath: 'audio/bgm-pulse.wav',
  bgmVolume: 0.42,
  sfxVolume: 0.55,
  voiceoverPath: VOICEOVER_AUDIO_PATH,
  voiceoverVolume: 0.96,
  showCaptions: true,
  muted: false,
  showWaveform: true,
};

export const CTA_SCENE_DURATION = Math.max(
  60,
  VOICEOVER_DURATION_FRAMES > 0 ? VOICEOVER_DURATION_FRAMES + 20 - 120 : 60,
);

export const VIDEO_SCENES: SceneMarker[] = [
  { name: 'Hook', from: 0, durationInFrames: 65 },
  { name: 'Showcase', from: 55, durationInFrames: 75 },
  { name: 'CTA', from: 120, durationInFrames: CTA_SCENE_DURATION },
];

export const TOTAL_VIDEO_FRAMES = VIDEO_SCENES.reduce(
  (maxEnd, sc) => Math.max(maxEnd, sc.from + sc.durationInFrames),
  180,
);
