import React from 'react';
import { AbsoluteFill, Audio, Sequence, interpolate, spring, staticFile, useCurrentFrame, useVideoConfig } from 'remotion';
import { TransitionSeries, springTiming } from '@remotion/transitions';
import { fade } from '@remotion/transitions/fade';
import { slide } from '@remotion/transitions/slide';
import { wipe } from '@remotion/transitions/wipe';
import { DEFAULT_VIDEO_FONT_FAMILY, getReadableTextColor } from '../director';
import { WashingMachineExplainerDemo } from '../explainer/EngineeringPrimitives';

export type StoryboardSceneKind =
  | 'intro'
  | 'problem'
  | 'cutaway'
  | 'compare'
  | 'zoom-detail'
  | 'diagram'
  | 'recap'
  | 'cta'
  | 'custom';

export interface StoryboardSceneSpec {
  id: string;
  kind: StoryboardSceneKind;
  durationSec: number;
  eyebrow?: string;
  title: string;
  subtitle?: string;
  bullets?: readonly string[];
  leftLabel?: string;
  leftText?: string;
  rightLabel?: string;
  rightText?: string;
  accentHex?: string;
  backgroundHex?: string;
  transition?: 'fade' | 'slide' | 'wipe';
  sfxPath?: string;
  customKey?: string;
  /** Optional built-in cutaway demo preset (only rendered when explicitly requested). */
  cutawayPreset?: 'washing-machine';
}

export interface StoryboardEngineProps {
  scenes: readonly StoryboardSceneSpec[];
  defaultAccentHex?: string;
  defaultBackgroundHex?: string;
  sfxVolume?: number;
  muted?: boolean;
  customScenes?: Record<string, React.ComponentType<{ scene: StoryboardSceneSpec; durationInFrames: number }>>;
}

