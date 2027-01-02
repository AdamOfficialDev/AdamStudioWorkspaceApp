import React, { useEffect, useState } from 'react';
import { noise2D } from '@remotion/noise';
import { evolvePath } from '@remotion/paths';
import {
  AbsoluteFill,
  interpolate,
  spring,
  useCurrentFrame,
  useVideoConfig,
} from 'remotion';
import {
  DEFAULT_VIDEO_FONT_FAMILY,
  fitTextToWidth,
  getReadableTextColor,
  type BackdropStyleVariant,
  type ResolvedSurfacePalette,
} from './director';
import {
  resolveCutawayEnvelope,
  type EdlBeatEffect,
  type EdlCutawayScene,
  type EdlIntroHook,
  type EdlKineticTitle,
  type EdlOutroCta,
  type EdlVideoEffect,
  type VisualMetaphorFallbackGraphic,
} from './edl';
import { getSerifItalicFontFamily } from './fonts';
import { resolveEdlMediaSrc } from './GenreOverlays';
import type { VideoLayoutMetrics } from './layout';
import {
  DEFAULT_OFFICIAL_AI_CTA_HANDLE,
  DEFAULT_OFFICIAL_AI_CTA_TAGLINE,
} from './types';

export {
  buildSharedLiquidGlassStyle,
  computeSheenTravelPercent,
  computeSteppedFrame,
} from './cutaways/cutawayShared';

export interface CustomCutawayProps {
  scene: EdlCutawayScene;
  durationInFrames: number;
  layout: VideoLayoutMetrics;
  accentHex: string;
  secondaryHex: string;
  fontFamily: string;
}

export interface CutawaySceneOverlayProps {
  scene: EdlCutawayScene;
  durationInFrames: number;
  layout: VideoLayoutMetrics;
  accentHex: string;
  secondaryHex: string;
  fontFamily?: string;
  backdropStyle?: BackdropStyleVariant;
  damping: number;
  stiffness: number;
  mass: number;
  customCutaways?: Record<string, React.ComponentType<CustomCutawayProps>>;
  surfacePalette?: ResolvedSurfacePalette;
}

/**
 * CPU-safe specular Liquid Glass card styling (zero heavy filters or blend modes).
 * Uses strictly achromatic translucent stops + crisp top-left hairline rim so it stays
 * fast on headless Chromium (--gl=swangle) and compliant with strict solid checks.
 */
