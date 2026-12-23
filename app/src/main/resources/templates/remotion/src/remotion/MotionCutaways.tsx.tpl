import React from 'react';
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
} from './edl';
import type { VideoLayoutMetrics } from './layout';
import {
  DEFAULT_OFFICIAL_AI_CTA_HANDLE,
  DEFAULT_OFFICIAL_AI_CTA_TAGLINE,
} from './types';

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
}> = ({ bgHex, accentHex, backdropStyle = 'dotted-grid', children }) => (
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
          border: '1px solid rgba(255,255,255,0.14)',
          pointerEvents: 'none',
        }}
      />
    ) : (
      <div
        style={{
          position: 'absolute',
          inset: 0,
          backgroundImage: 'radial-gradient(rgba(255,255,255,0.12) 1.5px, transparent 1.5px)',
          backgroundSize: '34px 34px',
          pointerEvents: 'none',
        }}
      />
    )}
    {children}
  </AbsoluteFill>
);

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
                <path d={connectorPath} stroke="rgba(255,255,255,0.16)" strokeWidth="2.5" fill="none" />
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
            transform: `scale(${statScale.toFixed(3)})`,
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
  const outlineShadow = '0 3px 0 #000000, 3px 0 0 #000000, -3px 0 0 #000000, 0 -3px 0 #000000';

  const justify =
    title.position === 'top'
      ? 'flex-start'
      : title.position === 'bottom'
        ? 'flex-end'
        : 'center';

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
            display: 'flex',
            flexDirection: 'column',
            alignItems: 'center',
            textAlign: 'center',
            transform: `translateY(${riseY.toFixed(1)}px) scale(${(slowDriftScale * userScale).toFixed(3)})`,
          }}
        >
          {title.eyebrow ? (
            <span
              style={{
                fontSize: Math.max(20, Math.round(baseUnit * 0.03)),
                fontWeight: 900,
                letterSpacing: '0.26em',
                textTransform: 'uppercase',
                color: 'rgba(248, 250, 252, 0.92)',
                marginBottom: Math.round(baseUnit * 0.012),
                textShadow: '0 4px 16px rgba(0, 0, 0, 0.65)',
              }}
            >
              {title.eyebrow}
            </span>
          ) : null}
          <span
            style={{
              fontSize: primaryFontSize,
              fontWeight: 900,
              textTransform: 'uppercase',
              lineHeight: 0.88,
              letterSpacing: '-0.05em',
              color: isLight ? accent : '#f8fafc',
              textShadow: '0 10px 30px rgba(0, 0, 0, 0.65), 0 2px 0 rgba(0, 0, 0, 0.55)',
            }}
          >
            {title.primaryText}
          </span>
          {title.secondaryText ? (
            <span
              style={{
                marginTop: Math.round(baseUnit * 0.01),
                fontSize: Math.max(28, Math.round(baseUnit * 0.05)),
                fontWeight: 900,
                letterSpacing: '0.08em',
                textTransform: 'uppercase',
                color: secondaryHex,
                textShadow: '0 6px 20px rgba(0, 0, 0, 0.72)',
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
                fontSize: Math.max(24, Math.round(baseUnit * 0.042)),
                fontWeight: 900,
                letterSpacing: '0.05em',
                textTransform: 'uppercase',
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
              fontSize: Math.max(26, Math.round(baseUnit * 0.042 * userScale)),
              fontWeight: 900,
              textTransform: 'uppercase',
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
          textShadow: outlineShadow,
          textAlign: 'center',
          lineHeight: 1.02,
          transform: `scale(${(interpolate(enter, [0, 1], [1.45, 1]) * userScale).toFixed(3)}) rotate(-2deg)`,
        }}
      >
        {title.primaryText}
      </div>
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
