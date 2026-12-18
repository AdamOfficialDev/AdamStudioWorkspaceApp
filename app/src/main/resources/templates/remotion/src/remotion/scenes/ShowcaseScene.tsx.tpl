import React from 'react';
import { AbsoluteFill, interpolate, spring, useCurrentFrame, useVideoConfig } from 'remotion';
import { evolvePath } from '@remotion/paths';
import { noise2D } from '@remotion/noise';
import type { MainVideoProps } from '../types';

const HIGHLIGHTS = [
  { tag: '01', label: 'Spring Physics', detail: 'Kurva gerak kinetik & 3D tilt presisi', useSecondary: false },
  { tag: '02', label: 'Audio Reactive', detail: 'Waveform spektrum nyata per frame', useSecondary: true },
  { tag: '03', label: 'WYSIWYG MP4', detail: 'Export HD sesuai setelan preview live', useSecondary: false },
];

export const ShowcaseScene: React.FC<MainVideoProps> = ({ accentHex, secondaryHex }) => {
  const frame = useCurrentFrame();
  const { fps, width, height } = useVideoConfig();
  const isPortrait = height >= width;
  const baseUnit = Math.min(width, height);

  const headingIn = spring({
    frame,
    fps,
    config: { damping: 16, stiffness: 165 },
  });
  const traceProgress = interpolate(frame, [2, 34], [0, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const traceLine = evolvePath(traceProgress, 'M 0 3 L 260 3');

  return (
    <AbsoluteFill
      style={{
        justifyContent: 'center',
        alignItems: 'center',
        paddingLeft: baseUnit * 0.08,
        paddingRight: isPortrait ? baseUnit * 0.12 : baseUnit * 0.08,
        paddingBottom: isPortrait ? baseUnit * 0.14 : 0,
      }}
    >
      <div
        style={{
          width: isPortrait ? width * 0.84 : width * 0.78,
          display: 'flex',
          flexDirection: 'column',
          gap: baseUnit * 0.024,
        }}
      >
        <div style={{ display: 'flex', flexDirection: 'column', gap: baseUnit * 0.01 }}>
          <div
            style={{
              opacity: headingIn,
              transform: `translateY(${(1 - headingIn) * 24}px)`,
              fontSize: Math.round(baseUnit * 0.056),
              fontWeight: 800,
              letterSpacing: '-0.03em',
              color: '#f8fafc',
            }}
          >
            Engineered Frame by Frame
          </div>
          <svg width={Math.round(baseUnit * 0.34)} height={6} viewBox="0 0 260 6">
            <path
              d="M 0 3 L 260 3"
              fill="none"
              stroke={secondaryHex}
              strokeWidth={4}
              strokeLinecap="round"
              strokeDasharray={traceLine.strokeDasharray}
              strokeDashoffset={traceLine.strokeDashoffset}
            />
          </svg>
        </div>

        <div
          style={{
            display: 'flex',
            flexDirection: isPortrait ? 'column' : 'row',
            gap: baseUnit * 0.022,
          }}
        >
          {HIGHLIGHTS.map((card, idx) => {
            const delay = idx * 7;
            const enter = spring({
              frame: Math.max(0, frame - delay),
              fps,
              config: { damping: 14, stiffness: 155, mass: 0.9 },
            });
            const barWidth = interpolate(frame - delay, [6, 36], [12, 100], {
              extrapolateLeft: 'clamp',
              extrapolateRight: 'clamp',
            });
            const cardAccent = card.useSecondary ? secondaryHex : accentHex;
            const bobY = noise2D('showcase-bob', idx * 2.7, frame / 48) * baseUnit * 0.004;
            const tiltX = (1 - enter) * 10;
            const tiltY = (1 - enter) * (idx === 0 ? -8 : idx === 2 ? 8 : 0);

            return (
              <div
                key={card.tag}
                style={{
                  flex: 1,
                  opacity: enter,
                  transform: `perspective(1100px) translateY(${(1 - enter) * 34 + bobY}px) rotateX(${tiltX}deg) rotateY(${tiltY}deg) scale(${0.94 + enter * 0.06})`,
                  background: 'rgba(17, 19, 30, 0.92)',
                  border: `1.5px solid ${cardAccent}55`,
                  borderRadius: baseUnit * 0.024,
                  padding: baseUnit * 0.03,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: baseUnit * 0.012,
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', gap: baseUnit * 0.014 }}>
                  <span
                    style={{
                      fontFamily: 'monospace',
                      fontSize: Math.round(baseUnit * 0.024),
                      fontWeight: 700,
                      color: cardAccent,
                      background: `${cardAccent}22`,
                      padding: `${baseUnit * 0.006}px ${baseUnit * 0.012}px`,
                      borderRadius: 8,
                    }}
                  >
                    {card.tag}
                  </span>
                  <span
                    style={{
                      fontSize: Math.round(baseUnit * 0.034),
                      fontWeight: 700,
                      color: '#ffffff',
                    }}
                  >
                    {card.label}
                  </span>
                </div>
                <div
                  style={{
                    fontSize: Math.round(baseUnit * 0.025),
                    color: '#94a3b8',
                    lineHeight: 1.35,
                  }}
                >
                  {card.detail}
                </div>
                <div
                  style={{
                    height: 4,
                    borderRadius: 999,
                    background: 'rgba(255,255,255,0.08)',
                    overflow: 'hidden',
                    marginTop: baseUnit * 0.006,
                  }}
                >
                  <div
                    style={{
                      width: `${barWidth}%`,
                      height: '100%',
                      background: cardAccent,
                      borderRadius: 999,
                    }}
                  />
                </div>
              </div>
            );
          })}
        </div>
      </div>
    </AbsoluteFill>
  );
};
