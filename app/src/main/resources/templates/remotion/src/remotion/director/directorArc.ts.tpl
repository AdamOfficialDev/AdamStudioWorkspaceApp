import type { WordCaptionCue } from '../captions';
import type { VideoGenreProfile } from '../types';

export type EmotionalArcMood =
  | 'humor'
  | 'tension'
  | 'motivation'
  | 'technical'
  | 'calm';

export interface EmotionalArcSegment {
  id: string;
  fromSec: number;
  endSec: number;
  durationSec: number;
  mood: EmotionalArcMood;
  suggestedGenre: VideoGenreProfile;
  energyScore: number;
  recommendedBgmPath: string;
  recommendedSfxStyle: string;
  recommendedAmbiencePath: string;
  matchedKeywords: string[];
  pacingHint: 'fast' | 'medium' | 'slow-breath';
}

const MOOD_KEYWORDS: Record<Exclude<EmotionalArcMood, 'calm'>, readonly string[]> = {
  humor: [
    'lucu', 'ngakak', 'kocak', 'haha', 'wkwk', 'receh', 'lawak', 'joke', 'funny',
    'laugh', 'cringe', 'awkward', 'salah', 'gagal', 'parah', 'bocah', 'anjir',
    'astaga', 'meme', 'troll', 'plot twist',
  ],
  tension: [
    'bahaya', 'awas', 'takut', 'seram', 'hati-hati', 'ancaman', 'rahasia', 'shock',
    'kaget', 'konflik', 'masalah', 'krisis', 'darurat', 'danger', 'warning', 'risk',
    'scary', 'mistake', 'fail', 'error', 'viral', 'panic', 'stop', 'jangan',
  ],
  motivation: [
    'sukses', 'bangkit', 'berhasil', 'mimpi', 'tujuan', 'disiplin', 'konsisten',
    'fokus', 'semangat', 'juang', 'menang', 'future', 'dream', 'growth', 'focus',
    'believe', 'achieve', 'power', 'winner', 'level up', 'ubah', 'hidup', 'masa depan',
  ],
  technical: [
    'mesin', 'motor', 'gear', 'air', 'tekanan', 'pompa', 'rpm', 'volt', 'listrik',
    'sistem', 'algoritma', 'data', 'proses', 'cara kerja', 'komponen', 'sensor',
    'katup', 'valve', 'flow', 'circuit', 'engine', 'physics', 'formula', 'persen',
    'step', 'tahap', 'lapisan', 'modul', 'arsitektur',
  ],
};

const MOOD_DEFAULTS: Record<
  EmotionalArcMood,
  {
    genre: VideoGenreProfile;
    bgm: string;
    sfx: string;
    ambience: string;
    pacing: 'fast' | 'medium' | 'slow-breath';
  }
> = {
  humor: {
    genre: 'meme',
    bgm: 'audio/bgm-comedy-quirky.wav',
    sfx: 'boing',
    ambience: 'audio/amb-warm-room.wav',
    pacing: 'fast',
  },
  tension: {
    genre: 'cinematic',
    bgm: 'audio/bgm-investigative-tension.wav',
    sfx: 'cinematic-riser',
    ambience: 'audio/amb-studio-air.wav',
    pacing: 'fast',
  },
  motivation: {
    genre: 'cinematic',
    bgm: 'audio/bgm-motivation-piano-drive.wav',
    sfx: 'sub-impact',
    ambience: 'audio/amb-studio-air.wav',
    pacing: 'medium',
  },
  technical: {
    genre: 'education',
    bgm: 'audio/bgm-corporate-clean.wav',
    sfx: 'gear-click',
    ambience: 'audio/amb-mechanical-bed.wav',
    pacing: 'medium',
  },
  calm: {
    genre: 'podcast',
    bgm: 'audio/bgm-lofi-chill.wav',
    sfx: 'page-flip',
    ambience: 'audio/amb-warm-room.wav',
    pacing: 'slow-breath',
  },
};

function genreFallbackMood(baseGenre?: VideoGenreProfile): EmotionalArcMood {
  switch (baseGenre) {
    case 'meme':
      return 'humor';
    case 'news':
      return 'tension';
    case 'cinematic':
      return 'motivation';
    case 'education':
      return 'technical';
    case 'podcast':
    default:
      return 'calm';
  }
}

