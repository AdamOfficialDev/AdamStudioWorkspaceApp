import type { CSSProperties } from 'react';
import type { VideoLayoutMode } from './types';

export interface VideoLayoutOptions {
  hasCaptions?: boolean;
  showHud?: boolean;
}

export interface VideoLayoutMetrics {
  mode: VideoLayoutMode;
  isPortrait: boolean;
  isLandscape: boolean;
  isSquare: boolean;
  isTallPortrait: boolean;
  isSocialSafeZone: boolean;
  baseUnit: number;
  paddingLeft: number;
  paddingRight: number;
  safeTop: number;
  safeBottom: number;
  contentWidth: number;
  contentMaxWidth: number;
  sectionGap: number;
  itemGap: number;
  hudBottom: number;
  hudHeight: number;
  hudPaddingX: number;
  hudPaddingY: number;
  hudRadius: number;
  hudGap: number;
  waveformBarCount: number;
  waveformBarWidth: number;
  waveformBarGap: number;
  waveformMinHeight: number;
  waveformMaxHeight: number;
  progressHeight: number;
  timeFontSize: number;
  captionBottom: number;
  captionFontSize: number;
  captionGap: number;
  captionPaddingX: number;
  captionPaddingY: number;
  captionRadius: number;
}

export function getVideoLayoutMetrics(
  width: number,
  height: number,
  layoutMode: VideoLayoutMode = 'standard',
  options: VideoLayoutOptions = {},
): VideoLayoutMetrics {
  const safeWidth = Math.max(1, width);
  const safeHeight = Math.max(1, height);
  const baseUnit = Math.min(safeWidth, safeHeight);
  const isPortrait = safeHeight > safeWidth;
  const isLandscape = safeWidth > safeHeight;
  const isSquare = !isPortrait && !isLandscape;
  const isTallPortrait = safeHeight / safeWidth >= 1.4;
  const mode: VideoLayoutMode = layoutMode === 'social' ? 'social' : 'standard';
  const isSocialSafeZone = mode === 'social' && isPortrait;
  const hasCaptions = Boolean(options.hasCaptions);
  const showHud = options.showHud !== false;

  const symmetricPad = Math.round((isLandscape ? safeWidth : baseUnit) * 0.08);
  const paddingLeft = isSocialSafeZone ? Math.round(baseUnit * 0.06) : symmetricPad;
  const paddingRight = isSocialSafeZone ? Math.round(baseUnit * 0.15) : symmetricPad;

  const contentWidth = Math.max(0, safeWidth - paddingLeft - paddingRight);
  const contentMaxWidth = isLandscape
    ? Math.min(contentWidth, Math.round(baseUnit * 1.45))
    : contentWidth;

  const hudHeight = Math.max(36, Math.round(baseUnit * 0.056));
  const hudPaddingX = Math.max(14, Math.round(baseUnit * 0.024));
  const hudPaddingY = Math.max(8, Math.round(baseUnit * 0.012));
  const hudRadius = Math.max(12, Math.round(baseUnit * 0.02));
  const hudGap = Math.max(14, Math.round(baseUnit * 0.022));

  const hudBottom = isSocialSafeZone
    ? Math.round(safeHeight * (isTallPortrait ? 0.13 : 0.085))
    : Math.round(baseUnit * (isTallPortrait ? 0.052 : isPortrait ? 0.044 : 0.04));

  const safeTop = isSocialSafeZone
    ? Math.round(safeHeight * (isTallPortrait ? 0.08 : 0.06))
    : Math.round(baseUnit * (isTallPortrait ? 0.068 : 0.056));

  const hudTopEdge = showHud ? hudBottom + hudHeight : hudBottom;
  const hudCaptionGap = Math.round(baseUnit * 0.024);
  const captionBottom =
    !isSocialSafeZone && isPortrait && !showHud
      ? Math.round(safeHeight * (isTallPortrait ? 0.118 : 0.088))
      : hudTopEdge + hudCaptionGap;
  const captionFontSize = Math.max(26, Math.round(baseUnit * (isLandscape ? 0.044 : 0.056)));
  const captionGap = Math.max(10, Math.round(baseUnit * 0.016));
  const captionPaddingX = Math.max(20, Math.round(baseUnit * 0.032));
  const captionPaddingY = Math.max(12, Math.round(baseUnit * 0.016));
  const captionRadius = Math.max(14, Math.round(baseUnit * 0.022));

  const estimatedCaptionHeight = Math.round(captionFontSize * 1.35 + captionPaddingY * 2 + baseUnit * 0.02);
  const contentHudGap = Math.round(baseUnit * (isTallPortrait ? 0.05 : 0.042));
  const safeBottom = hasCaptions
    ? captionBottom + estimatedCaptionHeight + Math.round(baseUnit * 0.032)
    : hudTopEdge + contentHudGap;

  const waveformBarCount = 16;
  const waveformBarWidth = Math.max(4, Math.round(baseUnit * 0.0055));
  const waveformBarGap = Math.max(3, Math.round(baseUnit * 0.0045));
  const waveformMaxHeight = Math.max(16, Math.round(baseUnit * 0.028));
  const waveformMinHeight = Math.max(4, Math.round(baseUnit * 0.0055));
  const progressHeight = Math.max(5, Math.round(baseUnit * 0.0065));
  const timeFontSize = Math.max(14, Math.round(baseUnit * 0.02));

  const sectionGap = Math.round(baseUnit * (isTallPortrait ? 0.036 : 0.028));
  const itemGap = Math.round(baseUnit * 0.02);

  return {
    mode,
    isPortrait,
    isLandscape,
    isSquare,
    isTallPortrait,
    isSocialSafeZone,
    baseUnit,
    paddingLeft,
    paddingRight,
    safeTop,
    safeBottom,
    contentWidth,
    contentMaxWidth,
    sectionGap,
    itemGap,
    hudBottom,
    hudHeight,
    hudPaddingX,
    hudPaddingY,
    hudRadius,
    hudGap,
    waveformBarCount,
    waveformBarWidth,
    waveformBarGap,
    waveformMinHeight,
    waveformMaxHeight,
    progressHeight,
    timeFontSize,
    captionBottom,
    captionFontSize,
    captionGap,
    captionPaddingX,
    captionPaddingY,
    captionRadius,
  };
}

export function getSceneStageStyle(layout: VideoLayoutMetrics): CSSProperties {
  return {
    boxSizing: 'border-box',
    display: 'flex',
    flexDirection: 'column',
    justifyContent: 'center',
    alignItems: 'center',
    paddingTop: layout.safeTop,
    paddingBottom: layout.safeBottom,
    paddingLeft: layout.paddingLeft,
    paddingRight: layout.paddingRight,
  };
}

export function getSectionStackStyle(
  layout: VideoLayoutMetrics,
  sectionCount = 1,
): CSSProperties {
  const count = Math.max(1, Math.round(sectionCount));
  const gapScale = count <= 1 ? 1 : count === 2 ? 1.05 : count === 3 ? 0.92 : 0.78;
  return {
    width: '100%',
    maxWidth: layout.contentMaxWidth,
    margin: '0 auto',
    display: 'flex',
    flexDirection: 'column',
    justifyContent: 'center',
    alignItems: 'center',
    gap: Math.round(layout.sectionGap * gapScale),
    boxSizing: 'border-box',
  };
}

export function formatTimecode(frames: number, fps: number): string {
  const safeFps = Math.max(1, fps);
  const totalSec = Math.max(0, Math.floor(Math.max(0, frames) / safeFps));
  const mins = Math.floor(totalSec / 60);
  const secs = totalSec % 60;
  return `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
}