export const buildLiquidGlassStyle = (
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

const LiquidGlassSheen: React.FC<{ localFrame: number; durationInFrames: number }> = ({
  localFrame,
  durationInFrames,
}) => {
  const travel = interpolate(
    localFrame,
    [0, Math.max(12, Math.min(48, durationInFrames))],
    [-120, 140],
    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
  );
  return (
    <div
      style={{
        position: 'absolute',
        inset: 0,
        pointerEvents: 'none',
        backgroundImage:
          'linear-gradient(115deg, rgba(255,255,255,0) 28%, rgba(255,255,255,0.2) 48%, rgba(255,255,255,0) 68%)',
        transform: `translateX(${travel.toFixed(1)}%)`,
      }}
    />
  );
};

export const DottedCanvasBackdrop: React.FC<{
  bgHex: string;
  accentHex: string;
  backdropStyle?: BackdropStyleVariant;
  children?: React.ReactNode;
}> = ({ bgHex, accentHex, backdropStyle = 'dotted-grid', children }) => {
  const isLightBg = getReadableTextColor(bgHex) === '#090d16';

  return (
    <AbsoluteFill
      style={{
        backgroundColor: bgHex,
        overflow: 'hidden',
      }}
    >
      {backdropStyle === 'broadcast-strip' ? (
        <>
          <div
            style={{
              position: 'absolute',
              inset: 0,
              backgroundImage:
                'repeating-linear-gradient(0deg, rgba(255,255,255,0.04) 0px, rgba(255,255,255,0.04) 2px, transparent 2px, transparent 36px)',
              pointerEvents: 'none',
            }}
          />
          <div
            style={{
              position: 'absolute',
              top: 0,
              left: 0,
              right: 0,
              height: 10,
              backgroundColor: accentHex,
              pointerEvents: 'none',
            }}
          />
        </>
      ) : backdropStyle === 'comic-hatch' ? (
        <div
          style={{
            position: 'absolute',
            inset: 0,
            backgroundImage:
              'repeating-linear-gradient(45deg, rgba(255,255,255,0.05) 0px, rgba(255,255,255,0.05) 2px, transparent 2px, transparent 22px)',
            pointerEvents: 'none',
          }}
        />
      ) : backdropStyle === 'editorial-hairline' ? (
        <div
          style={{
            position: 'absolute',
            inset: '6% 5%',
            border: `1px solid ${isLightBg ? 'rgba(10,10,10,0.16)' : 'rgba(255,255,255,0.14)'}`,
            pointerEvents: 'none',
          }}
        />
      ) : backdropStyle === 'paper-grain' ? (
        <>
          <div
            style={{
              position: 'absolute',
              inset: 0,
              backgroundImage: isLightBg
                ? 'repeating-linear-gradient(90deg, rgba(10,10,10,0.06) 0px, rgba(10,10,10,0.06) 1px, transparent 1px, transparent 64px)'
                : 'repeating-linear-gradient(90deg, rgba(255,255,255,0.06) 0px, rgba(255,255,255,0.06) 1px, transparent 1px, transparent 64px)',
              pointerEvents: 'none',
            }}
          />
          <div
            style={{
              position: 'absolute',
              inset: 0,
              backgroundImage: isLightBg
                ? 'repeating-linear-gradient(0deg, rgba(10,10,10,0.09) 0px, rgba(10,10,10,0.09) 1px, transparent 1px, transparent 120px)'
                : 'repeating-linear-gradient(0deg, rgba(255,255,255,0.09) 0px, rgba(255,255,255,0.09) 1px, transparent 1px, transparent 120px)',
              pointerEvents: 'none',
            }}
          />
          <div
            style={{
              position: 'absolute',
              inset: '4.5% 5%',
              border: `1.5px solid ${isLightBg ? 'rgba(10,10,10,0.18)' : 'rgba(255,255,255,0.14)'}`,
              pointerEvents: 'none',
            }}
          />
          <div
            style={{
              position: 'absolute',
              top: 0,
              left: 0,
              right: 0,
              height: 6,
              backgroundColor: accentHex,
              pointerEvents: 'none',
            }}
          />
        </>
      ) : backdropStyle === 'spotlight-v' ? (
        <>
          <div
            style={{
              position: 'absolute',
              inset: 0,
              backgroundColor: isLightBg ? 'rgba(10,10,10,0.05)' : 'rgba(255,255,255,0.045)',
              clipPath: 'polygon(44% 0%, 56% 0%, 92% 100%, 8% 100%)',
              pointerEvents: 'none',
            }}
          />
          <div
            style={{
              position: 'absolute',
              inset: 0,
              backgroundColor: isLightBg ? 'rgba(10,10,10,0.04)' : 'rgba(255,255,255,0.04)',
              clipPath: 'polygon(47% 0%, 53% 0%, 74% 100%, 26% 100%)',
              pointerEvents: 'none',
            }}
          />
          <div
            style={{
              position: 'absolute',
              inset: 0,
              backgroundImage: isLightBg
                ? 'radial-gradient(rgba(10,10,10,0.08) 1px, transparent 1px)'
                : 'radial-gradient(rgba(255,255,255,0.07) 1px, transparent 1px)',
              backgroundSize: '42px 42px',
              pointerEvents: 'none',
            }}
          />
        </>
      ) : (
        <div
          style={{
            position: 'absolute',
            inset: 0,
            backgroundImage: isLightBg
              ? 'radial-gradient(rgba(10,10,10,0.11) 1.5px, transparent 1.5px)'
              : 'radial-gradient(rgba(255,255,255,0.12) 1.5px, transparent 1.5px)',
            backgroundSize: '34px 34px',
            pointerEvents: 'none',
          }}
        />
      )}
      {children}
    </AbsoluteFill>
  );
};

const renderFallbackMetaphorSvg = (
  kind: VisualMetaphorFallbackGraphic,
  accent: string,
  ink: string,
  size: number,
): React.ReactNode => {
  const stroke = Math.max(4, Math.round(size * 0.032));
  const softFill = ink === '#0a0a0a' ? 'rgba(10,10,10,0.08)' : 'rgba(255,255,255,0.09)';

  switch (kind) {
    case 'puzzle':
      return (
        <svg width={size} height={size} viewBox="0 0 200 200" fill="none">
          <path
            d="M44 64h40c0-14 10-22 20-22s20 8 20 22h32v36c14 0 22 10 22 20s-8 20-22 20v36h-38c0-14-10-22-20-22s-20 8-20 22H44v-36c12 0 20-9 20-20s-8-20-20-20V64z"
            fill={softFill}
            stroke={ink}
            strokeWidth={stroke}
            strokeLinejoin="round"
          />
          <circle cx="104" cy="64" r="10" fill={accent} />
          <rect x="64" y="102" width="52" height="12" rx="6" fill={accent} />
        </svg>
      );
    case 'coins':
      return (
        <svg width={size} height={size} viewBox="0 0 200 200" fill="none">
          <ellipse cx="82" cy="144" rx="44" ry="16" fill={softFill} stroke={ink} strokeWidth={stroke} />
          <path d="M38 144v-24c0 9 20 16 44 16s44-7 44-16v24" stroke={ink} strokeWidth={stroke} />
          <ellipse cx="82" cy="120" rx="44" ry="16" fill={softFill} stroke={ink} strokeWidth={stroke} />
          <ellipse cx="122" cy="96" rx="42" ry="15" fill={accent} stroke={ink} strokeWidth={stroke} />
          <path d="M80 96v-26c0 8 19 15 42 15s42-7 42-15v26" stroke={ink} strokeWidth={stroke} />
          <ellipse cx="122" cy="70" rx="42" ry="15" fill={accent} stroke={ink} strokeWidth={stroke} />
          <circle cx="122" cy="70" r="8" fill={ink} />
        </svg>
      );
    case 'chess':
      return (
        <svg width={size} height={size} viewBox="0 0 200 200" fill="none">
          <path d="M52 164h96v14H52z" fill={accent} stroke={ink} strokeWidth={stroke} strokeLinejoin="round" />
          <path
            d="M66 164l10-58h48l10 58H66z"
            fill={softFill}
            stroke={ink}
            strokeWidth={stroke}
            strokeLinejoin="round"
          />
          <circle cx="100" cy="64" r="24" fill={softFill} stroke={ink} strokeWidth={stroke} />
          <path d="M100 20v20M90 30h20" stroke={accent} strokeWidth={stroke} strokeLinecap="round" />
          <rect x="70" y="96" width="60" height="10" rx="5" fill={accent} stroke={ink} strokeWidth={stroke} />
        </svg>
      );
    case 'book':
      return (
        <svg width={size} height={size} viewBox="0 0 200 200" fill="none">
          <path
            d="M28 52c26-8 50-6 72 10 22-16 46-18 72-10v104c-26-8-50-6-72 10-22-16-46-18-72-10V52z"
            fill={softFill}
            stroke={ink}
            strokeWidth={stroke}
            strokeLinejoin="round"
          />
          <line x1="100" y1="62" x2="100" y2="166" stroke={ink} strokeWidth={stroke} />
          <line x1="48" y1="86" x2="82" y2="86" stroke={accent} strokeWidth={stroke} strokeLinecap="round" />
          <line x1="48" y1="110" x2="80" y2="110" stroke={ink} strokeWidth={stroke} strokeLinecap="round" />
          <line x1="118" y1="86" x2="152" y2="86" stroke={ink} strokeWidth={stroke} strokeLinecap="round" />
          <line x1="118" y1="110" x2="148" y2="110" stroke={accent} strokeWidth={stroke} strokeLinecap="round" />
        </svg>
      );
    case 'mirror':
      return (
        <svg width={size} height={size} viewBox="0 0 200 200" fill="none">
          <rect x="52" y="24" width="96" height="130" rx="48" fill={softFill} stroke={ink} strokeWidth={stroke} />
          <path d="M74 66l30-26M74 96l52-44" stroke={accent} strokeWidth={stroke} strokeLinecap="round" />
          <rect x="88" y="154" width="24" height="22" fill={ink} />
          <rect x="64" y="172" width="72" height="10" rx="5" fill={accent} />
        </svg>
      );
    case 'cloud':
      return (
        <svg width={size} height={size} viewBox="0 0 200 200" fill="none">
          <path
            d="M54 140h96a28 28 0 0 0 4-55 40 40 0 0 0-76-10A30 30 0 0 0 54 140z"
            fill={softFill}
            stroke={ink}
            strokeWidth={stroke}
            strokeLinejoin="round"
          />
          <path d="M84 114l16-18-4 14h20l-18 22 4-18H84z" fill={accent} />
        </svg>
      );
    case 'flame':
      return (
        <svg width={size} height={size} viewBox="0 0 200 200" fill="none">
          <path
            d="M104 24c28 32 48 60 48 92a52 52 0 1 1-104 0c0-20 12-40 24-54 0 18 10 26 20 26-4-24 2-46 12-64z"
            fill={softFill}
            stroke={ink}
            strokeWidth={stroke}
            strokeLinejoin="round"
          />
          <path
            d="M102 96c16 18 24 30 24 44a24 24 0 1 1-48 0c0-14 10-28 24-44z"
            fill={accent}
          />
        </svg>
      );
    case 'target':
      return (
        <svg width={size} height={size} viewBox="0 0 200 200" fill="none">
          <circle cx="96" cy="108" r="64" fill={softFill} stroke={ink} strokeWidth={stroke} />
          <circle cx="96" cy="108" r="38" stroke={ink} strokeWidth={stroke} />
          <circle cx="96" cy="108" r="14" fill={accent} />
          <path d="M96 108L164 40M164 40v24M164 40h-24" stroke={accent} strokeWidth={stroke} strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      );
    case 'clock':
      return (
        <svg width={size} height={size} viewBox="0 0 200 200" fill="none">
          <circle cx="100" cy="100" r="68" fill={softFill} stroke={ink} strokeWidth={stroke} />
          <circle cx="100" cy="100" r="8" fill={accent} />
          <path d="M100 58v42l32 18" stroke={ink} strokeWidth={stroke} strokeLinecap="round" strokeLinejoin="round" />
          <path d="M100 40v10M100 150v10M40 100h10M150 100h10" stroke={accent} strokeWidth={stroke} strokeLinecap="round" />
        </svg>
      );
    case 'lightning':
      return (
        <svg width={size} height={size} viewBox="0 0 200 200" fill="none">
          <path
            d="M114 22L44 110h48l-10 68 74-94h-50l8-62z"
            fill={accent}
            stroke={ink}
            strokeWidth={stroke}
            strokeLinejoin="round"
          />
        </svg>
      );
    case 'scale':
      return (
        <svg width={size} height={size} viewBox="0 0 200 200" fill="none">
          <path d="M100 32v132M64 164h72" stroke={ink} strokeWidth={stroke} strokeLinecap="round" />
          <path d="M40 64h120" stroke={ink} strokeWidth={stroke} strokeLinecap="round" />
          <path d="M44 64l-20 48h40L44 64z" fill={softFill} stroke={ink} strokeWidth={stroke} strokeLinejoin="round" />
          <path d="M156 64l-20 48h40l-20-48z" fill={accent} stroke={ink} strokeWidth={stroke} strokeLinejoin="round" />
          <circle cx="100" cy="48" r="10" fill={accent} />
        </svg>
      );
    case 'chart':
      return (
        <svg width={size} height={size} viewBox="0 0 200 200" fill="none">
          <path d="M30 166h142M30 166V38" stroke={ink} strokeWidth={stroke} strokeLinecap="round" />
          <rect x="48" y="114" width="26" height="52" fill={softFill} stroke={ink} strokeWidth={stroke} />
          <rect x="90" y="86" width="26" height="80" fill={softFill} stroke={ink} strokeWidth={stroke} />
          <rect x="132" y="52" width="26" height="114" fill={accent} stroke={ink} strokeWidth={stroke} />
          <path d="M46 92l44-28 46-24" stroke={accent} strokeWidth={stroke} strokeLinecap="round" strokeLinejoin="round" />
        </svg>
      );
    case 'spark':
      return (
        <svg width={size} height={size} viewBox="0 0 200 200" fill="none">
          <path
            d="M100 22l18 58 58 20-58 20-18 58-18-58-58-20 58-20 18-58z"
            fill={accent}
            stroke={ink}
            strokeWidth={stroke}
            strokeLinejoin="round"
          />
          <circle cx="154" cy="48" r="10" fill={ink} />
          <circle cx="48" cy="152" r="8" fill={ink} />
        </svg>
      );
    case 'none':
    default:
      return null;
  }
};

const VisualMetaphorCutaway: React.FC<{
  scene: EdlCutawayScene;
  durationInFrames: number;
  localFrame: number;
  fps: number;
  layout: VideoLayoutMetrics;
  accent: string;
  secondary: string;
  bgHex: string;
  textPrimary: string;
  textMuted: string;
  isLightTheme: boolean;
  backdropStyle: BackdropStyleVariant;
  fontFamily: string;
  damping: number;
  stiffness: number;
  mass: number;
  envelope: ReturnType<typeof resolveCutawayEnvelope>;
}> = ({
  scene,
  durationInFrames,
  localFrame,
  fps,
  layout,
  accent,
  secondary,
  bgHex,
  textPrimary,
  textMuted,
  isLightTheme,
  backdropStyle,
  fontFamily,
  damping,
  stiffness,
  mass,
  envelope,
}) => {
  const [imgFailed, setImgFailed] = useState(false);
  useEffect(() => {
    setImgFailed(false);
  }, [scene.imagePath]);

  const baseUnit = layout.baseUnit;
  const treatment = scene.treatment ?? 'mono-accent';
  const stepSize =
    typeof scene.steppedFps === 'number' && Number.isFinite(scene.steppedFps) && scene.steppedFps > 0
      ? Math.max(1, Math.round(fps / scene.steppedFps))
      : 1;
  const effectiveFrame =
    stepSize > 1 ? Math.floor(localFrame / stepSize) * stepSize : localFrame;
  const kenBurnsScale = interpolate(
    effectiveFrame,
    [0, Math.max(1, durationInFrames)],
    [1.0, 1.07],
    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
  );
  const frameEnter = spring({
    frame: effectiveFrame,
    fps,
    config: { damping, stiffness, mass },
  });
  const serifFont = getSerifItalicFontFamily();
  const hasImagePath = Boolean(scene.imagePath && scene.imagePath.trim().length > 0);
  const resolvedSrc = hasImagePath ? resolveEdlMediaSrc(scene.imagePath!) : '';
  const showImage = hasImagePath && !imgFailed;
  const graphicKind: VisualMetaphorFallbackGraphic = scene.fallbackGraphic ?? 'spark';

  const ink = isLightTheme ? '#0a0a0a' : '#f4f1ea';
  const frameBg =
    treatment === 'paper-frame'
      ? '#f4f1ea'
      : treatment === 'spotlight'
        ? '#070a09'
        : isLightTheme
          ? '#ffffff'
          : '#0d1117';
  const frameInk =
    treatment === 'paper-frame'
      ? '#0a0a0a'
      : treatment === 'spotlight'
        ? '#f4f1ea'
        : ink;
  const imgFilter =
    treatment === 'mono-accent'
      ? 'grayscale(1) contrast(1.18)'
      : treatment === 'vintage'
        ? 'sepia(0.55) contrast(1.08)'
        : treatment === 'spotlight'
          ? 'contrast(1.14) brightness(0.96)'
          : 'none';

  const frameTilt = treatment === 'paper-frame' ? -2.2 : 0;
  const mediaWidth = Math.min(layout.contentMaxWidth * 0.9, Math.round(baseUnit * 0.72));
  const mediaHeight = Math.round(mediaWidth * (layout.isPortrait ? 0.92 : 0.62));
  const iconSize = Math.round(Math.min(mediaWidth, mediaHeight) * 0.62);

  return (
    <AbsoluteFill
      style={{
        opacity: envelope.opacity,
        transform: envelope.transform,
        clipPath: envelope.clipPath,
        pointerEvents: 'none',
      }}
    >
      <DottedCanvasBackdrop bgHex={bgHex} accentHex={accent} backdropStyle={backdropStyle}>
        <div
          style={{
            position: 'absolute',
            top: layout.safeTop,
            bottom: Math.max(layout.safeBottom, layout.captionBottom + 110),
            left: layout.paddingLeft,
            right: layout.paddingRight,
            display: 'flex',
            flexDirection: 'column',
            alignItems: 'center',
            justifyContent: 'center',
            gap: Math.round(baseUnit * 0.028),
            fontFamily,
          }}
        >
          {scene.eyebrow ? (
            <div
              style={{
                fontSize: Math.max(18, Math.round(baseUnit * 0.025)),
                fontWeight: 900,
                letterSpacing: '0.18em',
                textTransform: 'uppercase',
                color: accent,
                textAlign: 'center',
              }}
            >
              {scene.eyebrow}
            </div>
          ) : null}

          <div
            style={{
              width: mediaWidth,
              height: mediaHeight,
              position: 'relative',
              backgroundColor: frameBg,
              padding: treatment === 'paper-frame' ? Math.round(baseUnit * 0.024) : 0,
              border:
                treatment === 'mono-accent'
                  ? `4px solid ${accent}`
                  : treatment === 'paper-frame'
                    ? '3px solid #0a0a0a'
                    : treatment === 'spotlight'
                      ? `2px solid rgba(255,255,255,0.22)`
                      : `2px solid ${isLightTheme ? 'rgba(10,10,10,0.16)' : 'rgba(255,255,255,0.18)'}`,
              borderRadius: treatment === 'paper-frame' || treatment === 'mono-accent' ? 4 : Math.round(baseUnit * 0.028),
              overflow: 'hidden',
              boxShadow:
                treatment === 'paper-frame'
                  ? '12px 12px 0 rgba(10, 10, 10, 0.88)'
                  : treatment === 'mono-accent'
                    ? `10px 10px 0 ${ink}`
                    : '0 22px 48px rgba(0, 0, 0, 0.36)',
              transform: `scale(${interpolate(frameEnter, [0, 1], [0.88, 1]).toFixed(3)}) rotate(${frameTilt}deg)`,
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
            }}
          >
            {showImage ? (
              <div
                style={{
                  width: '100%',
                  height: '100%',
                  overflow: 'hidden',
                  position: 'relative',
                }}
              >
                <img
                  src={resolvedSrc}
                  alt={scene.title || scene.eyebrow || 'Visual metaphor'}
                  width={mediaWidth}
                  height={mediaHeight}
                  className="object-cover"
                  onError={() => setImgFailed(true)}
                  style={{
                    width: '100%',
                    height: '100%',
                    objectFit: 'cover',
                    filter: imgFilter,
                    transform: `scale(${kenBurnsScale.toFixed(3)})`,
                    transformOrigin: 'center center',
                  }}
                />
                {treatment === 'mono-accent' ? (
                  <div
                    style={{
                      position: 'absolute',
                      top: Math.round(baseUnit * 0.018),
                      left: Math.round(baseUnit * 0.018),
                      backgroundColor: accent,
                      color: getReadableTextColor(accent),
                      fontSize: Math.max(14, Math.round(baseUnit * 0.02)),
                      fontWeight: 900,
                      letterSpacing: '0.14em',
                      textTransform: 'uppercase',
                      padding: '4px 12px',
                    }}
                  >
                    {scene.eyebrow || 'VISUAL'}
                  </div>
                ) : null}
              </div>
            ) : (
              <div
                style={{
                  width: '100%',
                  height: '100%',
                  display: 'flex',
                  flexDirection: 'column',
                  alignItems: 'center',
                  justifyContent: 'center',
                  gap: Math.round(baseUnit * 0.02),
                  transform: `scale(${kenBurnsScale.toFixed(3)})`,
                  position: 'relative',
                }}
              >
                {graphicKind !== 'none' ? (
                  renderFallbackMetaphorSvg(graphicKind, accent, frameInk, iconSize)
                ) : (
                  <div
                    style={{
                      width: Math.round(iconSize * 0.72),
                      height: Math.round(iconSize * 0.72),
                      borderRadius: 9999,
                      border: `4px solid ${accent}`,
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'center',
                      fontSize: Math.round(iconSize * 0.34),
                      fontWeight: 900,
                      color: frameInk,
                      fontFamily: serifFont,
                      fontStyle: 'italic',
                    }}
                  >
                    {(scene.title || scene.eyebrow || 'V').trim().charAt(0).toUpperCase()}
                  </div>
                )}
              </div>
            )}
          </div>

          {scene.title ? (
            <div
              style={{
                fontSize: fitTextToWidth({
                  text: scene.title,
                  withinWidth: layout.contentMaxWidth,
                  fontFamily,
                  fontWeight: 900,
                  minFontSize: Math.max(24, Math.round(baseUnit * 0.036)),
                  maxFontSize: Math.max(46, Math.round(baseUnit * 0.068)),
                  fallbackFontSize: Math.max(32, Math.round(baseUnit * 0.05)),
                }),
                fontWeight: 900,
                textAlign: 'center',
                lineHeight: 1.08,
                color: textPrimary,
                textTransform: treatment === 'mono-accent' ? 'uppercase' : 'none',
                letterSpacing: treatment === 'mono-accent' ? '-0.02em' : '-0.01em',
                maxWidth: layout.contentMaxWidth * 0.94,
              }}
            >
              {scene.title}
            </div>
          ) : null}

          {scene.subtitle ? (
            <div
              style={{
                fontSize: Math.max(18, Math.round(baseUnit * 0.028)),
                fontWeight: 600,
                color: textMuted,
                textAlign: 'center',
                maxWidth: layout.contentMaxWidth * 0.88,
                fontFamily: treatment === 'paper-frame' ? serifFont : fontFamily,
                fontStyle: treatment === 'paper-frame' ? 'italic' : 'normal',
              }}
            >
              {scene.subtitle}
            </div>
          ) : null}

          {scene.source ? (
            <div
              style={{
                fontSize: Math.max(14, Math.round(baseUnit * 0.02)),
                fontWeight: 700,
                color: secondary,
                letterSpacing: '0.06em',
                textTransform: 'uppercase',
              }}
            >
              {scene.source}
            </div>
          ) : null}
        </div>
      </DottedCanvasBackdrop>
    </AbsoluteFill>
  );
};

const UiCursorPointer: React.FC<{ color: string; size?: number }> = ({
  color,
  size = 34,
}) => (
  <svg width={size} height={size} viewBox="0 0 28 28" fill="none">
    <path
      d="M5 3l17 10.5-7.4 1.6L11 23 5 3z"
      fill="#ffffff"
      stroke={color}
      strokeWidth="2.4"
      strokeLinejoin="round"
    />
  </svg>
);

const UiMockupCutaway: React.FC<{
  scene: EdlCutawayScene;
  durationInFrames: number;
  localFrame: number;
  fps: number;
  layout: VideoLayoutMetrics;
  accent: string;
  secondary: string;
  bgHex: string;
  cardBg: string;
  cardBorder: string;
  textPrimary: string;
  textSecondary: string;
  textMuted: string;
  isLightTheme: boolean;
  isGlass: boolean;
  backdropStyle: BackdropStyleVariant;
  fontFamily: string;
  damping: number;
  stiffness: number;
  mass: number;
  envelope: ReturnType<typeof resolveCutawayEnvelope>;
}> = ({
  scene,
  durationInFrames,
  localFrame,
  fps,
  layout,
  accent,
  secondary,
  bgHex,
  cardBg,
  cardBorder,
  textPrimary,
  textSecondary,
  textMuted,
  isLightTheme,
  isGlass,
  backdropStyle,
  fontFamily,
  damping,
  stiffness,
  mass,
  envelope,
}) => {
  const baseUnit = layout.baseUnit;
  const variant = scene.uiVariant ?? 'prompt-box';
  const enter = spring({
    frame: localFrame,
    fps,
    config: { damping, stiffness, mass },
  });
  const cardWidth = Math.min(layout.contentMaxWidth, 820);
  const cardRadius = Math.round(baseUnit * 0.032);
  const cardStyle: React.CSSProperties = isGlass
    ? {
        ...buildLiquidGlassStyle(cardRadius, isLightTheme),
        width: '100%',
        maxWidth: cardWidth,
        padding: `${Math.round(baseUnit * 0.036)}px ${Math.round(baseUnit * 0.04)}px`,
      }
    : {
        width: '100%',
        maxWidth: cardWidth,
        backgroundColor: cardBg,
        border: `2px solid ${cardBorder}`,
        borderRadius: cardRadius,
        padding: `${Math.round(baseUnit * 0.036)}px ${Math.round(baseUnit * 0.04)}px`,
        boxShadow: isLightTheme
          ? '0 18px 40px rgba(0,0,0,0.12)'
          : '0 22px 54px rgba(0,0,0,0.45)',
        position: 'relative',
        overflow: 'hidden',
      };

  const renderBody = (): React.ReactNode => {
    if (variant === 'poll') {
      const pollItems =
        scene.items && scene.items.length > 0
          ? scene.items.slice(0, 4)
          : [
              { title: 'Opsi A', value: 68, valueLabel: '68%' },
              { title: 'Opsi B', value: 32, valueLabel: '32%' },
            ];
      const maxVal = Math.max(
        1,
        ...pollItems.map((it) => (typeof it.value === 'number' && Number.isFinite(it.value) ? it.value : 0)),
      );
      return (
        <div style={{ display: 'flex', flexDirection: 'column', gap: Math.round(baseUnit * 0.024) }}>
          <div
            style={{
              fontSize: Math.max(22, Math.round(baseUnit * 0.038)),
              fontWeight: 900,
              color: textPrimary,
              lineHeight: 1.18,
            }}
          >
            {scene.title || 'Pilih Pendapatmu'}
          </div>
          <div style={{ display: 'flex', flexDirection: 'column', gap: Math.round(baseUnit * 0.016) }}>
            {pollItems.map((item, idx) => {
              const rawVal = typeof item.value === 'number' && Number.isFinite(item.value) ? item.value : 50;
              const isWinner = rawVal >= maxVal;
              const fillSpring = spring({
                frame: Math.max(0, localFrame - 6 - idx * 5),
                fps,
                config: { damping, stiffness, mass },
              });
              const pct = Math.max(4, Math.min(100, rawVal * fillSpring));
              return (
                <div
                  key={`${scene.id}-poll-${idx}`}
                  style={{
                    position: 'relative',
                    overflow: 'hidden',
                    borderRadius: Math.round(baseUnit * 0.018),
                    border: `2px solid ${isWinner ? accent : cardBorder}`,
                    backgroundColor: isLightTheme ? 'rgba(10,10,10,0.05)' : 'rgba(255,255,255,0.06)',
                    padding: `${Math.round(baseUnit * 0.018)}px ${Math.round(baseUnit * 0.026)}px`,
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                  }}
                >
                  <div
                    style={{
                      position: 'absolute',
                      left: 0,
                      top: 0,
                      bottom: 0,
                      width: `${pct.toFixed(1)}%`,
                      backgroundColor: isWinner ? `${accent}38` : isLightTheme ? 'rgba(10,10,10,0.08)' : 'rgba(255,255,255,0.12)',
                    }}
                  />
                  <span style={{ position: 'relative', fontSize: Math.max(18, Math.round(baseUnit * 0.028)), fontWeight: 800, color: textPrimary }}>
                    {item.title}
                  </span>
                  <span
                    style={{
                      position: 'relative',
                      fontSize: Math.max(18, Math.round(baseUnit * 0.028)),
                      fontWeight: 900,
                      fontVariantNumeric: 'tabular-nums',
                      color: isWinner ? accent : textSecondary,
                    }}
                  >
                    {item.valueLabel || `${Math.round(rawVal)}%`}
                  </span>
                </div>
              );
            })}
          </div>
          {scene.uiStatusText ? (
            <div style={{ fontSize: Math.max(15, Math.round(baseUnit * 0.022)), fontWeight: 700, color: textMuted }}>
              {scene.uiStatusText}
            </div>
          ) : null}
        </div>
      );
    }

    if (variant === 'rating') {
      const ratingVal = Math.max(
        1,
        Math.min(5, Math.round(scene.uiRatingValue ?? 5)),
      );
      return (
        <div
          style={{
            display: 'flex',
            flexDirection: 'column',
            alignItems: 'center',
            textAlign: 'center',
            gap: Math.round(baseUnit * 0.02),
          }}
        >
          <div style={{ display: 'flex', gap: Math.round(baseUnit * 0.014) }}>
            {[1, 2, 3, 4, 5].map((starIdx) => {
              const starSpring = spring({
                frame: Math.max(0, localFrame - starIdx * 3),
                fps,
                config: { damping: 12, stiffness: 200, mass: 0.7 },
              });
              const active = starIdx <= ratingVal;
              return (
                <svg
                  key={`star-${starIdx}`}
                  width={Math.max(32, Math.round(baseUnit * 0.068))}
                  height={Math.max(32, Math.round(baseUnit * 0.068))}
                  viewBox="0 0 24 24"
                  style={{ transform: `scale(${starSpring.toFixed(3)})` }}
                >
                  <path
                    d="M12 2.4l2.9 6.2 6.8.9-5 4.8 1.2 6.8L12 17.8 6.1 21.1l1.2-6.8-5-4.8 6.8-.9L12 2.4z"
                    fill={active ? accent : 'transparent'}
                    stroke={active ? accent : textMuted}
                    strokeWidth="2"
                    strokeLinejoin="round"
                  />
                </svg>
              );
            })}
          </div>
          <div
            style={{
              fontSize: Math.max(24, Math.round(baseUnit * 0.044)),
              fontWeight: 900,
              color: textPrimary,
              fontVariantNumeric: 'tabular-nums',
            }}
          >
            {`${(scene.uiRatingValue ?? 5).toFixed(1)} / 5.0`}
          </div>
          {scene.title ? (
            <div style={{ fontSize: Math.max(20, Math.round(baseUnit * 0.032)), fontWeight: 700, color: textSecondary }}>
              {scene.title}
            </div>
          ) : null}
          {scene.subtitle ? (
            <div style={{ fontSize: Math.max(16, Math.round(baseUnit * 0.024)), fontWeight: 600, color: textMuted }}>
              {scene.subtitle}
            </div>
          ) : null}
        </div>
      );
    }

    if (variant === 'mini-timeline') {
      const playheadPct = interpolate(
        localFrame,
        [0, Math.max(1, durationInFrames)],
        [6, 94],
        { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
      );
      const tracks = [
        { label: 'VIDEO', segs: [{ left: 0, width: 42, color: accent }, { left: 44, width: 56, color: accent }] },
        { label: 'B-ROLL', segs: [{ left: 20, width: 26, color: secondary }, { left: 66, width: 22, color: secondary }] },
        { label: 'AUDIO', segs: [{ left: 0, width: 100, color: isLightTheme ? '#334155' : '#94a3b8' }] },
      ];
      return (
        <div style={{ display: 'flex', flexDirection: 'column', gap: Math.round(baseUnit * 0.022) }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
            <span style={{ fontSize: Math.max(18, Math.round(baseUnit * 0.03)), fontWeight: 900, color: textPrimary }}>
              {scene.title || 'Timeline Edit'}
            </span>
            <span
              style={{
                fontSize: Math.max(14, Math.round(baseUnit * 0.02)),
                fontWeight: 800,
                color: accent,
                fontVariantNumeric: 'tabular-nums',
              }}
            >
              {scene.uiStatusText || '30 FPS • SYNC'}
            </span>
          </div>
          <div style={{ position: 'relative', display: 'flex', flexDirection: 'column', gap: Math.round(baseUnit * 0.014) }}>
            {tracks.map((tr) => (
              <div key={tr.label} style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
                <span
                  style={{
                    width: Math.max(58, Math.round(baseUnit * 0.095)),
                    fontSize: Math.max(16, Math.round(baseUnit * 0.022)),
                    fontWeight: 900,
                    letterSpacing: '0.08em',
                    color: textMuted,
                  }}
                >
                  {tr.label}
                </span>
                <div
                  style={{
                    flex: 1,
                    position: 'relative',
                    height: Math.max(22, Math.round(baseUnit * 0.036)),
                    borderRadius: 6,
                    backgroundColor: isLightTheme ? 'rgba(10,10,10,0.07)' : 'rgba(255,255,255,0.08)',
                    overflow: 'hidden',
                  }}
                >
                  {tr.segs.map((seg, sIdx) => (
                    <div
                      key={`${tr.label}-${sIdx}`}
                      style={{
                        position: 'absolute',
                        top: 3,
                        bottom: 3,
                        left: `${seg.left}%`,
                        width: `${seg.width}%`,
                        borderRadius: 4,
                        backgroundColor: seg.color,
                        opacity: 0.9,
                      }}
                    />
                  ))}
                </div>
              </div>
            ))}
            <div
              style={{
                position: 'absolute',
                top: -6,
                bottom: -6,
                left: `calc(${Math.max(58, Math.round(baseUnit * 0.095)) + 12}px + (100% - ${Math.max(58, Math.round(baseUnit * 0.095)) + 12}px) * ${(playheadPct / 100).toFixed(3)})`,
                width: 3,
                backgroundColor: textPrimary,
              }}
            />
          </div>
        </div>
      );
    }

    if (variant === 'cta-follow') {
      const clicked = localFrame >= Math.max(18, Math.round(durationInFrames * 0.48));
      const cursorX = interpolate(
        localFrame,
        [4, Math.max(16, Math.round(durationInFrames * 0.42))],
        [120, 0],
        { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
      );
      const cursorY = interpolate(
        localFrame,
        [4, Math.max(16, Math.round(durationInFrames * 0.42))],
        [54, 8],
        { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
      );
      const handle = scene.uiHandle?.trim() || DEFAULT_OFFICIAL_AI_CTA_HANDLE;
      return (
        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: Math.round(baseUnit * 0.024),
            position: 'relative',
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: Math.round(baseUnit * 0.02) }}>
            <div
              style={{
                width: Math.max(52, Math.round(baseUnit * 0.088)),
                height: Math.max(52, Math.round(baseUnit * 0.088)),
                borderRadius: 9999,
                backgroundColor: accent,
                color: getReadableTextColor(accent),
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                fontSize: Math.max(22, Math.round(baseUnit * 0.036)),
                fontWeight: 900,
              }}
            >
              {handle.replace(/^@/, '').charAt(0).toUpperCase()}
            </div>
            <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
              <span style={{ fontSize: Math.max(20, Math.round(baseUnit * 0.032)), fontWeight: 900, color: textPrimary }}>
                {handle}
              </span>
              <span style={{ fontSize: Math.max(15, Math.round(baseUnit * 0.022)), fontWeight: 600, color: textMuted }}>
                {scene.title || scene.subtitle || DEFAULT_OFFICIAL_AI_CTA_TAGLINE}
              </span>
            </div>
          </div>
          <div style={{ position: 'relative' }}>
            <div
              style={{
                padding: `${Math.round(baseUnit * 0.014)}px ${Math.round(baseUnit * 0.03)}px`,
                borderRadius: 9999,
                backgroundColor: clicked ? 'transparent' : accent,
                border: `2.5px solid ${accent}`,
                color: clicked ? accent : getReadableTextColor(accent),
                fontSize: Math.max(16, Math.round(baseUnit * 0.025)),
                fontWeight: 900,
                transform: clicked ? 'scale(0.95)' : 'scale(1)',
              }}
            >
              {clicked ? 'MENGIKUTI ✓' : 'IKUTI'}
            </div>
            <div
              style={{
                position: 'absolute',
                right: 4,
                bottom: -18,
                transform: `translate(${cursorX.toFixed(1)}px, ${cursorY.toFixed(1)}px)`,
              }}
            >
              <UiCursorPointer color="#0a0a0a" size={Math.max(26, Math.round(baseUnit * 0.042))} />
            </div>
          </div>
        </div>
      );
    }

    // Default: 'prompt-box'
    const fullPrompt = scene.uiPromptText || scene.title || 'Buat gaya editorial yang tajam';
    const typedCount = Math.round(
      interpolate(
        localFrame,
        [2, Math.max(12, Math.round(durationInFrames * 0.65))],
        [0, fullPrompt.length],
        { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
      ),
    );
    const typedText = fullPrompt.slice(0, typedCount);
    const cursorOn = Math.floor(localFrame / 8) % 2 === 0;
    return (
      <div style={{ display: 'flex', flexDirection: 'column', gap: Math.round(baseUnit * 0.02) }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
          <span
            style={{
              fontSize: Math.max(14, Math.round(baseUnit * 0.02)),
              fontWeight: 900,
              letterSpacing: '0.12em',
              textTransform: 'uppercase',
              color: accent,
            }}
          >
            {scene.eyebrow || 'COMMAND'}
          </span>
          {scene.uiStatusText ? (
            <span
              style={{
                fontSize: Math.max(16, Math.round(baseUnit * 0.022)),
                fontWeight: 800,
                padding: '4px 10px',
                borderRadius: 9999,
                backgroundColor: isLightTheme ? 'rgba(10,10,10,0.08)' : 'rgba(255,255,255,0.1)',
                color: textSecondary,
              }}
            >
              {scene.uiStatusText}
            </span>
          ) : null}
        </div>
        <div
          style={{
            borderRadius: Math.round(baseUnit * 0.02),
            border: `2px solid ${accent}88`,
            backgroundColor: isLightTheme ? '#f8fafc' : 'rgba(5, 7, 13, 0.8)',
            padding: `${Math.round(baseUnit * 0.022)}px ${Math.round(baseUnit * 0.026)}px`,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 16,
            minHeight: Math.max(60, Math.round(baseUnit * 0.092)),
          }}
        >
          <span
            style={{
              fontSize: Math.max(20, Math.round(baseUnit * 0.032)),
              fontWeight: 700,
              color: textPrimary,
              lineHeight: 1.25,
            }}
          >
            {typedText}
            <span style={{ opacity: cursorOn ? 1 : 0, color: accent }}>|</span>
          </span>
          <div
            style={{
              width: Math.max(42, Math.round(baseUnit * 0.064)),
              height: Math.max(42, Math.round(baseUnit * 0.064)),
              borderRadius: 9999,
              backgroundColor: accent,
              color: getReadableTextColor(accent),
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center',
              fontSize: Math.max(18, Math.round(baseUnit * 0.028)),
              fontWeight: 900,
              flexShrink: 0,
            }}
          >
            ↑
          </div>
        </div>
        {scene.subtitle ? (
          <div style={{ fontSize: Math.max(16, Math.round(baseUnit * 0.024)), fontWeight: 600, color: textMuted }}>
            {scene.subtitle}
          </div>
        ) : null}
      </div>
    );
  };

  return (
    <AbsoluteFill
      style={{
        opacity: envelope.opacity,
        transform: envelope.transform,
        clipPath: envelope.clipPath,
        pointerEvents: 'none',
      }}
    >
      <DottedCanvasBackdrop bgHex={bgHex} accentHex={accent} backdropStyle={backdropStyle}>
        <div
          style={{
            position: 'absolute',
            top: layout.safeTop,
            bottom: Math.max(layout.safeBottom, layout.captionBottom + 110),
            left: layout.paddingLeft,
            right: layout.paddingRight,
            display: 'flex',
            flexDirection: 'column',
            alignItems: 'center',
            justifyContent: 'center',
            gap: Math.round(baseUnit * 0.026),
            fontFamily,
          }}
        >
          {variant !== 'prompt-box' && scene.eyebrow ? (
            <div
              style={{
                fontSize: Math.max(18, Math.round(baseUnit * 0.025)),
                fontWeight: 900,
                letterSpacing: '0.16em',
                textTransform: 'uppercase',
                color: accent,
              }}
            >
              {scene.eyebrow}
            </div>
          ) : null}
          <div
            style={{
              ...cardStyle,
              transform: `scale(${interpolate(enter, [0, 1], [0.9, 1]).toFixed(3)}) translateY(${interpolate(enter, [0, 1], [24, 0]).toFixed(1)}px)`,
            }}
          >
            {isGlass ? <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} /> : null}
            {renderBody()}
          </div>
        </div>
      </DottedCanvasBackdrop>
    </AbsoluteFill>
  );
};

export const CutawaySceneOverlay: React.FC<CutawaySceneOverlayProps> = ({
  scene,
  durationInFrames,
  layout,
  accentHex,
  secondaryHex,
  fontFamily = DEFAULT_VIDEO_FONT_FAMILY,
  backdropStyle = 'dotted-grid',
  damping,
  stiffness,
  mass,
  customCutaways,
  surfacePalette,
}) => {
  const localFrame = useCurrentFrame();
  const { fps } = useVideoConfig();
  const envelope = resolveCutawayEnvelope(scene.transition, localFrame, durationInFrames);
  const accent = scene.accentHex?.trim() || accentHex;
  const secondary = scene.secondaryHex?.trim() || secondaryHex;
  const isLightTheme = Boolean(surfacePalette?.isLight);
  const bgHex = scene.backgroundHex?.trim() || surfacePalette?.backdropBg || '#060913';
  const textPrimary = surfacePalette?.textPrimary || '#f8fafc';
  const textSecondary = surfacePalette?.textSecondary || '#e2e8f0';
  const textMuted = surfacePalette?.textMuted || 'rgba(203, 213, 225, 0.92)';
  const cardBg = surfacePalette?.cardBg || 'rgba(15, 23, 42, 0.95)';
  const cardBgMuted = surfacePalette?.cardBgMuted || 'rgba(11, 15, 28, 0.82)';
  const cardBorder = surfacePalette?.cardBorder || 'rgba(255,255,255,0.16)';
  const isGlass = scene.surfaceStyle === 'liquid-glass';
  const baseUnit = layout.baseUnit;

  if (scene.kind === 'custom' && scene.customKey && customCutaways?.[scene.customKey]) {
    const CustomScene = customCutaways[scene.customKey];
    return (
      <AbsoluteFill
        style={{
          opacity: envelope.opacity,
          transform: envelope.transform,
          clipPath: envelope.clipPath,
          pointerEvents: 'none',
        }}
      >
        <CustomScene
          scene={scene}
          durationInFrames={durationInFrames}
          layout={layout}
          accentHex={accent}
          secondaryHex={secondary}
          fontFamily={fontFamily}
        />
      </AbsoluteFill>
    );
  }

  const stagePad = {
    position: 'absolute' as const,
    top: layout.safeTop,
    bottom: Math.max(layout.safeBottom, layout.captionBottom + 110),
    left: layout.paddingLeft,
    right: layout.paddingRight,
    display: 'flex',
    flexDirection: 'column' as const,
    alignItems: 'center',
    justifyContent: 'center',
    fontFamily,
  };

  const enter = spring({
    frame: localFrame,
    fps,
    config: { damping, stiffness, mass },
  });

  if (scene.kind === 'steps') {
    const items = (scene.items ?? []).slice(0, 5);
    const totalCount = Math.max(1, items.length);
    const activeFloat = interpolate(
      localFrame,
      [0, Math.max(1, durationInFrames * 0.85)],
      [0, totalCount - 0.1],
      { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
    );
    const activeIdx = Math.min(totalCount - 1, Math.floor(activeFloat));
    const connectorPath = 'M 2 0 L 2 100';
    const pathProgress = interpolate(
      localFrame,
      [2, Math.max(6, Math.round(durationInFrames * 0.8))],
      [0, 1],
      { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
    );
    const evolved = evolvePath(pathProgress, connectorPath);
    const stepShiftPx = Math.max(0, activeIdx - 1) * Math.round(baseUnit * 0.14);

    return (
      <AbsoluteFill
        style={{
          opacity: envelope.opacity,
          transform: envelope.transform,
          clipPath: envelope.clipPath,
          pointerEvents: 'none',
        }}
      >
        <DottedCanvasBackdrop bgHex={bgHex} accentHex={accent} backdropStyle={backdropStyle}>
          <div style={{ ...stagePad, justifyContent: 'flex-start', paddingTop: Math.round(baseUnit * 0.08) }}>
            {scene.eyebrow ? (
              <div
                style={{
                  fontSize: Math.max(18, Math.round(baseUnit * 0.026)),
                  fontWeight: 900,
                  letterSpacing: '0.12em',
                  textTransform: 'uppercase',
                  color: accent,
                  marginBottom: Math.round(baseUnit * 0.015),
                }}
              >
                {scene.eyebrow}
              </div>
            ) : null}
            {scene.title ? (
              <div
                style={{
                  fontSize: fitTextToWidth({
                    text: scene.title,
                    withinWidth: layout.contentMaxWidth,
                    fontFamily,
                    fontWeight: 900,
                    minFontSize: Math.max(24, Math.round(baseUnit * 0.036)),
                    maxFontSize: Math.max(42, Math.round(baseUnit * 0.068)),
                    fallbackFontSize: Math.max(30, Math.round(baseUnit * 0.048)),
                  }),
                  fontWeight: 900,
                  color: textPrimary,
                  textAlign: 'center',
                  lineHeight: 1.08,
                  marginBottom: Math.round(baseUnit * 0.038),
                }}
              >
                {scene.title}
              </div>
            ) : null}

            <div
              style={{
                position: 'relative',
                width: '100%',
                maxWidth: Math.min(layout.contentMaxWidth, 820),
                display: 'flex',
                flexDirection: 'column',
                gap: Math.round(baseUnit * 0.028),
                paddingLeft: Math.round(baseUnit * 0.055),
                transform: `translateY(-${stepShiftPx}px)`,
              }}
            >
              <svg
                viewBox="0 0 4 100"
                preserveAspectRatio="none"
                style={{
                  position: 'absolute',
                  left: Math.round(baseUnit * 0.018),
                  top: 8,
                  bottom: 8,
                  width: 4,
                  height: 'calc(100% - 16px)',
                  overflow: 'visible',
                }}
              >
                <path d={connectorPath} stroke={isLightTheme ? 'rgba(15,23,42,0.16)' : 'rgba(255,255,255,0.16)'} strokeWidth="2.5" fill="none" />
                <path
                  d={connectorPath}
                  stroke={accent}
                  strokeWidth="3"
                  fill="none"
                  strokeDasharray={evolved.strokeDasharray}
                  strokeDashoffset={evolved.strokeDashoffset}
                />
              </svg>

              {items.map((item, idx) => {
                const startF = Math.round((durationInFrames * idx) / Math.max(1, totalCount) * 0.78);
                const itemSpring = spring({
                  frame: Math.max(0, localFrame - startF),
                  fps,
                  config: { damping, stiffness, mass },
                });
                const isActive = idx === activeIdx;
                const badgeText = item.badge?.trim() || String(idx + 1).padStart(2, '0');
                const cardAccent = item.accentHex?.trim() || accent;
                return (
                  <div
                    key={`${scene.id}-step-${idx}`}
                    style={{
                      display: 'flex',
                      flexDirection: 'column',
                      gap: Math.round(baseUnit * 0.008),
                      padding: `${Math.round(baseUnit * 0.024)}px ${Math.round(baseUnit * 0.03)}px`,
                      ...(isGlass
                        ? {
                            ...buildLiquidGlassStyle(Math.round(baseUnit * 0.022), isLightTheme),
                            border: isActive ? `2px solid ${cardAccent}` : `1.5px solid ${cardBorder}`,
                          }
                        : {
                            borderRadius: Math.round(baseUnit * 0.022),
                            backgroundColor: isActive ? cardBg : cardBgMuted,
                            border: isActive ? `2px solid ${cardAccent}` : `1.5px solid ${cardBorder}`,
                          }),
                      opacity: Math.max(0.2, Math.min(1, itemSpring)) * (isActive ? 1 : 0.78),
                      transform: `translateX(${interpolate(itemSpring, [0, 1], [28, 0]).toFixed(1)}px) scale(${(isActive ? 1.02 : 0.98).toFixed(3)})`,
                    }}
                  >
                    {isGlass && isActive ? (
                      <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} />
                    ) : null}
                    <div
                      style={{
                        display: 'flex',
                        alignItems: 'center',
                        gap: Math.round(baseUnit * 0.018),
                      }}
                    >
                      <span
                        style={{
                          fontSize: Math.max(16, Math.round(baseUnit * 0.032)),
                          fontWeight: 900,
                          fontVariantNumeric: 'tabular-nums',
                          color: cardAccent,
                          letterSpacing: '-0.02em',
                        }}
                      >
                        {badgeText}
                      </span>
                      <span
                        style={{
                          fontSize: Math.max(18, Math.round(baseUnit * 0.03)),
                          fontWeight: 800,
                          color: textPrimary,
                          lineHeight: 1.15,
                        }}
                      >
                        {item.title}
                      </span>
                    </div>
                    {item.subtitle ? (
                      <div
                        style={{
                          fontSize: Math.max(17, Math.round(baseUnit * 0.026)),
                          fontWeight: 600,
                          color: textSecondary,
                          lineHeight: 1.35,
                        }}
                      >
                        {item.subtitle}
                      </div>
                    ) : null}
                  </div>
                );
              })}
            </div>
          </div>
        </DottedCanvasBackdrop>
      </AbsoluteFill>
    );
  }

  if (scene.kind === 'stat') {
    const statScale = interpolate(enter, [0, 1], [0.76, 1], {
      extrapolateLeft: 'clamp',
      extrapolateRight: 'clamp',
    });
    const statContent = (
      <>
        {isGlass ? <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} /> : null}
        {scene.eyebrow ? (
          <div
            style={{
              fontSize: Math.max(18, Math.round(baseUnit * 0.028)),
              fontWeight: 900,
              letterSpacing: '0.14em',
              textTransform: 'uppercase',
              color: textSecondary,
              marginBottom: Math.round(baseUnit * 0.018),
            }}
          >
            {scene.eyebrow}
          </div>
        ) : null}
        <div
          style={{
            fontSize: fitTextToWidth({
              text: scene.title || '3×',
              withinWidth: isGlass ? layout.contentMaxWidth * 0.84 : layout.contentMaxWidth,
              fontFamily,
              fontWeight: 900,
              minFontSize: Math.max(54, Math.round(baseUnit * 0.095)),
              maxFontSize: Math.max(140, Math.round(baseUnit * 0.24)),
              fallbackFontSize: Math.max(96, Math.round(baseUnit * 0.16)),
            }),
            fontWeight: 900,
            fontVariantNumeric: 'tabular-nums',
            lineHeight: 0.95,
            letterSpacing: '-0.04em',
            color: accent,
            transform: isGlass ? undefined : `scale(${statScale.toFixed(3)})`,
            textAlign: 'center',
          }}
        >
          {scene.title || '100%'}
        </div>
        {scene.subtitle ? (
          <div
            style={{
              marginTop: Math.round(baseUnit * 0.025),
              maxWidth: layout.contentMaxWidth * 0.88,
              fontSize: Math.max(22, Math.round(baseUnit * 0.038)),
              fontWeight: 800,
              color: textPrimary,
              textAlign: 'center',
              lineHeight: 1.2,
              opacity: Math.min(1, enter),
            }}
          >
            {scene.subtitle}
          </div>
        ) : null}
      </>
    );
    return (
      <AbsoluteFill
        style={{
          opacity: envelope.opacity,
          transform: envelope.transform,
          clipPath: envelope.clipPath,
          pointerEvents: 'none',
        }}
      >
        <DottedCanvasBackdrop bgHex={bgHex} accentHex={accent} backdropStyle={backdropStyle}>
          <div style={stagePad}>
            {isGlass ? (
              <div
                style={{
                  ...buildLiquidGlassStyle(Math.round(baseUnit * 0.038), isLightTheme),
                  padding: `${Math.round(baseUnit * 0.05)}px ${Math.round(baseUnit * 0.055)}px`,
                  maxWidth: layout.contentMaxWidth,
                  display: 'flex',
                  flexDirection: 'column',
                  alignItems: 'center',
                  transform: `scale(${statScale.toFixed(3)})`,
                }}
              >
                {statContent}
              </div>
            ) : (
              statContent
            )}
          </div>
        </DottedCanvasBackdrop>
      </AbsoluteFill>
    );
  }

  if (scene.kind === 'compare') {
    const slideLeft = interpolate(enter, [0, 1], [-36, 0], {
      extrapolateLeft: 'clamp',
      extrapolateRight: 'clamp',
    });
    const slideRight = interpolate(enter, [0, 1], [36, 0], {
      extrapolateLeft: 'clamp',
      extrapolateRight: 'clamp',
    });
    return (
      <AbsoluteFill
        style={{
          opacity: envelope.opacity,
          transform: envelope.transform,
          clipPath: envelope.clipPath,
          pointerEvents: 'none',
        }}
      >
        <DottedCanvasBackdrop bgHex={bgHex} accentHex={accent} backdropStyle={backdropStyle}>
          <div style={{ ...stagePad, gap: Math.round(baseUnit * 0.028) }}>
            {scene.title ? (
              <div
                style={{
                  fontSize: Math.max(22, Math.round(baseUnit * 0.036)),
                  fontWeight: 900,
                  color: textPrimary,
                  textAlign: 'center',
                }}
              >
                {scene.title}
              </div>
            ) : null}
            <div
              style={{
                width: '100%',
                maxWidth: layout.contentMaxWidth,
                display: 'flex',
                flexDirection: layout.isPortrait ? 'column' : 'row',
                gap: Math.round(baseUnit * 0.024),
              }}
            >
              <div
                style={{
                  flex: 1,
                  padding: `${Math.round(baseUnit * 0.032)}px ${Math.round(baseUnit * 0.028)}px`,
                  ...(isGlass
                    ? buildLiquidGlassStyle(Math.round(baseUnit * 0.024), isLightTheme)
                    : {
                        borderRadius: Math.round(baseUnit * 0.024),
                        backgroundColor: cardBgMuted,
                        border: `1.5px solid ${cardBorder}`,
                      }),
                  transform: `translateX(${slideLeft.toFixed(1)}px)`,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: Math.round(baseUnit * 0.012),
                }}
              >
                {isGlass ? <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} /> : null}
                <span
                  style={{
                    fontSize: Math.max(18, Math.round(baseUnit * 0.025)),
                    fontWeight: 900,
                    letterSpacing: '0.1em',
                    textTransform: 'uppercase',
                    color: textMuted,
                  }}
                >
                  {scene.leftLabel || 'SEBELUM'}
                </span>
                <span
                  style={{
                    fontSize: Math.max(22, Math.round(baseUnit * 0.038)),
                    fontWeight: 900,
                    color: textSecondary,
                    lineHeight: 1.15,
                  }}
                >
                  {scene.leftTitle || 'Cara Lama'}
                </span>
              </div>

              <div
                style={{
                  flex: 1,
                  padding: `${Math.round(baseUnit * 0.032)}px ${Math.round(baseUnit * 0.028)}px`,
                  ...(isGlass
                    ? {
                        ...buildLiquidGlassStyle(Math.round(baseUnit * 0.024), isLightTheme),
                        border: `2px solid ${accent}`,
                      }
                    : {
                        borderRadius: Math.round(baseUnit * 0.024),
                        backgroundColor: cardBg,
                        border: `2px solid ${accent}`,
                      }),
                  transform: `translateX(${slideRight.toFixed(1)}px)`,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: Math.round(baseUnit * 0.012),
                }}
              >
                {isGlass ? <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} /> : null}
                <span
                  style={{
                    fontSize: Math.max(18, Math.round(baseUnit * 0.025)),
                    fontWeight: 900,
                    letterSpacing: '0.1em',
                    textTransform: 'uppercase',
                    color: accent,
                  }}
                >
                  {scene.rightLabel || 'SESUDAH'}
                </span>
                <span
                  style={{
                    fontSize: Math.max(22, Math.round(baseUnit * 0.038)),
                    fontWeight: 900,
                    color: textPrimary,
                    lineHeight: 1.15,
                  }}
                >
                  {scene.rightTitle || 'Cara Baru'}
                </span>
              </div>
            </div>
          </div>
        </DottedCanvasBackdrop>
      </AbsoluteFill>
    );
  }

  if (scene.kind === 'quote') {
    return (
      <AbsoluteFill
        style={{
          opacity: envelope.opacity,
          transform: envelope.transform,
          clipPath: envelope.clipPath,
          pointerEvents: 'none',
        }}
      >
        <DottedCanvasBackdrop bgHex={bgHex} accentHex={accent} backdropStyle={backdropStyle}>
          <div style={{ ...stagePad, alignItems: isGlass ? 'center' : 'flex-start' }}>
            <div
              style={{
                width: '100%',
                maxWidth: layout.contentMaxWidth,
                ...(isGlass
                  ? {
                      ...buildLiquidGlassStyle(Math.round(baseUnit * 0.036), isLightTheme),
                      padding: `${Math.round(baseUnit * 0.044)}px ${Math.round(baseUnit * 0.048)}px`,
                    }
                  : {
                      borderLeft: `6px solid ${accent}`,
                      paddingLeft: Math.round(baseUnit * 0.034),
                    }),
                transform: `translateY(${interpolate(enter, [0, 1], [24, 0]).toFixed(1)}px)`,
                opacity: Math.min(1, enter),
                display: 'flex',
                flexDirection: 'column',
                gap: Math.round(baseUnit * 0.022),
              }}
            >
              {isGlass ? <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} /> : null}
              {scene.eyebrow ? (
                <span
                  style={{
                    fontSize: Math.max(18, Math.round(baseUnit * 0.026)),
                    fontWeight: 900,
                    letterSpacing: '0.12em',
                    textTransform: 'uppercase',
                    color: accent,
                  }}
                >
                  {scene.eyebrow}
                </span>
              ) : null}
              <div
                style={{
                  fontSize: fitTextToWidth({
                    text: scene.title || '',
                    withinWidth: layout.contentMaxWidth * 0.86,
                    fontFamily,
                    fontWeight: 800,
                    minFontSize: Math.max(24, Math.round(baseUnit * 0.034)),
                    maxFontSize: Math.max(40, Math.round(baseUnit * 0.056)),
                    fallbackFontSize: Math.max(28, Math.round(baseUnit * 0.044)),
                  }),
                  fontWeight: 800,
                  lineHeight: 1.24,
                  color: textPrimary,
                }}
              >
                {`"${scene.title || ''}"`}
              </div>
              {scene.source ? (
                <span
                  style={{
                    fontSize: Math.max(18, Math.round(baseUnit * 0.026)),
                    fontWeight: 800,
                    color: secondary,
                  }}
                >
                  {`— ${scene.source}`}
                </span>
              ) : null}
            </div>
          </div>
        </DottedCanvasBackdrop>
      </AbsoluteFill>
    );
  }

  if (scene.kind === 'bar-chart') {
    const items = (scene.items ?? []).slice(0, 6);
    const maxVal = Math.max(
      1,
      ...items.map((it) => (typeof it.value === 'number' && Number.isFinite(it.value) ? it.value : 0)),
    );
    return (
      <AbsoluteFill
        style={{
          opacity: envelope.opacity,
          transform: envelope.transform,
          clipPath: envelope.clipPath,
          pointerEvents: 'none',
        }}
      >
        <DottedCanvasBackdrop bgHex={bgHex} accentHex={accent} backdropStyle={backdropStyle}>
          <div style={{ ...stagePad, gap: Math.round(baseUnit * 0.026) }}>
            {scene.eyebrow ? (
              <div
                style={{
                  fontSize: Math.max(18, Math.round(baseUnit * 0.026)),
                  fontWeight: 900,
                  letterSpacing: '0.12em',
                  textTransform: 'uppercase',
                  color: accent,
                }}
              >
                {scene.eyebrow}
              </div>
            ) : null}
            {scene.title ? (
              <div
                style={{
                  fontSize: Math.max(24, Math.round(baseUnit * 0.042)),
                  fontWeight: 900,
                  color: textPrimary,
                  textAlign: 'center',
                }}
              >
                {scene.title}
              </div>
            ) : null}
            <div
              style={{
                width: '100%',
                maxWidth: Math.min(layout.contentMaxWidth, 820),
                ...(isGlass
                  ? {
                      ...buildLiquidGlassStyle(Math.round(baseUnit * 0.03), isLightTheme),
                      padding: `${Math.round(baseUnit * 0.032)}px ${Math.round(baseUnit * 0.036)}px`,
                    }
                  : {}),
                display: 'flex',
                flexDirection: 'column',
                gap: Math.round(baseUnit * 0.022),
              }}
            >
              {isGlass ? <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} /> : null}
              {items.map((item, idx) => {
                const rawVal =
                  typeof item.value === 'number' && Number.isFinite(item.value)
                    ? Math.max(0, item.value)
                    : 0;
                const barSpring = spring({
                  frame: Math.max(0, localFrame - idx * 4),
                  fps,
                  config: { damping, stiffness, mass },
                });
                const pct = Math.max(4, Math.min(100, (rawVal / maxVal) * 100 * barSpring));
                const barColor = item.accentHex?.trim() || (idx === 0 ? accent : secondary);
                return (
                  <div
                    key={`${scene.id}-bar-${idx}`}
                    style={{
                      display: 'flex',
                      flexDirection: 'column',
                      gap: Math.round(baseUnit * 0.008),
                    }}
                  >
                    <div
                      style={{
                        display: 'flex',
                        justifyContent: 'space-between',
                        fontSize: Math.max(18, Math.round(baseUnit * 0.028)),
                        fontWeight: 800,
                        color: textPrimary,
                      }}
                    >
                      <span>{item.title}</span>
                      <span style={{ fontVariantNumeric: 'tabular-nums', color: barColor }}>
                        {item.valueLabel || String(rawVal)}
                      </span>
                    </div>
                    <div
                      style={{
                        width: '100%',
                        height: Math.max(14, Math.round(baseUnit * 0.022)),
                        borderRadius: 9999,
                        backgroundColor: isLightTheme ? 'rgba(15,23,42,0.12)' : 'rgba(255,255,255,0.1)',
                        overflow: 'hidden',
                      }}
                    >
                      <div
                        style={{
                          width: `${pct.toFixed(1)}%`,
                          height: '100%',
                          borderRadius: 9999,
                          backgroundColor: barColor,
                        }}
                      />
                    </div>
                  </div>
                );
              })}
            </div>
            {scene.source ? (
              <div
                style={{
                  fontSize: Math.max(16, Math.round(baseUnit * 0.022)),
                  fontWeight: 600,
                  color: textMuted,
                }}
              >
                {`Sumber: ${scene.source}`}
              </div>
            ) : null}
          </div>
        </DottedCanvasBackdrop>
      </AbsoluteFill>
    );
  }

  if (scene.kind === 'visual-metaphor') {
    return (
      <VisualMetaphorCutaway
        scene={scene}
        durationInFrames={durationInFrames}
        localFrame={localFrame}
        fps={fps}
        layout={layout}
        accent={accent}
        secondary={secondary}
        bgHex={bgHex}
        textPrimary={textPrimary}
        textMuted={textMuted}
        isLightTheme={isLightTheme}
        backdropStyle={backdropStyle}
        fontFamily={fontFamily}
        damping={damping}
        stiffness={stiffness}
        mass={mass}
        envelope={envelope}
      />
    );
  }

  if (scene.kind === 'ui-mockup') {
    return (
      <UiMockupCutaway
        scene={scene}
        durationInFrames={durationInFrames}
        localFrame={localFrame}
        fps={fps}
        layout={layout}
        accent={accent}
        secondary={secondary}
        bgHex={bgHex}
        cardBg={cardBg}
        cardBorder={cardBorder}
        textPrimary={textPrimary}
        textSecondary={textSecondary}
        textMuted={textMuted}
        isLightTheme={isLightTheme}
        isGlass={isGlass}
        backdropStyle={backdropStyle}
        fontFamily={fontFamily}
        damping={damping}
        stiffness={stiffness}
        mass={mass}
        envelope={envelope}
      />
    );
  }

  return null;
};

