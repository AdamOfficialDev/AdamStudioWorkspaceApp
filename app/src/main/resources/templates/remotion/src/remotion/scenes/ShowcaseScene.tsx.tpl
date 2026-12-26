import React from 'react';
import { AbsoluteFill, interpolate, spring, useCurrentFrame, useVideoConfig } from 'remotion';
import { evolvePath } from '@remotion/paths';
import { noise2D } from '@remotion/noise';
import type { MainVideoProps } from '../types';
import { VOICEOVER_CAPTIONS } from '../captions';
import { getSceneStageStyle, getSectionStackStyle, getVideoLayoutMetrics } from '../layout';
import { fitTextToWidth, getDirectorProfile, resolveSurfacePalette } from '../director';

const HIGHLIGHTS = [
  { tag: '01', label: 'Spring Physics', detail: 'Kurva gerak kinetik & 3D tilt presisi', useSecondary: false },
  { tag: '02', label: 'Audio Reactive', detail: 'Waveform spektrum nyata per frame', useSecondary: true },
  { tag: '03', label: 'WYSIWYG MP4', detail: 'Export HD sesuai setelan preview live', useSecondary: false },
];

export const ShowcaseScene: React.FC<MainVideoProps> = ({
  accentHex,
  secondaryHex,
  layoutMode,
  genreProfile,
  surfaceTheme,
  showCaptions,
}) => {
  const frame = useCurrentFrame();
  const { fps, width, height } = useVideoConfig();
  const hasCaptions = showCaptions !== false && VOICEOVER_CAPTIONS.length > 0;
  const layout = getVideoLayoutMetrics(width, height, layoutMode ?? 'standard', { hasCaptions });
  const { baseUnit, isLandscape } = layout;
  const profile = getDirectorProfile(genreProfile);
  const surfacePalette = resolveSurfacePalette(
    surfaceTheme ?? profile.defaultSurfaceTheme,
    genreProfile,
  );

  const headingText = 'Engineered Frame by Frame';
  const baseHeadingSize = Math.round(baseUnit * 0.056);
  const headingFontSize = fitTextToWidth({
    text: headingText,
    withinWidth: Math.round(layout.contentMaxWidth * 0.96),
    fontWeight: 800,
    letterSpacing: '-0.03em',
    minFontSize: Math.round(baseUnit * 0.032),
    maxFontSize: baseHeadingSize,
    fallbackFontSize: baseHeadingSize,
  });

  const headingIn = spring({
    frame,
    fps,
    config: profile.springConfig,
  });
  const traceProgress = interpolate(frame, [2, 34], [0, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const traceLine = evolvePath(traceProgress, 'M 0 3 L 260 3');

  return (
    <AbsoluteFill style={getSceneStageStyle(layout)}>
      <div
        style={{
          ...getSectionStackStyle(layout, 2),
          alignItems: 'stretch',
        }}
      >
        <div
          style={{
            display: 'flex',
            flexDirection: 'column',
            alignItems: isLandscape ? 'flex-start' : 'center',
            textAlign: isLandscape ? 'left' : 'center',
            gap: Math.round(baseUnit * 0.012),
          }}
        >
          <div
            style={{
              opacity: headingIn,
              transform: `translateY(${(1 - headingIn) * Math.round(baseUnit * 0.022)}px)`,
              fontSize: headingFontSize,
              fontWeight: 800,
              letterSpacing: '-0.03em',
              lineHeight: 1.1,
              color: surfacePalette.textPrimary,
            }}
          >
            {headingText}
          </div>
          <svg
            width={Math.round(baseUnit * 0.34)}
            height={Math.max(5, Math.round(baseUnit * 0.006))}
            viewBox="0 0 260 6"
          >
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
            flexDirection: isLandscape ? 'row' : 'column',
            gap: layout.itemGap,
            width: '100%',
          }}
        >
          {HIGHLIGHTS.map((card, idx) => {
            const delay = idx * 7;
            const enter = spring({
              frame: Math.max(0, frame - delay),
              fps,
              config: profile.springConfig,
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
                  minWidth: 0,
                  opacity: enter,
                  transform: `perspective(1100px) translateY(${(1 - enter) * Math.round(baseUnit * 0.032) + bobY}px) rotateX(${tiltX}deg) rotateY(${tiltY}deg) scale(${0.94 + enter * 0.06})`,
                  background: surfacePalette.cardBg,
                  border: `1.5px solid ${cardAccent}55`,
                  borderRadius: Math.round(baseUnit * 0.024),
                  padding: Math.round(baseUnit * 0.03),
                  display: 'flex',
                  flexDirection: 'column',
                  gap: Math.round(baseUnit * 0.012),
                  boxSizing: 'border-box',
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', gap: Math.round(baseUnit * 0.014) }}>
                  <span
                    style={{
                      fontFamily: 'ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace',
                      fontVariantNumeric: 'tabular-nums',
                      fontSize: Math.round(baseUnit * 0.024),
                      fontWeight: 700,
                      color: cardAccent,
                      background: `${cardAccent}22`,
                      padding: `${Math.round(baseUnit * 0.006)}px ${Math.round(baseUnit * 0.012)}px`,
                      borderRadius: Math.max(6, Math.round(baseUnit * 0.008)),
                    }}
                  >
                    {card.tag}
                  </span>
                  <span
                    style={{
                      fontSize: Math.round(baseUnit * 0.034),
                      fontWeight: 700,
                      color: surfacePalette.textPrimary,
                    }}
                  >
                    {card.label}
                  </span>
                </div>
                <div
                  style={{
                    fontSize: Math.round(baseUnit * 0.025),
                    color: surfacePalette.textMuted,
                    lineHeight: 1.35,
                  }}
                >
                  {card.detail}
                </div>
                <div
                  style={{
                    height: Math.max(4, Math.round(baseUnit * 0.005)),
                    borderRadius: 999,
                    background: surfacePalette.isLight ? 'rgba(15, 23, 42, 0.1)' : 'rgba(255,255,255,0.08)',
                    overflow: 'hidden',
                    marginTop: Math.round(baseUnit * 0.006),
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
