import React from 'react';
import { AbsoluteFill, useCurrentFrame } from 'remotion';
import type { ResolvedEdlVideoEffectState } from '../edl';

export interface OpticalFxOverlayProps {
  fxState: ResolvedEdlVideoEffectState;
  width: number;
  height: number;
}

/**
 * Renders CPU-safe optical hero FX layers strictly without heavy CSS filters
 * or screen blending modes (safe under Chromium --gl=swangle).
 * Uses layered translucent SVG shapes, crisp RGB split edge frames, animated SVG
 * scanlines/film grain, and horizontal displacement glitch bars.
 */
export const OpticalFxOverlay: React.FC<OpticalFxOverlayProps> = ({
  fxState,
  width,
  height,
}) => {
  const frame = useCurrentFrame();
  const hasAny =
    (fxState.duotoneTintHex && fxState.duotoneTintHex.length > 0) ||
    (fxState.vignetteOpacity ?? 0) > 0.01 ||
    (fxState.halationOpacity ?? 0) > 0.01 ||
    (fxState.lightLeakOpacity ?? 0) > 0.01 ||
    (fxState.scanlineOpacity ?? 0) > 0.01 ||
    (fxState.grainOpacity ?? 0) > 0.01 ||
    (fxState.rgbSplitPx ?? 0) > 0 ||
    (fxState.glitchSlices ?? 0) > 0 ||
    (fxState.echoFrames ?? 0) > 0;

  if (!hasAny) {
    return null;
  }

  const leakColor = fxState.lightLeakColor || '#f97316';
  const grainSeed = frame % 7;
  const leakShift = ((frame * 3) % 100) - 20;
  const rgbPx = fxState.rgbSplitPx ?? 0;
  const glitchCount = fxState.glitchSlices ?? 0;
  const echoCount = fxState.echoFrames ?? 0;

  return (
    <AbsoluteFill style={{ pointerEvents: 'none', overflow: 'hidden' }}>
      {fxState.duotoneTintHex ? (
        <AbsoluteFill
          style={{
            backgroundColor: fxState.duotoneTintHex,
            opacity: 0.2,
          }}
        />
      ) : null}

      {(fxState.halationOpacity ?? 0) > 0.01 ? (
        <svg
          width={width}
          height={height}
          viewBox={`0 0 ${Math.max(1, width)} ${Math.max(1, height)}`}
          style={{
            position: 'absolute',
            inset: 0,
            opacity: Math.min(0.65, fxState.halationOpacity ?? 0),
          }}
        >
          <circle cx={width * 0.5} cy={height * 0.42} r={Math.max(width, height) * 0.48} fill={leakColor} opacity={0.14} />
          <circle cx={width * 0.5} cy={height * 0.42} r={Math.max(width, height) * 0.32} fill={leakColor} opacity={0.18} />
          <circle cx={width * 0.5} cy={height * 0.42} r={Math.max(width, height) * 0.16} fill={leakColor} opacity={0.22} />
        </svg>
      ) : null}

      {(fxState.lightLeakOpacity ?? 0) > 0.01 ? (
        <svg
          width={width}
          height={height}
          viewBox={`0 0 ${Math.max(1, width)} ${Math.max(1, height)}`}
          style={{
            position: 'absolute',
            inset: 0,
            opacity: Math.min(0.62, fxState.lightLeakOpacity ?? 0),
          }}
        >
          <ellipse
            cx={width * (0.18 + leakShift * 0.0045)}
            cy={height * 0.28}
            rx={width * 0.62}
            ry={height * 0.72}
            fill={leakColor}
            opacity={0.16}
          />
          <ellipse
            cx={width * (0.14 + leakShift * 0.0045)}
            cy={height * 0.24}
            rx={width * 0.38}
            ry={height * 0.46}
            fill={leakColor}
            opacity={0.24}
          />
          <ellipse
            cx={width * (0.1 + leakShift * 0.0045)}
            cy={height * 0.22}
            rx={width * 0.2}
            ry={height * 0.26}
            fill={leakColor}
            opacity={0.28}
          />
        </svg>
      ) : null}

      {rgbPx > 0 ? (
        <>
          <AbsoluteFill
            style={{
              borderLeft: `${Math.min(18, rgbPx)}px solid rgba(255, 45, 85, 0.42)`,
              borderRight: `${Math.min(18, rgbPx)}px solid rgba(34, 211, 238, 0.42)`,
              transform: `translateX(${Math.round(Math.sin(frame * 0.9) * rgbPx * 0.25)}px)`,
              opacity: 0.72,
            }}
          />
          <svg
            width={width}
            height={height}
            viewBox={`0 0 ${Math.max(1, width)} ${Math.max(1, height)}`}
            style={{ position: 'absolute', inset: 0, opacity: 0.16 }}
          >
            <rect
              x={rgbPx}
              y={0}
              width={width}
              height={height}
              fill="none"
              stroke="#22d3ee"
              strokeWidth={Math.max(2, rgbPx)}
            />
            <rect
              x={-rgbPx}
              y={0}
              width={width}
              height={height}
              fill="none"
              stroke="#ff2d55"
              strokeWidth={Math.max(2, rgbPx)}
            />
          </svg>
        </>
      ) : null}

      {echoCount > 0 ? (
        <>
          {Array.from({ length: Math.min(4, echoCount) }).map((_, idx) => (
            <AbsoluteFill
              key={`echo-${idx}`}
              style={{
                border: `2px solid rgba(248, 250, 252, ${(0.22 / (idx + 1)).toFixed(3)})`,
                transform: `translateX(${((idx + 1) * 8 * (frame % 2 === 0 ? -1 : 1)).toFixed(1)}px) scale(${(1 + (idx + 1) * 0.012).toFixed(3)})`,
                opacity: 0.42 / (idx + 1),
              }}
            />
          ))}
        </>
      ) : null}

      {glitchCount > 0 ? (
        <>
          {Array.from({ length: Math.min(8, glitchCount) }).map((_, idx) => {
            const topPct = (((idx * 29 + frame * 17) % 86) + 2);
            const barH = 4 + ((idx * 13 + frame * 7) % 22);
            const shiftX = ((idx % 2 === 0 ? 1 : -1) * (10 + ((frame * 11 + idx * 19) % 34)));
            return (
              <div
                key={`gslice-${idx}`}
                style={{
                  position: 'absolute',
                  left: 0,
                  right: 0,
                  top: `${topPct}%`,
                  height: barH,
                  backgroundColor: idx % 2 === 0 ? 'rgba(34, 211, 238, 0.24)' : 'rgba(244, 63, 94, 0.24)',
                  transform: `translateX(${shiftX}px)`,
                }}
              />
            );
          })}
        </>
      ) : null}

      {(fxState.scanlineOpacity ?? 0) > 0.01 ? (
        <AbsoluteFill
          style={{
            backgroundImage:
              'repeating-linear-gradient(to bottom, rgba(0,0,0,0.45) 0px, rgba(0,0,0,0.45) 2px, transparent 2px, transparent 6px)',
            opacity: Math.min(0.45, fxState.scanlineOpacity ?? 0),
          }}
        />
      ) : null}

      {(fxState.grainOpacity ?? 0) > 0.01 ? (
        <svg
          width="100%"
          height="100%"
          viewBox="0 0 240 240"
          preserveAspectRatio="none"
          style={{
            position: 'absolute',
            inset: 0,
            opacity: Math.min(0.32, fxState.grainOpacity ?? 0),
          }}
        >
          {Array.from({ length: 42 }).map((_, idx) => {
            const px = ((idx * 53 + grainSeed * 37) % 236) + 2;
            const py = ((idx * 97 + grainSeed * 61) % 236) + 2;
            const r = (idx % 3 === 0 ? 1.8 : 1.1);
            const fill = idx % 2 === 0 ? '#f8fafc' : '#05070d';
            return <circle key={`gr-${idx}`} cx={px} cy={py} r={r} fill={fill} />;
          })}
        </svg>
      ) : null}

      {(fxState.vignetteOpacity ?? 0) > 0.01 ? (
        <AbsoluteFill
          style={{
            background: `radial-gradient(circle at center, transparent 40%, rgba(0, 0, 0, ${Math.min(0.85, fxState.vignetteOpacity ?? 0).toFixed(2)}) 100%)`,
          }}
        />
      ) : null}
    </AbsoluteFill>
  );
};