function scoreWindowText(text: string): {
  mood: EmotionalArcMood;
  energyScore: number;
  matched: string[];
} {
  const lower = ` ${text.toLowerCase()} `;
  let bestMood: EmotionalArcMood = 'calm';
  let bestHits: string[] = [];

  (Object.keys(MOOD_KEYWORDS) as Array<Exclude<EmotionalArcMood, 'calm'>>).forEach((mood) => {
    const words = MOOD_KEYWORDS[mood];
    const hits: string[] = [];
    for (let i = 0; i < words.length; i += 1) {
      const kw = words[i];
      if (lower.includes(kw)) {
        hits.push(kw);
      }
    }
    if (hits.length > bestHits.length) {
      bestHits = hits;
      bestMood = mood;
    }
  });

  const exclamations = (text.match(/[!?]/g) ?? []).length;
  const wordCount = Math.max(1, text.trim().split(/\s+/).filter(Boolean).length);
  const baseEnergy =
    bestMood === 'humor' || bestMood === 'tension'
      ? 0.72
      : bestMood === 'motivation'
        ? 0.65
        : bestMood === 'technical'
          ? 0.52
          : 0.35;
  const energyScore = Math.max(
    0.15,
    Math.min(1, baseEnergy + bestHits.length * 0.08 + Math.min(0.2, exclamations * 0.06) + Math.min(0.1, wordCount * 0.004)),
  );
  return { mood: bestMood, energyScore, matched: bestHits.slice(0, 5) };
}

/**
 * Splits a transcript timeline into coherent per-segment emotional arcs
 * so videos that shift (e.g. funny -> serious -> motivational) automatically
 * get matching BGM mood segments, SFX styles, ambience beds, and pacing.
 */
export function planEmotionalArcSegments(
  cues: readonly WordCaptionCue[] | undefined,
  totalDurationSec: number,
  baseGenre?: VideoGenreProfile,
  windowSec = 8.0,
): EmotionalArcSegment[] {
  const safeTotal = Math.max(1, Number.isFinite(totalDurationSec) ? totalDurationSec : 1);
  const fallbackMood = genreFallbackMood(baseGenre);
  if (!Array.isArray(cues) || cues.length === 0) {
    const d = MOOD_DEFAULTS[fallbackMood];
    return [
      {
        id: 'arc-1',
        fromSec: 0,
        endSec: Number(safeTotal.toFixed(2)),
        durationSec: Number(safeTotal.toFixed(2)),
        mood: fallbackMood,
        suggestedGenre: d.genre,
        energyScore: 0.5,
        recommendedBgmPath: d.bgm,
        recommendedSfxStyle: d.sfx,
        recommendedAmbiencePath: d.ambience,
        matchedKeywords: [],
        pacingHint: d.pacing,
      },
    ];
  }

  const win = Math.max(3, Math.min(20, Number.isFinite(windowSec) ? windowSec : 8));
  const rawBuckets: EmotionalArcSegment[] = [];
  let cursor = 0;
  let idx = 0;
  while (cursor < safeTotal - 0.1) {
    const end = Math.min(safeTotal, cursor + win);
    const bucketText = cues
      .filter((c) => {
        if (!c || !Number.isFinite(c.startMs)) return false;
        const sec = c.startMs / 1000;
        return sec >= cursor && sec < end;
      })
      .map((c) => (c.text ?? '').trim())
      .join(' ');
    const scored = bucketText.length > 0
      ? scoreWindowText(bucketText)
      : { mood: fallbackMood, energyScore: 0.4, matched: [] };
    const effectiveMood = scored.matched.length > 0 ? scored.mood : fallbackMood;
    const d = MOOD_DEFAULTS[effectiveMood];
    rawBuckets.push({
      id: `arc-${idx + 1}`,
      fromSec: Number(cursor.toFixed(2)),
      endSec: Number(end.toFixed(2)),
      durationSec: Number((end - cursor).toFixed(2)),
      mood: effectiveMood,
      suggestedGenre: d.genre,
      energyScore: Number(scored.energyScore.toFixed(2)),
      recommendedBgmPath: d.bgm,
      recommendedSfxStyle: d.sfx,
      recommendedAmbiencePath: d.ambience,
      matchedKeywords: scored.matched,
      pacingHint: d.pacing,
    });
    cursor = end;
    idx += 1;
  }

  // Merge adjacent segments with identical moods for clean editorial transitions
  const merged: EmotionalArcSegment[] = [];
  for (let i = 0; i < rawBuckets.length; i += 1) {
    const cur = rawBuckets[i];
    const prev = merged[merged.length - 1];
    if (prev && prev.mood === cur.mood) {
      prev.endSec = cur.endSec;
      prev.durationSec = Number((prev.endSec - prev.fromSec).toFixed(2));
      prev.energyScore = Number(((prev.energyScore + cur.energyScore) * 0.5).toFixed(2));
      prev.matchedKeywords = Array.from(new Set([...prev.matchedKeywords, ...cur.matchedKeywords])).slice(0, 6);
    } else {
      merged.push({ ...cur, id: `arc-${merged.length + 1}` });
    }
  }
  return merged;
}