const StoryboardDefaultCard: React.FC<{
  scene: StoryboardSceneSpec;
  accentHex: string;
  backgroundHex: string;
}> = ({ scene, accentHex, backgroundHex }) => {
  const frame = useCurrentFrame();
  const { fps } = useVideoConfig();
  const enter = spring({ frame, fps, config: { damping: 14, stiffness: 120 } });
  const textColor = getReadableTextColor(backgroundHex, '#0f172a', '#f8fafc');
  const cardBg = textColor === '#f8fafc' ? 'rgba(255,255,255,0.06)' : 'rgba(15,23,42,0.06)';
  const yShift = interpolate(enter, [0, 1], [34, 0], { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' });

  if (scene.kind === 'cutaway' && scene.cutawayPreset === 'washing-machine') {
    return (
      <AbsoluteFill>
        <WashingMachineExplainerDemo
          accentHex={accentHex}
          backgroundHex={backgroundHex}
          title={scene.title}
          subtitle={scene.subtitle ?? scene.eyebrow}
        />
      </AbsoluteFill>
    );
  }

  if (scene.kind === 'cutaway') {
    const items = (scene.bullets && scene.bullets.length > 0 ? scene.bullets : ['Komponen Inti', 'Aliran Energi', 'Output Sistem']).slice(0, 4);
    return (
      <AbsoluteFill
        style={{
          backgroundColor: backgroundHex,
          fontFamily: DEFAULT_VIDEO_FONT_FAMILY,
          padding: '84px 72px',
          boxSizing: 'border-box',
          justifyContent: 'center',
          gap: 28,
        }}
      >
        <div
          style={{
            opacity: Math.min(1, enter),
            transform: `translateY(${yShift.toFixed(1)}px)`,
            display: 'flex',
            flexDirection: 'column',
            gap: 18,
          }}
        >
          {scene.eyebrow ? (
            <span
              style={{
                display: 'inline-block',
                alignSelf: 'flex-start',
                padding: '8px 18px',
                borderRadius: 999,
                backgroundColor: accentHex,
                color: getReadableTextColor(accentHex, '#05070d', '#ffffff'),
                fontSize: 22,
                fontWeight: 900,
                letterSpacing: '0.08em',
              }}
            >
              {scene.eyebrow}
            </span>
          ) : null}
          <div style={{ color: textColor, fontSize: 56, fontWeight: 900, lineHeight: 1.08 }}>
            {scene.title}
          </div>
          {scene.subtitle ? (
            <div style={{ color: textColor, opacity: 0.78, fontSize: 30, lineHeight: 1.35 }}>
              {scene.subtitle}
            </div>
          ) : null}
          <div
            style={{
              marginTop: 12,
              padding: 32,
              borderRadius: 24,
              backgroundColor: cardBg,
              border: `2px solid ${accentHex}`,
              display: 'grid',
              gridTemplateColumns: items.length > 2 ? '1fr 1fr' : '1fr',
              gap: 18,
            }}
          >
            {items.map((label, idx) => (
              <div
                key={idx}
                style={{
                  padding: '20px 22px',
                  borderRadius: 16,
                  border: `1.5px solid ${accentHex}`,
                  display: 'flex',
                  alignItems: 'center',
                  gap: 14,
                  color: textColor,
                  fontSize: 26,
                  fontWeight: 700,
                }}
              >
                <span
                  style={{
                    width: 38,
                    height: 38,
                    borderRadius: 999,
                    backgroundColor: accentHex,
                    color: getReadableTextColor(accentHex, '#05070d', '#ffffff'),
                    display: 'inline-flex',
                    alignItems: 'center',
                    justifyContent: 'center',
                    fontSize: 20,
                    fontWeight: 900,
                    flexShrink: 0,
                  }}
                >
                  {idx + 1}
                </span>
                <span>{label}</span>
              </div>
            ))}
          </div>
        </div>
      </AbsoluteFill>
    );
  }

  return (
    <AbsoluteFill
      style={{
        backgroundColor: backgroundHex,
        fontFamily: DEFAULT_VIDEO_FONT_FAMILY,
        padding: '84px 72px',
        boxSizing: 'border-box',
        justifyContent: 'center',
        gap: 28,
      }}
    >
      <div
        style={{
          opacity: Math.min(1, enter),
          transform: `translateY(${yShift.toFixed(1)}px)`,
          display: 'flex',
          flexDirection: 'column',
          gap: 16,
        }}
      >
        {scene.eyebrow ? (
          <span
            style={{
              display: 'inline-block',
              alignSelf: 'flex-start',
              padding: '8px 18px',
              borderRadius: 999,
              backgroundColor: accentHex,
              color: getReadableTextColor(accentHex, '#05070d', '#ffffff'),
              fontSize: 22,
              fontWeight: 900,
              letterSpacing: '0.08em',
              textTransform: 'uppercase',
            }}
          >
            {scene.eyebrow}
          </span>
        ) : null}
        <div
          style={{
            color: textColor,
            fontSize: scene.kind === 'intro' || scene.kind === 'cta' ? 76 : 62,
            fontWeight: 900,
            lineHeight: 1.08,
            letterSpacing: '-0.02em',
          }}
        >
          {scene.title}
        </div>
        {scene.subtitle ? (
          <div style={{ color: textColor, opacity: 0.78, fontSize: 32, fontWeight: 600, lineHeight: 1.35 }}>
            {scene.subtitle}
          </div>
        ) : null}
      </div>

      {scene.kind === 'compare' && (scene.leftText || scene.rightText) ? (
        <div style={{ display: 'flex', gap: 24, marginTop: 12 }}>
          <div style={{ flex: 1, padding: 32, borderRadius: 24, backgroundColor: cardBg, border: `2px solid ${accentHex}55` }}>
            <div style={{ color: accentHex, fontSize: 22, fontWeight: 900, marginBottom: 10 }}>
              {scene.leftLabel ?? 'SEBELUM'}
            </div>
            <div style={{ color: textColor, fontSize: 30, fontWeight: 700, lineHeight: 1.3 }}>
              {scene.leftText}
            </div>
          </div>
          <div style={{ flex: 1, padding: 32, borderRadius: 24, backgroundColor: cardBg, border: `3px solid ${accentHex}` }}>
            <div style={{ color: accentHex, fontSize: 22, fontWeight: 900, marginBottom: 10 }}>
              {scene.rightLabel ?? 'SESUDAH'}
            </div>
            <div style={{ color: textColor, fontSize: 30, fontWeight: 700, lineHeight: 1.3 }}>
              {scene.rightText}
            </div>
          </div>
        </div>
      ) : null}

      {Array.isArray(scene.bullets) && scene.bullets.length > 0 ? (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 16, marginTop: 8 }}>
          {scene.bullets.slice(0, 5).map((item, idx) => {
            const bEnter = spring({
              frame: Math.max(0, frame - (idx + 1) * 6),
              fps,
              config: { damping: 15, stiffness: 140 },
            });
            return (
              <div
                key={idx}
                style={{
                  opacity: Math.min(1, bEnter),
                  transform: `translateX(${((1 - Math.min(1, bEnter)) * 28).toFixed(1)}px)`,
                  display: 'flex',
                  alignItems: 'center',
                  gap: 18,
                  padding: '20px 26px',
                  borderRadius: 18,
                  backgroundColor: cardBg,
                  borderLeft: `6px solid ${accentHex}`,
                }}
              >
                <span style={{ color: accentHex, fontSize: 28, fontWeight: 900 }}>
                  {String(idx + 1).padStart(2, '0')}
                </span>
                <span style={{ color: textColor, fontSize: 30, fontWeight: 700, lineHeight: 1.25 }}>
                  {item}
                </span>
              </div>
            );
          })}
        </div>
      ) : null}
    </AbsoluteFill>
  );
};

