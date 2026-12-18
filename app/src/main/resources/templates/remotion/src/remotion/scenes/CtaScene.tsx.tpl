import React from 'react';
import { AbsoluteFill, interpolate, spring, useCurrentFrame, useVideoConfig } from 'remotion';
import { evolvePath } from '@remotion/paths';
import { makeCircle, makeStar } from '@remotion/shapes';
import type { MainVideoProps } from '../types';

const ORBIT_CIRCLE = makeCircle({ radius: 132 });
const ACCENT_STAR = makeStar({ points: 4, innerRadius: 4, outerRadius: 11 });

export const CtaScene: React.FC<MainVideoProps> = ({ ctaLabel, accentHex, secondaryHex }) => {
  const frame = useCurrentFrame();
  const { fps, width, height } = useVideoConfig();
  const isPortrait = height >= width;
  const baseUnit = Math.min(width, height);

  const pop = spring({
    frame,
    fps,
    config: { damping: 12, stiffness: 165 },
  });
  const counterVal = Math.round(
    interpolate(frame, [0, 28], [0, 60], {
      extrapolateLeft: 'clamp',
      extrapolateRight: 'clamp',
    }),
  );
  const ringProgress = interpolate(frame, [0, 36], [0, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const evolvedOrbit = evolvePath(ringProgress, ORBIT_CIRCLE.path);
  const orbitRotate = interpolate(frame, [0, 60], [0, 28]);
  const pillPulse = 1 + Math.sin(frame * 0.16) * 0.02;

  return (
    <AbsoluteFill
      style={{
        justifyContent: 'center',
        alignItems: 'center',
        paddingLeft: baseUnit * 0.08,
        paddingRight: isPortrait ? baseUnit * 0.12 : baseUnit * 0.08,
        paddingBottom: isPortrait ? baseUnit * 0.16 : 0,
      }}
    >
      <div
        style={{
          position: 'relative',
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          textAlign: 'center',
          gap: baseUnit * 0.024,
          opacity: pop,
          transform: `scale(${0.88 + pop * 0.12})`,
        }}
      >
        <svg
          width={Math.round(baseUnit * 0.42)}
          height={Math.round(baseUnit * 0.42)}
          viewBox="0 0 280 280"
          style={{
            position: 'absolute',
            top: '50%',
            left: '50%',
            transform: `translate(-50%, -56%) rotate(${orbitRotate}deg)`,
            opacity: 0.35,
            pointerEvents: 'none',
          }}
        >
          <g transform="translate(8, 8)">
            <path
              d={ORBIT_CIRCLE.path}
              fill="none"
              stroke={accentHex}
              strokeWidth={2}
              strokeDasharray={evolvedOrbit.strokeDasharray}
              strokeDashoffset={evolvedOrbit.strokeDashoffset}
            />
          </g>
          <g transform="translate(242, 46)">
            <path d={ACCENT_STAR.path} fill={secondaryHex} />
          </g>
        </svg>

        <div
          style={{
            fontSize: Math.round(baseUnit * 0.16),
            fontWeight: 900,
            letterSpacing: '-0.05em',
            lineHeight: 1,
            color: secondaryHex,
          }}
        >
          {counterVal} FPS
        </div>
        <div
          style={{
            fontSize: Math.round(baseUnit * 0.044),
            fontWeight: 700,
            color: '#f8fafc',
          }}
        >
          Ready for TikTok, Reels & YouTube
        </div>
        <div
          style={{
            marginTop: baseUnit * 0.01,
            padding: `${baseUnit * 0.02}px ${baseUnit * 0.048}px`,
            borderRadius: 999,
            background: `linear-gradient(135deg, ${accentHex}, ${secondaryHex})`,
            color: '#ffffff',
            fontSize: Math.round(baseUnit * 0.032),
            fontWeight: 800,
            transform: `scale(${pillPulse})`,
          }}
        >
          {ctaLabel}
        </div>
      </div>
    </AbsoluteFill>
  );
};
