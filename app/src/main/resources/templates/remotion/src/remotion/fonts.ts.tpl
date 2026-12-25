import { loadFont as loadBangers } from '@remotion/google-fonts/Bangers';
import { loadFont as loadInter } from '@remotion/google-fonts/Inter';
import { loadFont as loadJetBrainsMono } from '@remotion/google-fonts/JetBrainsMono';
import { loadFont as loadPlayfairDisplay } from '@remotion/google-fonts/PlayfairDisplay';
import { loadFont as loadPlusJakartaSans } from '@remotion/google-fonts/PlusJakartaSans';
import { loadFont as loadSpaceGrotesk } from '@remotion/google-fonts/SpaceGrotesk';
import type { VideoGenreProfile } from './types';

export type GenreFontRole =
  | 'education'
  | 'meme'
  | 'podcast'
  | 'cinematic'
  | 'news'
  | 'mono'
  | 'editorial-serif';

const loadedFamilies: Partial<Record<GenreFontRole, string>> = {};

const FALLBACK_STACKS: Record<GenreFontRole, string> = {
  education: 'Plus Jakarta Sans, Inter, -apple-system, BlinkMacSystemFont, sans-serif',
  meme: 'Bangers, Impact, Arial Black, sans-serif',
  podcast: 'Inter, -apple-system, BlinkMacSystemFont, sans-serif',
  cinematic: 'Playfair Display, Georgia, Times New Roman, serif',
  news: 'Space Grotesk, Inter, Arial, sans-serif',
  mono: 'JetBrains Mono, ui-monospace, SFMono-Regular, Menlo, monospace',
  'editorial-serif': 'Playfair Display, Georgia, Times New Roman, serif',
};

function safeLoad(role: GenreFontRole, loader: () => { fontFamily: string }): string {
  if (loadedFamilies[role]) {
    return `${loadedFamilies[role]}, ${FALLBACK_STACKS[role]}`;
  }
  try {
    const res = loader();
    if (res && typeof res.fontFamily === 'string' && res.fontFamily.trim().length > 0) {
      loadedFamilies[role] = res.fontFamily.trim();
      return `${res.fontFamily.trim()}, ${FALLBACK_STACKS[role]}`;
    }
  } catch {
    // Graceful fallback in offline/restricted CPU renderers
  }
  return FALLBACK_STACKS[role];
}

export function getGenreFontFamily(role?: VideoGenreProfile | GenreFontRole): string {
  switch (role) {
    case 'meme':
      return safeLoad('meme', () =>
        loadBangers('normal', { weights: ['400'], subsets: ['latin'], ignoreTooManyRequestsWarning: true }),
      );
    case 'cinematic':
      return safeLoad('cinematic', () =>
        loadPlayfairDisplay('normal', { weights: ['600', '700', '800'], subsets: ['latin'], ignoreTooManyRequestsWarning: true }),
      );
    case 'editorial-serif':
      return safeLoad('editorial-serif', () =>
        loadPlayfairDisplay('italic', { weights: ['600', '700', '800'], subsets: ['latin'], ignoreTooManyRequestsWarning: true }),
      );
    case 'news':
      return safeLoad('news', () =>
        loadSpaceGrotesk('normal', { weights: ['600', '700'], subsets: ['latin'], ignoreTooManyRequestsWarning: true }),
      );
    case 'podcast':
      return safeLoad('podcast', () =>
        loadInter('normal', { weights: ['600', '700', '800', '900'], subsets: ['latin'], ignoreTooManyRequestsWarning: true }),
      );
    case 'mono':
      return safeLoad('mono', () =>
        loadJetBrainsMono('normal', { weights: ['600', '700'], subsets: ['latin'], ignoreTooManyRequestsWarning: true }),
      );
    case 'education':
    default:
      return safeLoad('education', () =>
        loadPlusJakartaSans('normal', { weights: ['600', '700', '800'], subsets: ['latin'], ignoreTooManyRequestsWarning: true }),
      );
  }
}

export function getSerifItalicFontFamily(): string {
  return getGenreFontFamily('editorial-serif');
}