/**
 * Dynamic N-scene storyboard engine replacing the rigid 3-scene limit for pure-Remotion explainers.
 */
export const StoryboardEngine: React.FC<StoryboardEngineProps> = ({
  scenes,
  defaultAccentHex = '#38bdf8',
  defaultBackgroundHex = '#0b1120',
  sfxVolume = 0.55,
  muted = false,
  customScenes,
}) => {
  const { fps } = useVideoConfig();
  const safeFps = Math.max(1, fps || 30);
  const transitionFrames = Math.max(8, Math.round(safeFps * 0.35));

  if (!Array.isArray(scenes) || scenes.length === 0) {
    return null;
  }

  return (
    <AbsoluteFill>
      <TransitionSeries>
        {scenes.map((scene, idx) => {
          const durF = Math.max(24, Math.round(Math.max(0.8, scene.durationSec) * safeFps));
          const accent = scene.accentHex?.trim() || defaultAccentHex;
          const bg = scene.backgroundHex?.trim() || defaultBackgroundHex;
          const CustomComp = scene.customKey && customScenes ? customScenes[scene.customKey] : undefined;
          const trKind = scene.transition ?? (idx % 2 === 0 ? 'wipe' : 'slide');
          const transitionNode =
            idx < scenes.length - 1 ? (
              <TransitionSeries.Transition
                key={`${scene.id}-tr`}
                presentation={
                  trKind === 'fade'
                    ? fade()
                    : trKind === 'wipe'
                      ? wipe({ direction: 'from-left' })
                      : slide({ direction: 'from-right' })
                }
                timing={springTiming({
                  config: { damping: 200 },
                  durationInFrames: Math.min(transitionFrames, Math.floor(durF * 0.35)),
                })}
              />
            ) : null;

          return (
            <React.Fragment key={scene.id || `sb-${idx}`}>
              <TransitionSeries.Sequence durationInFrames={durF}>
                {CustomComp ? (
                  <CustomComp scene={scene} durationInFrames={durF} />
                ) : (
                  <StoryboardDefaultCard scene={scene} accentHex={accent} backgroundHex={bg} />
                )}
                {!muted && sfxVolume > 0.01 && scene.sfxPath?.trim() ? (() => {
                  const sfxDurF = Math.max(4, Math.min(durF, Math.round(safeFps * 1.4)));
                  const baseSfxVol = Math.max(0, Math.min(1, sfxVolume * 0.85));
                  return (
                    <Sequence from={0} durationInFrames={sfxDurF}>
                      <Audio
                        src={staticFile(scene.sfxPath.trim())}
                        volume={(f) => {
                          const fadeIn = interpolate(f, [0, 2], [0, 1], { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' });
                          const fadeOut = interpolate(
                            f,
                            [Math.max(2, sfxDurF - 4), Math.max(3, sfxDurF)],
                            [1, 0],
                            { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
                          );
                          return baseSfxVol * fadeIn * fadeOut;
                        }}
                      />
                    </Sequence>
                  );
                })() : null}
              </TransitionSeries.Sequence>
              {transitionNode}
            </React.Fragment>
          );
        })}
      </TransitionSeries>
    </AbsoluteFill>
  );
};
