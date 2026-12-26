import React from 'react';
import { AbsoluteFill, interpolate, spring, useCurrentFrame, useVideoConfig } from 'remotion';
import { evolvePath } from '@remotion/paths';
import { makeCircle, makeStar } from '@remotion/shapes';
import type { MainVideoProps } from '../types';
import { VOICEOVER_CAPTIONS } from '../captions';
import { getSceneStageStyle, getSectionStackStyle, getVideoLayoutMetrics } from '../layout';
import { fitTextToWidth, getDirectorProfile, getReadableTextColor, resolveSurfacePalette } from '../director';

const ORBIT_CIRCLE = makeCircle({ radius: 132 });
const ACCENT_STAR = makeStar({ points: 4, innerRadius: 4, outerRadius: 11 });

export const CtaScene: React.FC<MainVideoProps> = ({
  ctaLabel,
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
  const { baseUnit } = layout;
  const profile = getDirectorProfile(genreProfile);
  const surfacePalette = resolveSurfacePalette(
    surfaceTheme ?? profile.defaultSurfaceTheme,
    genreProfile,
  );

  const ctaSubtitle = 'Ready for TikTok, Reels & YouTube';
  const baseSubtitleSize = Math.round(baseUnit * 0.044);
  const subtitleFontSize = fitTextToWidth({
    text: ctaSubtitle,
    withinWidth: Math.round(layout.contentMaxWidth * 0.94),
    fontWeight: 700,
    minFontSize: Math.round(baseUnit * 0.026),
    maxFontSize: baseSubtitleSize,
    fallbackFontSize: baseSubtitleSize,
  });
  const pillPadX = Math.round(baseUnit * 0.048);
  const basePillSize = Math.round(baseUnit * 0.032);
  const pillFontSize = fitTextToWidth({
    text: ctaLabel || 'Ikuti @adamofficialai',
    withinWidth: Math.max(120, Math.round(layout.contentMaxWidth * 0.9) - pillPadX * 2),
    fontWeight: 800,
    minFontSize: Math.round(baseUnit * 0.02),
    maxFontSize: basePillSize,
    fallbackFontSize: basePillSize,
  });

  const pop = spring({
    frame,
    fps,
    config: profile.springConfig,
  });
  const counterVal = Math.round(
    interpolate(frame, [0, 28], [0, Math.max(1, fps)], {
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
    <AbsoluteFill style={getSceneStageStyle(layout)}>
      <div
        style={{
          ...getSectionStackStyle(layout, 1),
          position: 'relative',
          textAlign: 'center',
          gap: Math.round(baseUnit * 0.024),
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
            transform: `translate(-50%, -50%) rotate(${orbitRotate}deg)`,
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
            fontVariantNumeric: 'tabular-nums',
            letterSpacing: '-0.05em',
            lineHeight: 1,
            color: secondaryHex,
          }}
        >
          {counterVal} FPS
        </div>
        <div
          style={{
            fontSize: subtitleFontSize,
            fontWeight: 700,
            color: surfacePalette.textPrimary,
          }}
        >
          {ctaSubtitle}
        </div>
        <div
          style={{
            marginTop: Math.round(baseUnit * 0.01),
            padding: `${Math.round(baseUnit * 0.02)}px ${pillPadX}px`,
            borderRadius: 999,
            backgroundColor: accentHex,
            color: getReadableTextColor(accentHex),
            fontSize: pillFontSize,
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
