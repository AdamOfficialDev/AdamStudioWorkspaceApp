import type React from 'react';
import { interpolate } from 'remotion';

/**
 * Shared CPU-safe styling and envelope helpers extracted from MotionCutaways.tsx
 * so bespoke cutaways stay modular and fast on headless Chromium (--gl=swangle).
 */
export const buildSharedLiquidGlassStyle = (
  borderRadius: number,
  isLight = false,
): React.CSSProperties => ({
  position: 'relative',
  overflow: 'hidden',
  borderRadius,
  backgroundImage: isLight
    ? 'linear-gradient(135deg, rgba(255, 255, 255, 0.9) 0%, rgba(236, 236, 236, 0.72) 48%, rgba(218, 218, 218, 0.84) 100%)'
    : 'linear-gradient(135deg, rgba(255, 255, 255, 0.22) 0%, rgba(220, 220, 220, 0.08) 42%, rgba(16, 16, 16, 0.72) 100%)',
  border: isLight
    ? '1.5px solid rgba(20, 20, 20, 0.2)'
    : '1.5px solid rgba(255, 255, 255, 0.34)',
  boxShadow: isLight
    ? '0 18px 42px rgba(0, 0, 0, 0.16), inset 0 1.5px 0 rgba(255, 255, 255, 0.95), inset 0 -1px 0 rgba(0, 0, 0, 0.08)'
    : '0 22px 54px rgba(0, 0, 0, 0.46), inset 0 1.5px 0 rgba(255, 255, 255, 0.56), inset 0 -1px 0 rgba(255, 255, 255, 0.14)',
});

export function computeSteppedFrame(
  localFrame: number,
  fps: number,
  steppedFps?: number,
): number {
  if (!steppedFps || !Number.isFinite(steppedFps) || steppedFps <= 0 || steppedFps >= fps) {
    return localFrame;
  }
  const stride = Math.max(1, Math.round(fps / steppedFps));
  return Math.floor(localFrame / stride) * stride;
}

export function computeSheenTravelPercent(
  localFrame: number,
  durationInFrames: number,
): number {
  return interpolate(
    localFrame,
    [0, Math.max(12, Math.min(48, durationInFrames))],
    [-120, 140],
    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
  );
}