export interface KineticTitleOverlayProps {
  title: EdlKineticTitle;
  durationInFrames: number;
  layout: VideoLayoutMetrics;
  accentHex: string;
  secondaryHex: string;
  fontFamily?: string;
  damping: number;
  stiffness: number;
  mass: number;
  surfacePalette?: ResolvedSurfacePalette;
}

export const KineticTitleOverlay: React.FC<KineticTitleOverlayProps> = ({
  title,
  durationInFrames,
  layout,
  accentHex,
  secondaryHex,
  fontFamily = DEFAULT_VIDEO_FONT_FAMILY,
  damping,
  stiffness,
  mass,
  surfacePalette,
}) => {
  const localFrame = useCurrentFrame();
  const { fps, width, height } = useVideoConfig();
  const enter = spring({
    frame: localFrame,
    fps,
    config: { damping, stiffness, mass },
  });
  const fadeOut = interpolate(
    localFrame,
    [Math.max(1, durationInFrames - 6), Math.max(2, durationInFrames)],
    [1, 0],
    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
  );
  const opacity = Math.min(1, enter) * fadeOut;
  const accent = title.accentHex?.trim() || accentHex;
  const isLightTheme = Boolean(surfacePalette?.isLight);
  const cardBg = surfacePalette?.cardBg || 'rgba(9, 13, 24, 0.94)';
  const cardBorder = surfacePalette?.cardBorder || 'rgba(255,255,255,0.16)';
  const textPrimary = surfacePalette?.textPrimary || '#f8fafc';
  const textSecondary = surfacePalette?.textSecondary || 'rgba(226, 232, 240, 0.92)';
  const userScale = typeof title.scale === 'number' && Number.isFinite(title.scale)
    ? Math.max(0.6, Math.min(1.6, title.scale))
    : 1;
  const baseUnit = layout.baseUnit;
  const buildOutlineShadow = (strokeHex: string) =>
    `0 3px 0 ${strokeHex}, 3px 0 0 ${strokeHex}, -3px 0 0 ${strokeHex}, 0 -3px 0 ${strokeHex}`;
  const outlineShadow = buildOutlineShadow('#000000');

  const justify =
    title.position === 'top'
      ? 'flex-start'
      : title.position === 'bottom'
        ? 'flex-end'
        : 'center';

  const secondaryFontFamily = title.secondaryItalicSerif
    ? getSerifItalicFontFamily()
    : fontFamily;
  const secondaryFontStyle: React.CSSProperties['fontStyle'] = title.secondaryItalicSerif
    ? 'italic'
    : 'normal';

  if (title.layout === 'depth-poster') {
    const slowDriftScale = interpolate(
      localFrame,
      [0, Math.max(1, durationInFrames)],
      [0.97, 1.04],
      { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
    );
    const riseY = interpolate(enter, [0, 1], [54, 0], {
      extrapolateLeft: 'clamp',
      extrapolateRight: 'clamp',
    });
    const depthJustify =
      title.position === 'bottom'
        ? 'flex-end'
        : title.position === 'center'
          ? 'center'
          : 'flex-start';
    const primaryFontSize = fitTextToWidth({
      text: title.primaryText.toUpperCase(),
      withinWidth: Math.round(width * 0.94),
      fontFamily,
      fontWeight: 900,
      minFontSize: Math.max(76, Math.round(baseUnit * 0.13)),
      maxFontSize: Math.max(180, Math.round(baseUnit * 0.28)),
      fallbackFontSize: Math.max(120, Math.round(baseUnit * 0.2)),
    });
    const isLight = Boolean(title.accentHex?.trim());
    const shapeMode = title.backdropShape ?? 'none';
    return (
      <AbsoluteFill
        style={{
          paddingTop: Math.max(layout.safeTop, Math.round(height * 0.14)),
          paddingBottom: Math.max(layout.safeBottom, Math.round(height * 0.22)),
          paddingLeft: Math.round(width * 0.03),
          paddingRight: Math.round(width * 0.03),
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          justifyContent: depthJustify,
          pointerEvents: 'none',
          opacity,
          fontFamily,
        }}
      >
        <div
          style={{
            position: 'relative',
            display: 'flex',
            flexDirection: 'column',
            alignItems: 'center',
            textAlign: 'center',
            transform: `translateY(${riseY.toFixed(1)}px) scale(${(slowDriftScale * userScale).toFixed(3)})`,
          }}
        >
          {shapeMode === 'circle' ? (
            <div
              style={{
                position: 'absolute',
                top: '50%',
                left: '50%',
                width: Math.round(baseUnit * 0.56),
                height: Math.round(baseUnit * 0.56),
                borderRadius: 9999,
                backgroundColor: accent,
                transform: 'translate(-50%, -50%)',
                zIndex: 0,
              }}
            />
          ) : shapeMode === 'rect' ? (
            <div
              style={{
                position: 'absolute',
                top: '50%',
                left: '50%',
                width: Math.round(width * 0.88),
                height: Math.round(baseUnit * 0.26),
                backgroundColor: accent,
                transform: 'translate(-50%, -50%) rotate(-1.5deg)',
                zIndex: 0,
              }}
            />
          ) : null}
          {title.eyebrow ? (
            <span
              style={{
                position: 'relative',
                zIndex: 1,
                fontSize: Math.max(20, Math.round(baseUnit * 0.03)),
                fontWeight: 900,
                letterSpacing: '0.26em',
                textTransform: 'uppercase',
                color: shapeMode !== 'none' ? getReadableTextColor(accent) : 'rgba(248, 250, 252, 0.92)',
                marginBottom: Math.round(baseUnit * 0.012),
                textShadow: shapeMode !== 'none' ? 'none' : '0 4px 16px rgba(0, 0, 0, 0.65)',
              }}
            >
              {title.eyebrow}
            </span>
          ) : null}
          <span
            style={{
              position: 'relative',
              zIndex: 1,
              fontSize: primaryFontSize,
              fontWeight: 900,
              textTransform: 'uppercase',
              lineHeight: 0.88,
              letterSpacing: '-0.05em',
              color:
                shapeMode !== 'none'
                  ? getReadableTextColor(accent)
                  : isLight
                    ? accent
                    : '#f8fafc',
              textShadow:
                shapeMode !== 'none'
                  ? 'none'
                  : '0 10px 30px rgba(0, 0, 0, 0.65), 0 2px 0 rgba(0, 0, 0, 0.55)',
            }}
          >
            {title.primaryText}
          </span>
          {title.secondaryText ? (
            <span
              style={{
                position: 'relative',
                zIndex: 1,
                marginTop: Math.round(baseUnit * 0.01),
                fontFamily: secondaryFontFamily,
                fontStyle: secondaryFontStyle,
                fontSize: Math.max(28, Math.round(baseUnit * 0.05)),
                fontWeight: title.secondaryItalicSerif ? 700 : 900,
                letterSpacing: title.secondaryItalicSerif ? '0.01em' : '0.08em',
                textTransform: title.secondaryItalicSerif ? 'none' : 'uppercase',
                color: shapeMode !== 'none' ? getReadableTextColor(accent) : secondaryHex,
                textShadow: shapeMode !== 'none' ? 'none' : '0 6px 20px rgba(0, 0, 0, 0.72)',
              }}
            >
              {title.secondaryText}
            </span>
          ) : null}
        </div>
      </AbsoluteFill>
    );
  }

  if (title.layout === 'hero-stat') {
    const isGlass = title.surfaceStyle === 'liquid-glass';
    return (
      <AbsoluteFill
        style={{
          paddingTop: layout.safeTop,
          paddingBottom: Math.max(layout.safeBottom, layout.captionBottom + 100),
          paddingLeft: layout.paddingLeft,
          paddingRight: layout.paddingRight,
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          justifyContent: justify,
          pointerEvents: 'none',
          opacity,
          fontFamily,
        }}
      >
        <div
          style={{
            ...(isGlass
              ? {
                  ...buildLiquidGlassStyle(Math.round(baseUnit * 0.036), isLightTheme),
                  padding: `${Math.round(baseUnit * 0.034)}px ${Math.round(baseUnit * 0.05)}px`,
                }
              : {}),
            display: 'flex',
            flexDirection: 'column',
            alignItems: 'center',
            textAlign: 'center',
            transform: `scale(${(interpolate(enter, [0, 1], [0.78, 1]) * userScale).toFixed(3)})`,
          }}
        >
          {isGlass ? <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} /> : null}
          {title.eyebrow ? (
            <span
              style={{
                fontSize: Math.max(18, Math.round(baseUnit * 0.028)),
                fontWeight: 900,
                letterSpacing: '0.12em',
                textTransform: 'uppercase',
                color: '#f8fafc',
                textShadow: outlineShadow,
              }}
            >
              {title.eyebrow}
            </span>
          ) : null}
          <span
            style={{
              fontSize: fitTextToWidth({
                text: title.primaryText,
                withinWidth: layout.contentMaxWidth,
                fontFamily,
                fontWeight: 900,
                minFontSize: Math.max(54, Math.round(baseUnit * 0.092)),
                maxFontSize: Math.max(132, Math.round(baseUnit * 0.22)),
                fallbackFontSize: Math.max(90, Math.round(baseUnit * 0.155)),
              }),
              fontWeight: 900,
              fontVariantNumeric: 'tabular-nums',
              lineHeight: 0.94,
              letterSpacing: '-0.04em',
              color: accent,
              textShadow: outlineShadow,
            }}
          >
            {title.primaryText}
          </span>
          {title.secondaryText ? (
            <span
              style={{
                marginTop: Math.round(baseUnit * 0.01),
                fontFamily: secondaryFontFamily,
                fontStyle: secondaryFontStyle,
                fontSize: Math.max(24, Math.round(baseUnit * 0.042)),
                fontWeight: title.secondaryItalicSerif ? 700 : 900,
                letterSpacing: title.secondaryItalicSerif ? '0.01em' : '0.05em',
                textTransform: title.secondaryItalicSerif ? 'none' : 'uppercase',
                color: '#ffffff',
                textShadow: outlineShadow,
              }}
            >
              {title.secondaryText}
            </span>
          ) : null}
        </div>
      </AbsoluteFill>
    );
  }

  if (title.layout === 'split') {
    return (
      <AbsoluteFill
        style={{
          paddingLeft: layout.paddingLeft,
          paddingRight: layout.paddingRight,
          paddingTop: layout.safeTop,
          paddingBottom: Math.max(layout.safeBottom, layout.captionBottom + 100),
          display: 'flex',
          alignItems: justify === 'center' ? 'center' : justify,
          justifyContent: 'space-between',
          pointerEvents: 'none',
          opacity,
          fontFamily,
        }}
      >
        <div
          style={{
            maxWidth: '46%',
            fontSize: Math.max(26, Math.round(baseUnit * 0.042 * userScale)),
            fontWeight: 900,
            textTransform: 'uppercase',
            color: '#f8fafc',
            textShadow: outlineShadow,
            transform: `translateX(${interpolate(enter, [0, 1], [-30, 0]).toFixed(1)}px)`,
          }}
        >
          {title.primaryText}
        </div>
        {title.secondaryText ? (
          <div
            style={{
              maxWidth: '46%',
              textAlign: 'right',
              fontFamily: secondaryFontFamily,
              fontStyle: secondaryFontStyle,
              fontSize: Math.max(26, Math.round(baseUnit * 0.042 * userScale)),
              fontWeight: title.secondaryItalicSerif ? 700 : 900,
              textTransform: title.secondaryItalicSerif ? 'none' : 'uppercase',
              color: accent,
              textShadow: outlineShadow,
              transform: `translateX(${interpolate(enter, [0, 1], [30, 0]).toFixed(1)}px)`,
            }}
          >
            {title.secondaryText}
          </div>
        ) : null}
      </AbsoluteFill>
    );
  }

  if (title.layout === 'lower-third') {
    const isGlass = title.surfaceStyle === 'liquid-glass';
    return (
      <AbsoluteFill
        style={{
          paddingLeft: layout.paddingLeft,
          paddingRight: layout.paddingRight,
          paddingBottom: Math.max(layout.safeBottom, layout.captionBottom + 115),
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'flex-start',
          justifyContent: 'flex-end',
          pointerEvents: 'none',
          opacity,
          fontFamily,
        }}
      >
        <div
          style={{
            display: 'flex',
            alignItems: 'stretch',
            ...(isGlass
              ? buildLiquidGlassStyle(Math.round(baseUnit * 0.024), isLightTheme)
              : {
                  backgroundColor: cardBg,
                  border: `1.5px solid ${cardBorder}`,
                  borderRadius: Math.round(baseUnit * 0.014),
                  overflow: 'hidden',
                }),
            transform: `translateX(${interpolate(enter, [0, 1], [-38, 0]).toFixed(1)}px)`,
            maxWidth: layout.contentMaxWidth * 0.92,
          }}
        >
          {isGlass ? <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} /> : null}
          <div style={{ width: 10, backgroundColor: accent }} />
          <div
            style={{
              padding: `${Math.round(baseUnit * 0.02)}px ${Math.round(baseUnit * 0.03)}px`,
              display: 'flex',
              flexDirection: 'column',
              gap: 4,
            }}
          >
            {title.eyebrow ? (
              <span
                style={{
                  fontSize: Math.max(16, Math.round(baseUnit * 0.024)),
                  fontWeight: 900,
                  letterSpacing: '0.1em',
                  textTransform: 'uppercase',
                  color: secondaryHex,
                }}
              >
                {title.eyebrow}
              </span>
            ) : null}
            <span
              style={{
                fontSize: Math.max(24, Math.round(baseUnit * 0.04)),
                fontWeight: 900,
                color: textPrimary,
                lineHeight: 1.12,
              }}
            >
              {title.primaryText}
            </span>
            {title.secondaryText ? (
              <span
                style={{
                  fontFamily: secondaryFontFamily,
                  fontStyle: secondaryFontStyle,
                  fontSize: Math.max(17, Math.round(baseUnit * 0.026)),
                  fontWeight: 700,
                  color: textSecondary,
                }}
              >
                {title.secondaryText}
              </span>
            ) : null}
          </div>
        </div>
      </AbsoluteFill>
    );
  }

  if (title.layout === 'chapter') {
    const isGlass = title.surfaceStyle === 'liquid-glass';
    return (
      <AbsoluteFill
        style={{
          paddingTop: layout.safeTop,
          paddingLeft: layout.paddingLeft,
          paddingRight: layout.paddingRight,
          display: 'flex',
          alignItems: 'flex-start',
          justifyContent: 'flex-start',
          pointerEvents: 'none',
          opacity,
          fontFamily,
        }}
      >
        <div
          style={{
            display: 'inline-flex',
            alignItems: 'center',
            gap: 12,
            padding: `${Math.round(baseUnit * 0.015)}px ${Math.round(baseUnit * 0.028)}px`,
            ...(isGlass
              ? buildLiquidGlassStyle(9999, isLightTheme)
              : {
                  borderRadius: 9999,
                  backgroundColor: cardBg,
                  border: `2.5px solid ${accent}`,
                }),
            transform: `translateY(${interpolate(enter, [0, 1], [-18, 0]).toFixed(1)}px)`,
          }}
        >
          {isGlass ? <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} /> : null}
          <span
            style={{
              width: 11,
              height: 11,
              borderRadius: 9999,
              backgroundColor: accent,
            }}
          />
          <span
            style={{
              fontSize: Math.max(18, Math.round(baseUnit * 0.026)),
              fontWeight: 900,
              letterSpacing: '0.07em',
              textTransform: 'uppercase',
              color: textPrimary,
            }}
          >
            {title.primaryText}
          </span>
        </div>
      </AbsoluteFill>
    );
  }

  // Default: 'slam' comedic / motivational word pop
  return (
    <AbsoluteFill
      style={{
        paddingTop: layout.safeTop,
        paddingBottom: Math.max(layout.safeBottom, layout.captionBottom + 100),
        paddingLeft: layout.paddingLeft,
        paddingRight: layout.paddingRight,
        display: 'flex',
        flexDirection: 'column',
        alignItems: 'center',
        justifyContent: justify,
        pointerEvents: 'none',
        opacity,
        fontFamily,
      }}
    >
      <div
        style={{
          fontSize: fitTextToWidth({
            text: title.primaryText,
            withinWidth: layout.contentMaxWidth,
            fontFamily,
            fontWeight: 900,
            minFontSize: Math.max(36, Math.round(baseUnit * 0.06)),
            maxFontSize: Math.max(92, Math.round(baseUnit * 0.145)),
            fallbackFontSize: Math.max(60, Math.round(baseUnit * 0.095)),
          }),
          fontWeight: 900,
          textTransform: 'uppercase',
          letterSpacing: '-0.02em',
          color: accent,
          textShadow: buildOutlineShadow(getReadableTextColor(accent, '#000000', '#ffffff')),
          textAlign: 'center',
          lineHeight: 1.02,
          transform: `scale(${(interpolate(enter, [0, 1], [1.45, 1]) * userScale).toFixed(3)}) rotate(-2deg)`,
        }}
      >
        {title.primaryText}
      </div>
      {title.secondaryText ? (
        <div
          style={{
            marginTop: Math.round(baseUnit * 0.014),
            fontFamily: secondaryFontFamily,
            fontStyle: secondaryFontStyle,
            fontSize: Math.max(22, Math.round(baseUnit * 0.04)),
            fontWeight: 700,
            color: textPrimary,
            textShadow: buildOutlineShadow(getReadableTextColor(textPrimary, '#000000', '#ffffff')),
            textAlign: 'center',
          }}
        >
          {title.secondaryText}
        </div>
      ) : null}
    </AbsoluteFill>
  );
};

