import React from 'react';
import { AbsoluteFill, interpolate, spring, useCurrentFrame, useVideoConfig } from 'remotion';
import { evolvePath } from '@remotion/paths';
import { noise2D } from '@remotion/noise';
import type { MainVideoProps } from '../types';
import { VOICEOVER_CAPTIONS } from '../captions';
import { getSceneStageStyle, getSectionStackStyle, getVideoLayoutMetrics } from '../layout';
import { buildCameraTransform, fitTextToWidth, getDirectorProfile } from '../director';

export const HookScene: React.FC<MainVideoProps> = ({
  title,
  subtitle,
  badgeText,
  accentHex,
  secondaryHex,
  layoutMode,
  genreProfile,
  showCaptions,
}) => {
  const frame = useCurrentFrame();
  const { fps, width, height } = useVideoConfig();
  const hasCaptions = showCaptions !== false && VOICEOVER_CAPTIONS.length > 0;
  const layout = getVideoLayoutMetrics(width, height, layoutMode ?? 'standard', { hasCaptions });
  const { baseUnit, isPortrait } = layout;

  const profile = getDirectorProfile(genreProfile);

  const cameraScale = interpolate(
    frame,
    [0, 65],
    [profile.cameraPushStart, profile.cameraPushEnd],
    {
      extrapolateLeft: 'clamp',
      extrapolateRight: 'clamp',
    },
  );
  const floatX = noise2D('hook-float-x', frame / 45, 0) * baseUnit * profile.floatAmplitude;
  const floatY = noise2D('hook-float-y', 0, frame / 45) * baseUnit * profile.floatAmplitude;
  const cameraTransform = buildCameraTransform({
    scale: cameraScale,
    offsetX: floatX,
    offsetY: floatY,
  });

  const badgeScale = spring({
    frame,
    fps,
    config: profile.springConfig,
  });
  const subOpacity = interpolate(frame, [14, 28], [0, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const subY = interpolate(frame, [14, 28], [Math.round(baseUnit * 0.022), 0], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });

  const underlineProgress = interpolate(frame, [10, 42], [0, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const accentCurve = 'M 6 10 Q 110 2 214 10';
  const evolvedCurve = evolvePath(underlineProgress, accentCurve);

  const words = (title || 'Remotion Studio').trim().split(/\s+/).slice(0, 10);
  const longestWord = words.reduce(
    (best, word) => (word.length > best.length ? word : best),
    words[0] ?? 'Remotion',
  );
  const baseTitleSize = Math.round(baseUnit * (isPortrait ? 0.084 : 0.076));
  const titleFontSize = fitTextToWidth({
    text: longestWord,
    withinWidth: Math.round(layout.contentMaxWidth * 0.96),
    fontWeight: 800,
    letterSpacing: '-0.035em',
    minFontSize: Math.round(baseUnit * 0.042),
    maxFontSize: baseTitleSize,
    fallbackFontSize: baseTitleSize,
  });

  return (
    <AbsoluteFill style={getSceneStageStyle(layout)}>
      <div
        style={{
          ...getSectionStackStyle(layout, 1),
          textAlign: 'center',
          gap: Math.round(baseUnit * 0.026),
          transform: cameraTransform,
        }}
      >
        <div
          style={{
            transform: `scale(${0.75 + badgeScale * 0.25})`,
            opacity: badgeScale,
            padding: `${Math.round(baseUnit * 0.014)}px ${Math.round(baseUnit * 0.032)}px`,
            borderRadius: 999,
            border: `1.5px solid ${accentHex}88`,
            background: `${accentHex}24`,
            color: '#e9d5ff',
            fontSize: Math.round(baseUnit * 0.028),
            fontWeight: 700,
            letterSpacing: '0.14em',
            textTransform: 'uppercase',
          }}
        >
          {badgeText}
        </div>

        <h1
          style={{
            margin: 0,
            display: 'flex',
            flexWrap: 'wrap',
            justifyContent: 'center',
            gap: `${Math.round(baseUnit * 0.014)}px ${Math.round(baseUnit * 0.022)}px`,
            fontSize: titleFontSize,
            lineHeight: 1.05,
            fontWeight: 800,
            letterSpacing: '-0.035em',
            color: '#ffffff',
          }}
        >
          {words.map((word, idx) => {
            const wordSpring = spring({
              frame: Math.max(0, frame - 4 - idx * 3),
              fps,
              config: profile.springConfig,
            });
            const isHighlightWord = idx === words.length - 1 && words.length > 1;
            return (
              <span
                key={`${word}-${idx}`}
                style={{
                  display: 'inline-block',
                  opacity: wordSpring,
                  color: isHighlightWord ? secondaryHex : '#ffffff',
                  transform: `translateY(${(1 - wordSpring) * Math.round(baseUnit * 0.032)}px) scale(${0.9 + wordSpring * 0.1})`,
                }}
              >
                {word}
              </span>
            );
          })}
        </h1>

        <p
          style={{
            margin: 0,
            fontSize: Math.round(baseUnit * 0.034),
            lineHeight: 1.4,
            fontWeight: 500,
            color: '#cbd5e1',
            width: '100%',
            maxWidth: Math.round(layout.contentMaxWidth * 0.86),
            opacity: subOpacity,
            transform: `translateY(${subY}px)`,
          }}
        >
          {subtitle}
        </p>

        <svg
          width={Math.round(baseUnit * 0.28)}
          height={Math.max(12, Math.round(baseUnit * 0.016))}
          viewBox="0 0 220 14"
          style={{ overflow: 'visible', marginTop: Math.round(baseUnit * 0.008) }}
        >
          <defs>
            <linearGradient id="hookUnderlineGrad" x1="0%" y1="0%" x2="100%" y2="0%">
              <stop offset="0%" stopColor={accentHex} />
              <stop offset="100%" stopColor={secondaryHex} />
            </linearGradient>
          </defs>
          <path
            d={accentCurve}
            fill="none"
            stroke="url(#hookUnderlineGrad)"
            strokeWidth={5}
            strokeLinecap="round"
            strokeDasharray={evolvedCurve.strokeDasharray}
            strokeDashoffset={evolvedCurve.strokeDashoffset}
          />
        </svg>
      </div>
    </AbsoluteFill>
  );
};