export interface BeatEffectOverlayProps {
  effect: EdlBeatEffect;
  durationInFrames: number;
  accentHex: string;
}

export const BeatEffectOverlay: React.FC<BeatEffectOverlayProps> = ({
  effect,
  durationInFrames,
  accentHex,
}) => {
  const localFrame = useCurrentFrame();
  const color = effect.colorHex?.trim() || (effect.kind === 'flash-cut' ? '#ffffff' : accentHex);
  const strength = Math.max(0.05, Math.min(1, effect.intensity ?? 0.45));

  if (effect.kind === 'flash-cut') {
    const flashOpacity = interpolate(
      localFrame,
      [0, Math.max(1, Math.min(4, durationInFrames))],
      [strength, 0],
      { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
    );
    return (
      <AbsoluteFill
        style={{
          backgroundColor: color,
          opacity: flashOpacity,
          pointerEvents: 'none',
        }}
      />
    );
  }

  if (effect.kind === 'mood-tint') {
    const env = interpolate(
      localFrame,
      [0, 4, Math.max(5, durationInFrames - 5), Math.max(6, durationInFrames)],
      [0, 1, 1, 0],
      { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
    );
    return (
      <AbsoluteFill
        style={{
          backgroundColor: color,
          opacity: env * strength * 0.55,
          pointerEvents: 'none',
        }}
      />
    );
  }

  if (effect.kind === 'vignette-pulse') {
    const env = interpolate(
      localFrame,
      [0, Math.max(2, durationInFrames * 0.25), Math.max(3, durationInFrames)],
      [0, 1, 0],
      { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
    );
    const useSolidBorder = Boolean(effect.colorHex?.trim());
    return (
      <AbsoluteFill
        style={{
          background: useSolidBorder
            ? undefined
            : 'radial-gradient(circle at center, transparent 38%, rgba(0, 0, 0, 0.9) 100%)',
          boxShadow: useSolidBorder ? `inset 0 0 0 14px ${color}` : undefined,
          opacity: env * strength,
          pointerEvents: 'none',
        }}
      />
    );
  }

  // 'bars-snap'
  const barPct = interpolate(
    localFrame,
    [0, 4, Math.max(5, durationInFrames - 5), Math.max(6, durationInFrames)],
    [0, 11 * strength + 4, 11 * strength + 4, 0],
    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
  );
  return (
    <AbsoluteFill style={{ pointerEvents: 'none' }}>
      <div
        style={{
          position: 'absolute',
          top: 0,
          left: 0,
          right: 0,
          height: `${barPct.toFixed(1)}%`,
          backgroundColor: '#000000',
        }}
      />
      <div
        style={{
          position: 'absolute',
          bottom: 0,
          left: 0,
          right: 0,
          height: `${barPct.toFixed(1)}%`,
          backgroundColor: '#000000',
        }}
      />
    </AbsoluteFill>
  );
};

export interface ClipProgressBarProps {
  frame: number;
  totalFrames: number;
  accentHex: string;
  secondaryHex: string;
  paddingTop: number;
  paddingLeft: number;
  paddingRight: number;
}

export const ClipProgressBar: React.FC<ClipProgressBarProps> = ({
  frame,
  totalFrames,
  accentHex,
  paddingTop,
  paddingLeft,
  paddingRight,
}) => {
  const pct = Math.max(0, Math.min(100, (Math.max(0, frame) / Math.max(1, totalFrames)) * 100));
  return (
    <div
      style={{
        position: 'absolute',
        top: Math.max(12, Math.round(paddingTop * 0.45)),
        left: paddingLeft,
        right: paddingRight,
        height: 5,
        borderRadius: 9999,
        backgroundColor: 'rgba(255,255,255,0.18)',
        overflow: 'hidden',
        pointerEvents: 'none',
      }}
    >
      <div
        style={{
          width: `${pct.toFixed(2)}%`,
          height: '100%',
          borderRadius: 9999,
          backgroundColor: accentHex,
        }}
      />
    </div>
  );
};

export interface VideoEffectOverlayProps {
  effect: EdlVideoEffect;
  durationInFrames: number;
  layout: VideoLayoutMetrics;
  accentHex: string;
  secondaryHex: string;
  fontFamily?: string;
}

export const VideoEffectOverlay: React.FC<VideoEffectOverlayProps> = ({
  effect,
  durationInFrames,
  layout,
  accentHex,
  secondaryHex,
  fontFamily = DEFAULT_VIDEO_FONT_FAMILY,
}) => {
  const localFrame = useCurrentFrame();
  const baseUnit = layout.baseUnit;
  const strength =
    typeof effect.intensity === 'number' && Number.isFinite(effect.intensity)
      ? Math.max(0.1, Math.min(1, effect.intensity))
      : 0.9;
  const fade = interpolate(
    localFrame,
    [0, 3, Math.max(4, durationInFrames - 4), Math.max(5, durationInFrames)],
    [0, 1, 1, 0],
    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
  );
  const labelText = effect.label?.trim();

  if (effect.kind === 'red-alert') {
    const alertHex = effect.colorHex?.trim() || '#ef4444';
    const pulse = (Math.sin(localFrame * 0.65) + 1) * 0.5;
    const borderPx = Math.max(6, Math.round(baseUnit * 0.014));
    return (
      <AbsoluteFill style={{ pointerEvents: 'none', opacity: fade }}>
        <div
          style={{
            position: 'absolute',
            inset: 0,
            border: `${borderPx}px solid ${alertHex}`,
            opacity: (0.45 + 0.55 * pulse) * strength,
          }}
        />
        {labelText ? (
          <div
            style={{
              position: 'absolute',
              top: layout.safeTop,
              left: layout.paddingLeft,
              right: layout.paddingRight,
              display: 'flex',
              justifyContent: 'center',
              fontFamily,
            }}
          >
            <div
              style={{
                padding: `${Math.round(baseUnit * 0.012)}px ${Math.round(baseUnit * 0.028)}px`,
                borderRadius: 9999,
                backgroundColor: alertHex,
                color: '#ffffff',
                fontSize: Math.max(18, Math.round(baseUnit * 0.028)),
                fontWeight: 900,
                letterSpacing: '0.1em',
                textTransform: 'uppercase',
              }}
            >
              {labelText}
            </div>
          </div>
        ) : null}
      </AbsoluteFill>
    );
  }

  if (effect.kind === 'tension-pulse') {
    const pulse = (Math.sin(localFrame * 0.42) + 1) * 0.5;
    return (
      <AbsoluteFill
        style={{
          pointerEvents: 'none',
          background: 'radial-gradient(circle at center, transparent 40%, rgba(0, 0, 0, 0.85) 100%)',
          opacity: (0.35 + 0.5 * pulse) * strength * fade,
        }}
      />
    );
  }

  if (effect.kind === 'glitch-snap') {
    // Brief editorial snap flash (first 4 frames only) — never persistent bars across the speaker's face
    const snapFrames = Math.min(4, Math.max(2, durationInFrames));
    if (localFrame >= snapFrames) {
      return null;
    }
    const snapOpacity = interpolate(
      localFrame,
      [0, snapFrames],
      [0.42 * strength, 0],
      { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
    );
    const frameInset = Math.max(8, Math.round(baseUnit * 0.016));
    const barShift = noise2D('glitch-snap-edge', localFrame * 1.6, 0.5) * 14 * strength;
    return (
      <AbsoluteFill style={{ pointerEvents: 'none', opacity: snapOpacity }}>
        <AbsoluteFill
          style={{
            boxShadow: `inset 0 0 0 ${Math.max(4, Math.round(baseUnit * 0.008))}px ${accentHex}`,
            transform: `translateX(${barShift.toFixed(1)}px)`,
          }}
        />
        <div
          style={{
            position: 'absolute',
            top: frameInset,
            left: frameInset,
            right: frameInset,
            height: 2,
            backgroundColor: secondaryHex,
            opacity: 0.75,
          }}
        />
        <div
          style={{
            position: 'absolute',
            bottom: frameInset,
            left: frameInset,
            right: frameInset,
            height: 2,
            backgroundColor: '#f8fafc',
            opacity: 0.75,
          }}
        />
      </AbsoluteFill>
    );
  }

  if (effect.kind === 'vhs-scanlines') {
    const lineCount = 36;
    const recPulse = Math.floor(localFrame / 10) % 2 === 0;
    return (
      <AbsoluteFill style={{ pointerEvents: 'none', opacity: fade }}>
        {Array.from({ length: lineCount }, (_, idx) => (
          <div
            key={`scan-${idx}`}
            style={{
              position: 'absolute',
              left: 0,
              right: 0,
              top: `${((idx / lineCount) * 100).toFixed(2)}%`,
              height: 2,
              backgroundColor: 'rgba(0, 0, 0, 0.22)',
              opacity: strength,
            }}
          />
        ))}
        {labelText ? (
          <div
            style={{
              position: 'absolute',
              top: layout.safeTop,
              left: layout.paddingLeft,
              display: 'flex',
              alignItems: 'center',
              gap: 8,
              padding: `${Math.round(baseUnit * 0.008)}px ${Math.round(baseUnit * 0.018)}px`,
              borderRadius: 6,
              backgroundColor: 'rgba(10, 10, 10, 0.78)',
              fontFamily,
            }}
          >
            <div
              style={{
                width: Math.max(10, Math.round(baseUnit * 0.014)),
                height: Math.max(10, Math.round(baseUnit * 0.014)),
                borderRadius: 9999,
                backgroundColor: '#ef4444',
                opacity: recPulse ? 1 : 0.25,
              }}
            />
            <span
              style={{
                color: '#f8fafc',
                fontSize: Math.max(15, Math.round(baseUnit * 0.022)),
                fontWeight: 800,
                letterSpacing: '0.12em',
                textTransform: 'uppercase',
              }}
            >
              {labelText}
            </span>
          </div>
        ) : null}
      </AbsoluteFill>
    );
  }

  if (effect.kind === 'film-dust-flicker') {
    const scratchX1 = 15 + ((noise2D('dust-x1', Math.floor(localFrame / 2), 0.2) + 1) * 35);
    const scratchX2 = 55 + ((noise2D('dust-x2', Math.floor(localFrame / 3), 1.4) + 1) * 20);
    const showScratch1 = noise2D('dust-s1', localFrame * 0.7, 0.4) > 0.15;
    const showScratch2 = noise2D('dust-s2', localFrame * 0.9, 2.1) > 0.35;
    const dotX = 10 + ((noise2D('dust-dx', localFrame * 1.1, 3.3) + 1) * 40);
    const dotY = 10 + ((noise2D('dust-dy', localFrame * 1.3, 4.7) + 1) * 40);
    return (
      <AbsoluteFill style={{ pointerEvents: 'none', opacity: fade * strength }}>
        {showScratch1 ? (
          <div
            style={{
              position: 'absolute',
              top: 0,
              bottom: 0,
              left: `${scratchX1.toFixed(1)}%`,
              width: 1.5,
              backgroundColor: 'rgba(248, 250, 252, 0.28)',
            }}
          />
        ) : null}
        {showScratch2 ? (
          <div
            style={{
              position: 'absolute',
              top: '12%',
              bottom: '18%',
              left: `${scratchX2.toFixed(1)}%`,
              width: 1,
              backgroundColor: 'rgba(0, 0, 0, 0.32)',
            }}
          />
        ) : null}
        <div
          style={{
            position: 'absolute',
            left: `${dotX.toFixed(1)}%`,
            top: `${dotY.toFixed(1)}%`,
            width: Math.max(3, Math.round(baseUnit * 0.005)),
            height: Math.max(3, Math.round(baseUnit * 0.005)),
            borderRadius: 9999,
            backgroundColor: 'rgba(248, 250, 252, 0.45)',
          }}
        />
      </AbsoluteFill>
    );
  }

  if (effect.kind === 'rgb-glitch-flash') {
    const snapFrames = Math.min(6, Math.max(2, durationInFrames));
    if (localFrame >= snapFrames) {
      return null;
    }
    const snapOpacity = interpolate(localFrame, [0, snapFrames], [0.58 * strength, 0], {
      extrapolateLeft: 'clamp',
      extrapolateRight: 'clamp',
    });
    const shiftCyan = noise2D('rgb-cyan', localFrame * 1.8, 0.3) * 20 * strength;
    const shiftMagenta = -shiftCyan;
    const sliceY = Math.round(((localFrame * 31) % 68) + 12);
    return (
      <AbsoluteFill style={{ pointerEvents: 'none', opacity: snapOpacity }}>
        <div
          style={{
            position: 'absolute',
            inset: 0,
            border: `${Math.max(5, Math.round(baseUnit * 0.01))}px solid #22d3ee`,
            transform: `translateX(${shiftCyan.toFixed(1)}px)`,
          }}
        />
        <div
          style={{
            position: 'absolute',
            inset: 0,
            border: `${Math.max(4, Math.round(baseUnit * 0.008))}px solid #f43f5e`,
            transform: `translateX(${shiftMagenta.toFixed(1)}px)`,
          }}
        />
        <div
          style={{
            position: 'absolute',
            left: 0,
            right: 0,
            top: `${sliceY}%`,
            height: Math.max(4, Math.round(baseUnit * 0.01)),
            backgroundColor: localFrame % 2 === 0 ? '#22d3ee' : '#f43f5e',
            transform: `translateX(${(shiftCyan * 0.8).toFixed(1)}px)`,
            opacity: 0.72,
          }}
        />
      </AbsoluteFill>
    );
  }

  if (effect.kind === 'spotlight-focus') {
    return (
      <AbsoluteFill
        style={{
          pointerEvents: 'none',
          background: `radial-gradient(circle at 50% 42%, transparent 26%, rgba(0, 0, 0, ${(0.72 * strength).toFixed(2)}) 88%)`,
          opacity: fade,
        }}
      />
    );
  }

  if (effect.kind === 'duotone-tint') {
    const tintHex = effect.colorHex?.trim() || accentHex;
    return (
      <AbsoluteFill
        style={{
          pointerEvents: 'none',
          backgroundColor: tintHex,
          opacity: fade * strength * 0.34,
        }}
      />
    );
  }

  if (effect.kind === 'cool-noir') {
    return (
      <AbsoluteFill
        style={{
          pointerEvents: 'none',
          backgroundColor: '#0f172a',
          opacity: fade * strength * 0.24,
        }}
      />
    );
  }

  if (effect.kind === 'warm-amber-glow') {
    return (
      <AbsoluteFill
        style={{
          pointerEvents: 'none',
          backgroundColor: '#d97706',
          opacity: fade * strength * 0.16,
        }}
      />
    );
  }

  if (effect.kind === 'vignette-dramatic') {
    return (
      <AbsoluteFill
        style={{
          pointerEvents: 'none',
          background: `radial-gradient(circle at 50% 48%, transparent 32%, rgba(0, 0, 0, ${(0.82 * strength).toFixed(2)}) 94%)`,
          opacity: fade,
        }}
      />
    );
  }

  if (effect.kind === 'strobe-flash') {
    const beat = localFrame % 6;
    if (beat >= 2) {
      return null;
    }
    return (
      <AbsoluteFill
        style={{
          pointerEvents: 'none',
          backgroundColor: '#ffffff',
          opacity: fade * strength * (beat === 0 ? 0.32 : 0.14),
        }}
      />
    );
  }

  if (effect.kind === 'heartbeat-zoom') {
    return (
      <AbsoluteFill
        style={{
          pointerEvents: 'none',
          boxShadow: `inset 0 0 ${Math.round(baseUnit * 0.08)}px rgba(225, 29, 72, ${(0.38 * strength).toFixed(2)})`,
          opacity: fade,
        }}
      />
    );
  }

  if (effect.kind === 'letterbox-cinematic') {
    const barPct = (11.5 * fade * strength).toFixed(2);
    return (
      <AbsoluteFill style={{ pointerEvents: 'none' }}>
        <div
          style={{
            position: 'absolute',
            top: 0,
            left: 0,
            right: 0,
            height: `${barPct}%`,
            backgroundColor: '#000000',
          }}
        />
        <div
          style={{
            position: 'absolute',
            bottom: 0,
            left: 0,
            right: 0,
            height: `${barPct}%`,
            backgroundColor: '#000000',
          }}
        />
      </AbsoluteFill>
    );
  }

  if (!labelText) {
    return null;
  }

  const badgeAccent = effect.colorHex?.trim() || (effect.kind === 'sepia-flashback' ? '#f59e0b' : accentHex);
  return (
    <AbsoluteFill
      style={{
        pointerEvents: 'none',
        paddingTop: layout.safeTop,
        paddingLeft: layout.paddingLeft,
        paddingRight: layout.paddingRight,
        display: 'flex',
        alignItems: 'flex-start',
        justifyContent: 'flex-end',
        opacity: fade,
        fontFamily,
      }}
    >
      <div
        style={{
          padding: `${Math.round(baseUnit * 0.013)}px ${Math.round(baseUnit * 0.026)}px`,
          borderRadius: Math.round(baseUnit * 0.016),
          backgroundColor: 'rgba(9, 13, 24, 0.94)',
          border: `2.5px solid ${badgeAccent}`,
          color: '#f8fafc',
          fontSize: Math.max(18, Math.round(baseUnit * 0.026)),
          fontWeight: 900,
          letterSpacing: '0.09em',
          textTransform: 'uppercase',
        }}
      >
        {labelText}
      </div>
    </AbsoluteFill>
  );
};

export interface IntroHookOverlayProps {
  hook: EdlIntroHook;
  durationInFrames: number;
  layout: VideoLayoutMetrics;
  accentHex: string;
  secondaryHex: string;
  fontFamily?: string;
  damping: number;
  stiffness: number;
  mass: number;
  surfacePalette?: ResolvedSurfacePalette;
}

export const IntroHookOverlay: React.FC<IntroHookOverlayProps> = ({
  hook,
  durationInFrames,
  layout,
  accentHex,
  secondaryHex,
  fontFamily = DEFAULT_VIDEO_FONT_FAMILY,
  damping,
  stiffness,
  mass,
  surfacePalette,
}) => {
  const localFrame = useCurrentFrame();
  const { fps } = useVideoConfig();
  const enter = spring({
    frame: localFrame,
    fps,
    config: { damping, stiffness, mass },
  });
  const fadeOut = interpolate(
    localFrame,
    [Math.max(2, durationInFrames - 8), Math.max(3, durationInFrames)],
    [1, 0],
    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
  );
  const opacity = Math.min(1, enter) * fadeOut;
  const accent = hook.accentHex?.trim() || accentHex;
  const isLightTheme = Boolean(surfacePalette?.isLight);
  const isGlass = hook.surfaceStyle === 'liquid-glass';
  const cardBg = surfacePalette?.cardBg || 'rgba(11, 16, 32, 0.95)';
  const cardBorder = surfacePalette?.cardBorder || 'rgba(255, 255, 255, 0.16)';
  const textPrimary = surfacePalette?.textPrimary || '#f8fafc';
  const textMuted = surfacePalette?.textMuted || '#cbd5e1';
  const baseUnit = layout.baseUnit;
  const styleKind = hook.style ?? 'headline-slam';
  const titleText = hook.title?.trim() || '';
  if (!titleText) return null;

  const titleFontSize = fitTextToWidth({
    text: titleText,
    withinWidth: Math.max(200, layout.contentMaxWidth * 0.88),
    fontFamily,
    fontWeight: 900,
    minFontSize: Math.max(24, Math.round(baseUnit * 0.036)),
    maxFontSize: Math.max(44, Math.round(baseUnit * 0.064)),
    fallbackFontSize: Math.max(32, Math.round(baseUnit * 0.048)),
  });
  const onAccentText = getReadableTextColor(accent);

  if (styleKind === 'breaking-ticker') {
    return (
      <AbsoluteFill
        style={{
          pointerEvents: 'none',
          paddingTop: layout.safeTop,
          paddingLeft: layout.paddingLeft,
          paddingRight: layout.paddingRight,
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'flex-start',
          justifyContent: 'flex-start',
          opacity,
          fontFamily,
        }}
      >
        <div
          style={{
            width: '100%',
            maxWidth: layout.contentMaxWidth,
            ...(isGlass
              ? {
                  ...buildLiquidGlassStyle(Math.round(baseUnit * 0.016), isLightTheme),
                  borderTop: `4px solid ${accent}`,
                }
              : {
                  backgroundColor: cardBg,
                  border: `1.5px solid ${cardBorder}`,
                  borderTop: `4px solid ${accent}`,
                  borderRadius: Math.round(baseUnit * 0.016),
                  overflow: 'hidden',
                }),
            transform: `translateY(${interpolate(enter, [0, 1], [-20, 0]).toFixed(1)}px)`,
          }}
        >
          {isGlass ? <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} /> : null}
          <div
            style={{
              backgroundColor: accent,
              color: onAccentText,
              padding: `${Math.round(baseUnit * 0.008)}px ${Math.round(baseUnit * 0.02)}px`,
              fontSize: Math.max(15, Math.round(baseUnit * 0.02)),
              fontWeight: 900,
              letterSpacing: '0.1em',
              textTransform: 'uppercase',
            }}
          >
            {hook.eyebrow?.trim() || 'SOROTAN UTAMA'}
          </div>
          <div
            style={{
              padding: `${Math.round(baseUnit * 0.016)}px ${Math.round(baseUnit * 0.022)}px`,
              display: 'flex',
              flexDirection: 'column',
              gap: 4,
            }}
          >
            <div style={{ fontSize: Math.round(titleFontSize * 0.88), fontWeight: 900, color: textPrimary, lineHeight: 1.12 }}>
              {titleText}
            </div>
            {hook.subtitle?.trim() ? (
              <div style={{ fontSize: Math.max(16, Math.round(baseUnit * 0.024)), color: textMuted, fontWeight: 700 }}>
                {hook.subtitle.trim()}
              </div>
            ) : null}
          </div>
        </div>
      </AbsoluteFill>
    );
  }

  if (styleKind === 'minimal-badge') {
    return (
      <AbsoluteFill
        style={{
          pointerEvents: 'none',
          paddingTop: layout.safeTop,
          paddingLeft: layout.paddingLeft,
          paddingRight: layout.paddingRight,
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          justifyContent: 'flex-start',
          opacity,
          fontFamily,
        }}
      >
        <div
          style={{
            padding: `${Math.round(baseUnit * 0.01)}px ${Math.round(baseUnit * 0.024)}px`,
            ...(isGlass
              ? {
                  ...buildLiquidGlassStyle(9999, isLightTheme),
                  border: `2px solid ${accent}`,
                }
              : {
                  borderRadius: 9999,
                  backgroundColor: cardBg,
                  border: `2px solid ${accent}`,
                }),
            transform: `scale(${interpolate(enter, [0, 1], [0.9, 1]).toFixed(3)})`,
            textAlign: 'center',
          }}
        >
          {isGlass ? <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} /> : null}
          <span
            style={{
              fontSize: Math.max(18, Math.round(baseUnit * 0.028)),
              fontWeight: 800,
              color: textPrimary,
              letterSpacing: '0.01em',
            }}
          >
            {titleText}
          </span>
        </div>
      </AbsoluteFill>
    );
  }

  // 'headline-slam' or 'question-card' — compact, high-contrast dark studio card (never blinding yellow slab)
  const isQuestion = styleKind === 'question-card';
  return (
    <AbsoluteFill
      style={{
        pointerEvents: 'none',
        paddingTop: Math.max(16, Math.round(layout.safeTop * 0.72)),
        paddingLeft: layout.paddingLeft,
        paddingRight: layout.paddingRight,
        display: 'flex',
        flexDirection: 'column',
        alignItems: 'center',
        justifyContent: 'flex-start',
        opacity,
        fontFamily,
      }}
    >
      <div
        style={{
          width: '100%',
          maxWidth: Math.min(layout.contentMaxWidth, Math.round(baseUnit * 0.88)),
          ...(isGlass
            ? {
                ...buildLiquidGlassStyle(Math.round(baseUnit * 0.02), isLightTheme),
                borderTop: `4px solid ${accent}`,
              }
            : {
                backgroundColor: cardBg,
                border: `1.5px solid ${cardBorder}`,
                borderTop: `4px solid ${accent}`,
                borderRadius: Math.round(baseUnit * 0.02),
                boxShadow: '0 10px 28px rgba(0, 0, 0, 0.42)',
              }),
          padding: `${Math.round(baseUnit * 0.014)}px ${Math.round(baseUnit * 0.024)}px ${Math.round(baseUnit * 0.016)}px`,
          textAlign: 'center',
          transform: `translateY(${interpolate(enter, [0, 1], [-18, 0]).toFixed(1)}px) scale(${interpolate(enter, [0, 1], [isQuestion ? 0.94 : 1.06, 1]).toFixed(3)})`,
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          gap: Math.round(baseUnit * 0.006),
        }}
      >
        {isGlass ? <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} /> : null}
        {hook.eyebrow?.trim() ? (
          <span
            style={{
              display: 'inline-block',
              padding: `${Math.round(baseUnit * 0.004)}px ${Math.round(baseUnit * 0.016)}px`,
              borderRadius: 9999,
              backgroundColor: accent,
              fontSize: Math.max(16, Math.round(baseUnit * 0.021)),
              fontWeight: 900,
              letterSpacing: '0.1em',
              textTransform: 'uppercase',
              color: onAccentText,
            }}
          >
            {hook.eyebrow.trim()}
          </span>
        ) : null}
        <span
          style={{
            fontSize: titleFontSize,
            fontWeight: 900,
            letterSpacing: '-0.02em',
            lineHeight: 1.08,
            color: textPrimary,
          }}
        >
          {titleText}
        </span>
        {hook.subtitle?.trim() ? (
          <span
            style={{
              fontSize: Math.max(16, Math.round(baseUnit * 0.023)),
              fontWeight: 600,
              lineHeight: 1.25,
              color: textMuted,
            }}
          >
            {hook.subtitle.trim()}
          </span>
        ) : null}
      </div>
    </AbsoluteFill>
  );
};

export interface OutroCtaOverlayProps {
  outro: EdlOutroCta;
  durationInFrames: number;
  layout: VideoLayoutMetrics;
  accentHex: string;
  secondaryHex: string;
  fontFamily?: string;
  backdropStyle?: BackdropStyleVariant;
  damping: number;
  stiffness: number;
  mass: number;
  surfacePalette?: ResolvedSurfacePalette;
}

export const OutroCtaOverlay: React.FC<OutroCtaOverlayProps> = ({
  outro,
  durationInFrames,
  layout,
  accentHex,
  secondaryHex,
  fontFamily = DEFAULT_VIDEO_FONT_FAMILY,
  backdropStyle = 'dotted-grid',
  damping,
  stiffness,
  mass,
  surfacePalette,
}) => {
  const localFrame = useCurrentFrame();
  const { fps } = useVideoConfig();
  const cardEnter = spring({
    frame: localFrame,
    fps,
    config: { damping: Math.max(12, damping), stiffness, mass },
  });
  const headlineEnter = spring({
    frame: Math.max(0, localFrame - 4),
    fps,
    config: { damping: Math.max(14, damping), stiffness: Math.round(stiffness * 0.95), mass },
  });
  const ctaEnter = spring({
    frame: Math.max(0, localFrame - 8),
    fps,
    config: { damping: Math.max(11, damping - 1), stiffness: Math.round(stiffness * 1.05), mass },
  });
  const fadeOut = interpolate(
    localFrame,
    [Math.max(2, durationInFrames - 6), Math.max(3, durationInFrames)],
    [1, 0.94],
    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
  );
  const baseUnit = layout.baseUnit;
  const accent = outro.accentHex?.trim() || accentHex;
  const secondary = outro.secondaryHex?.trim() || secondaryHex;
  const onAccentText = getReadableTextColor(accent);
  const handle = outro.handle?.trim() || DEFAULT_OFFICIAL_AI_CTA_HANDLE;
  const badge = outro.badge?.trim() || 'LANJUT PART BERIKUTNYA';
  const headline = outro.headline?.trim() || DEFAULT_OFFICIAL_AI_CTA_TAGLINE;
  const subtext = outro.subtext?.trim() || 'Klip pilihan terbaru setiap hari';
  const styleKind = outro.style ?? 'official-ai-card';
  const isSubscribePill = styleKind === 'subscribe-pill';
  const pulse = 1 + Math.sin(localFrame * 0.2) * 0.018;

  const handleSize = fitTextToWidth({
    text: handle,
    withinWidth: Math.max(180, layout.contentMaxWidth * 0.72),
    fontFamily,
    fontWeight: 900,
    minFontSize: Math.max(24, Math.round(baseUnit * 0.036)),
    maxFontSize: Math.max(46, Math.round(baseUnit * 0.066)),
    fallbackFontSize: Math.max(32, Math.round(baseUnit * 0.048)),
  });
  const headlineSize = fitTextToWidth({
    text: headline,
    withinWidth: Math.max(200, layout.contentMaxWidth * 0.84),
    fontFamily,
    fontWeight: 900,
    minFontSize: Math.max(24, Math.round(baseUnit * 0.034)),
    maxFontSize: Math.max(44, Math.round(baseUnit * 0.056)),
    fallbackFontSize: Math.max(30, Math.round(baseUnit * 0.044)),
  });

  const stageStyle: React.CSSProperties = {
    position: 'absolute',
    top: layout.safeTop,
    bottom: Math.round(layout.safeBottom * 0.65),
    left: layout.paddingLeft,
    right: layout.paddingRight,
    display: 'flex',
    flexDirection: 'column',
    alignItems: 'center',
    justifyContent: 'center',
    fontFamily,
  };

  const isLightTheme = Boolean(surfacePalette?.isLight);
  const isGlass = outro.surfaceStyle === 'liquid-glass';
  const outroBackdrop = surfacePalette?.backdropBg || '#070b14';
  const cardBg = surfacePalette?.cardBg || '#0e1424';
  const cardBorder = surfacePalette?.cardBorder || 'rgba(255, 255, 255, 0.14)';
  const textPrimary = surfacePalette?.textPrimary || '#f8fafc';
  const textSecondary = surfacePalette?.textSecondary || '#e2e8f0';
  const textMuted = surfacePalette?.textMuted || '#cbd5e1';

  return (
    <AbsoluteFill style={{ opacity: Math.min(1, cardEnter) * fadeOut }}>
      <DottedCanvasBackdrop bgHex={outroBackdrop} accentHex={accent} backdropStyle={backdropStyle}>
        <div style={stageStyle}>
          <div
            style={{
              width: '100%',
              maxWidth: Math.min(layout.contentMaxWidth, 860),
              ...(isGlass
                ? {
                    ...buildLiquidGlassStyle(Math.round(baseUnit * 0.032), isLightTheme),
                    borderTop: `6px solid ${accent}`,
                  }
                : {
                    backgroundColor: cardBg,
                    border: `1.5px solid ${cardBorder}`,
                    borderTop: `6px solid ${accent}`,
                    borderRadius: Math.round(baseUnit * 0.032),
                    boxShadow: '0 22px 54px rgba(0, 0, 0, 0.55)',
                  }),
              padding: `${Math.round(baseUnit * 0.044)}px ${Math.round(baseUnit * 0.04)}px`,
              display: 'flex',
              flexDirection: 'column',
              alignItems: 'center',
              textAlign: 'center',
              gap: Math.round(baseUnit * 0.022),
              transform: `translateY(${interpolate(cardEnter, [0, 1], [28, 0]).toFixed(1)}px) scale(${interpolate(cardEnter, [0, 1], [0.94, 1]).toFixed(3)})`,
            }}
          >
            {isGlass ? <LiquidGlassSheen localFrame={localFrame} durationInFrames={durationInFrames} /> : null}
            {/* Eyebrow pill */}
            <div
              style={{
                display: 'inline-flex',
                alignItems: 'center',
                gap: 8,
                padding: `${Math.round(baseUnit * 0.008)}px ${Math.round(baseUnit * 0.022)}px`,
                borderRadius: 9999,
                backgroundColor: isLightTheme ? 'rgba(15, 23, 42, 0.08)' : 'rgba(255, 255, 255, 0.08)',
                border: `1px solid ${cardBorder}`,
                color: textSecondary,
                fontSize: Math.max(14, Math.round(baseUnit * 0.02)),
                fontWeight: 800,
                letterSpacing: '0.1em',
                textTransform: 'uppercase',
              }}
            >
              <span
                style={{
                  width: 8,
                  height: 8,
                  borderRadius: 9999,
                  backgroundColor: accent,
                }}
              />
              {isSubscribePill ? 'PART 2 & KLIP LAINNYA' : badge}
            </div>

            {/* Bold readable headline */}
            <div
              style={{
                fontSize: headlineSize,
                fontWeight: 900,
                letterSpacing: '-0.025em',
                color: textPrimary,
                lineHeight: 1.12,
                opacity: Math.min(1, headlineEnter),
                transform: `translateY(${interpolate(headlineEnter, [0, 1], [16, 0]).toFixed(1)}px)`,
              }}
            >
              {headline}
            </div>

            {/* Handle badge with verified mark */}
            <div
              style={{
                display: 'inline-flex',
                alignItems: 'center',
                gap: Math.round(baseUnit * 0.012),
                padding: `${Math.round(baseUnit * 0.012)}px ${Math.round(baseUnit * 0.028)}px`,
                borderRadius: Math.round(baseUnit * 0.018),
                backgroundColor: outroBackdrop,
                border: `1.5px solid ${cardBorder}`,
                opacity: Math.min(1, headlineEnter),
              }}
            >
              <svg
                width={Math.max(20, Math.round(handleSize * 0.56))}
                height={Math.max(20, Math.round(handleSize * 0.56))}
                viewBox="0 0 24 24"
                fill="none"
                aria-hidden="true"
              >
                <circle cx="12" cy="12" r="10" fill={accent} />
                <path
                  d="M7.5 12.2L10.6 15.3L16.8 9"
                  stroke={onAccentText}
                  strokeWidth="2.6"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                />
              </svg>
              <span
                style={{
                  fontSize: handleSize,
                  fontWeight: 900,
                  letterSpacing: '-0.02em',
                  color: textPrimary,
                }}
              >
                {handle}
              </span>
            </div>

            {/* High-contrast action button (auto WCAG text color, fixes white-on-yellow) */}
            <div
              style={{
                display: 'inline-flex',
                alignItems: 'center',
                justifyContent: 'center',
                gap: Math.round(baseUnit * 0.012),
                padding: `${Math.round(baseUnit * 0.016)}px ${Math.round(baseUnit * 0.044)}px`,
                borderRadius: 9999,
                backgroundColor: accent,
                color: onAccentText,
                fontSize: Math.max(20, Math.round(baseUnit * 0.03)),
                fontWeight: 900,
                letterSpacing: '0.06em',
                textTransform: 'uppercase',
                boxShadow: '0 8px 20px rgba(0, 0, 0, 0.35)',
                opacity: Math.min(1, ctaEnter),
                transform: `scale(${(interpolate(ctaEnter, [0, 1], [0.88, 1]) * pulse).toFixed(3)})`,
              }}
            >
              <span>{isSubscribePill ? 'FOLLOW SEKARANG' : 'IKUTI SEKARANG'}</span>
              <svg
                width={Math.max(18, Math.round(baseUnit * 0.026))}
                height={Math.max(18, Math.round(baseUnit * 0.026))}
                viewBox="0 0 24 24"
                fill="none"
                aria-hidden="true"
              >
                <path
                  d="M5 12H19M13 6L19 12L13 18"
                  stroke={onAccentText}
                  strokeWidth="2.8"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                />
              </svg>
            </div>

            {/* Subtle divider & subtext */}
            <div
              style={{
                width: '42%',
                height: 2,
                backgroundColor: secondary,
                opacity: 0.4,
                borderRadius: 9999,
              }}
            />
            <div
              style={{
                fontSize: Math.max(17, Math.round(baseUnit * 0.024)),
                fontWeight: 600,
                color: textMuted,
                lineHeight: 1.35,
              }}
            >
              {subtext}
            </div>
          </div>
        </div>
      </DottedCanvasBackdrop>
    </AbsoluteFill>
  );
};
