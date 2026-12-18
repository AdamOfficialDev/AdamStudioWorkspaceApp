import React from 'react';
import {
  AbsoluteFill,
  Audio,
  Sequence,
  interpolate,
  staticFile,
  useCurrentFrame,
  useVideoConfig,
} from 'remotion';
import { useAudioData, visualizeAudio } from '@remotion/media-utils';
import { noise2D } from '@remotion/noise';
import { springTiming, TransitionSeries } from '@remotion/transitions';
import { slide } from '@remotion/transitions/slide';
import { wipe } from '@remotion/transitions/wipe';
import type { MainVideoProps } from './types';
import { CTA_SCENE_DURATION } from './types';
import { VOICEOVER_AUDIO_PATH, VOICEOVER_CAPTIONS } from './captions';
import { formatTimecode, getVideoLayoutMetrics } from './layout';
import { HookScene } from './scenes/HookScene';
import { ShowcaseScene } from './scenes/ShowcaseScene';
import { CtaScene } from './scenes/CtaScene';

const AMBIENT_PARTICLES = [
  { id: 'p1', x: 0.16, y: 0.22, size: 6, speed: 46, sec: false },
  { id: 'p2', x: 0.82, y: 0.26, size: 8, speed: 54, sec: true },
  { id: 'p3', x: 0.24, y: 0.72, size: 5, speed: 42, sec: true },
  { id: 'p4', x: 0.74, y: 0.68, size: 7, speed: 58, sec: false },
  { id: 'p5', x: 0.5, y: 0.16, size: 5, speed: 50, sec: false },
  { id: 'p6', x: 0.62, y: 0.82, size: 6, speed: 44, sec: true },
];

export const MainVideo: React.FC<MainVideoProps> = (props) => {
  const frame = useCurrentFrame();
  const { durationInFrames, fps, width, height } = useVideoConfig();
  const progress = Math.min(1, Math.max(0, frame / Math.max(1, durationInFrames - 1)));
  const glowShift = interpolate(frame, [0, durationInFrames], [0, 35]);

  const bgmSrc = (props.bgmPath ?? '').trim();
  const voPath = (props.voiceoverPath ?? VOICEOVER_AUDIO_PATH).trim();
  const hasVoiceover = voPath.length > 0;
  const rawBgmVol = props.muted ? 0 : Math.max(0, Math.min(1, props.bgmVolume ?? 0.42));
  const bgmVol = hasVoiceover ? rawBgmVol * 0.42 : rawBgmVol;
  const voVol = props.muted ? 0 : Math.max(0, Math.min(1, props.voiceoverVolume ?? 0.96));
  const sfxVol = props.muted ? 0 : Math.max(0, Math.min(1, props.sfxVolume ?? 0.55));

  const hasCaptionTrack = props.showCaptions !== false && VOICEOVER_CAPTIONS.length > 0;
  const layout = getVideoLayoutMetrics(width, height, props.layoutMode ?? 'standard', {
    hasCaptions: hasCaptionTrack,
    showHud: true,
  });
  const { baseUnit } = layout;

  const reactiveAudioPath = hasVoiceover ? voPath : bgmSrc || 'audio/bgm-pulse.wav';
  const audioData = useAudioData(staticFile(reactiveAudioPath));
  const rawSpectrum = audioData
    ? visualizeAudio({
        fps,
        frame,
        audioData,
        numberOfSamples: layout.waveformBarCount,
      })
    : null;

  const activeCueIdx = VOICEOVER_CAPTIONS.findIndex(
    (c) => frame >= c.startFrame && frame <= c.endFrame,
  );
  const captionGroupStart = activeCueIdx >= 0 ? Math.floor(activeCueIdx / 3) * 3 : -1;
  const captionWindow = captionGroupStart >= 0
    ? VOICEOVER_CAPTIONS.slice(captionGroupStart, captionGroupStart + 3)
    : [];

  const sheenX = interpolate(frame % 90, [0, 90], [-width * 0.6, width * 1.4]);
  const currentTimecode = formatTimecode(frame, fps);
  const totalTimecode = formatTimecode(durationInFrames, fps);
  const particleScale = baseUnit / 1080;

  return (
    <AbsoluteFill
      style={{
        backgroundColor: '#07080f',
        fontFamily: 'Inter, -apple-system, BlinkMacSystemFont, sans-serif',
        overflow: 'hidden',
        boxSizing: 'border-box',
      }}
    >
      {bgmSrc ? (
        <Sequence from={0} durationInFrames={durationInFrames}>
          <Audio
            src={staticFile(bgmSrc)}
            loop
            volume={(f) =>
              bgmVol *
              interpolate(
                f,
                [0, 8, Math.max(9, durationInFrames - 10), durationInFrames],
                [0, 1, 1, 0.05],
                { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
              )
            }
          />
        </Sequence>
      ) : null}
      {hasVoiceover ? (
        <Sequence from={0} durationInFrames={durationInFrames}>
          <Audio
            src={staticFile(voPath)}
            volume={(f) =>
              voVol *
              interpolate(
                f,
                [0, 4, Math.max(5, durationInFrames - 6), durationInFrames],
                [0, 1, 1, 0],
                { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
              )
            }
          />
        </Sequence>
      ) : null}
      <Sequence from={6} durationInFrames={16}>
        <Audio
          src={staticFile('audio/sfx-pop.wav')}
          volume={(f) =>
            sfxVol *
            0.8 *
            interpolate(f, [0, 2, 12, 16], [0, 1, 1, 0], {
              extrapolateLeft: 'clamp',
              extrapolateRight: 'clamp',
            })
          }
        />
      </Sequence>
      <Sequence from={55} durationInFrames={20}>
        <Audio
          src={staticFile('audio/sfx-whoosh.wav')}
          volume={(f) =>
            sfxVol *
            interpolate(f, [0, 2, 15, 20], [0, 1, 1, 0], {
              extrapolateLeft: 'clamp',
              extrapolateRight: 'clamp',
            })
          }
        />
      </Sequence>
      <Sequence from={120} durationInFrames={20}>
        <Audio
          src={staticFile('audio/sfx-whoosh.wav')}
          volume={(f) =>
            sfxVol *
            interpolate(f, [0, 2, 15, 20], [0, 1, 1, 0], {
              extrapolateLeft: 'clamp',
              extrapolateRight: 'clamp',
            })
          }
        />
      </Sequence>

      <AbsoluteFill
        style={{
          background: `radial-gradient(circle at 50% ${22 + glowShift * 0.25}%, ${props.accentHex}33 0%, #06070d 72%)`,
        }}
      />
      <AbsoluteFill
        style={{
          backgroundImage:
            'linear-gradient(rgba(148,163,184,0.06) 1px, transparent 1px), linear-gradient(90deg, rgba(148,163,184,0.06) 1px, transparent 1px)',
          backgroundSize: `${Math.round(baseUnit / 12)}px ${Math.round(baseUnit / 12)}px`,
        }}
      />

      <div
        style={{
          position: 'absolute',
          top: -height * 0.15,
          bottom: -height * 0.15,
          width: width * 0.28,
          transform: `translate3d(${sheenX}px, 0, 0) rotate(18deg)`,
          background: `linear-gradient(90deg, transparent, ${props.secondaryHex}18)`,
          pointerEvents: 'none',
        }}
      />

      <AbsoluteFill style={{ pointerEvents: 'none' }}>
        {AMBIENT_PARTICLES.map((pt, idx) => {
          const dx = noise2D(`${pt.id}-x`, frame / pt.speed, idx) * baseUnit * 0.035;
          const dy = noise2D(`${pt.id}-y`, idx, frame / pt.speed) * baseUnit * 0.035;
          const dotOpacity = 0.22 + (Math.sin(frame * 0.08 + idx) + 1) * 0.16;
          const dotSize = Math.max(4, Math.round(pt.size * particleScale));
          return (
            <div
              key={pt.id}
              style={{
                position: 'absolute',
                left: `${pt.x * 100}%`,
                top: `${pt.y * 100}%`,
                width: dotSize,
                height: dotSize,
                borderRadius: 999,
                backgroundColor: pt.sec ? props.secondaryHex : props.accentHex,
                opacity: dotOpacity,
                transform: `translate3d(${dx}px, ${dy}px, 0)`,
              }}
            />
          );
        })}
      </AbsoluteFill>

      <TransitionSeries>
        <TransitionSeries.Sequence durationInFrames={65}>
          <HookScene {...props} />
        </TransitionSeries.Sequence>
        <TransitionSeries.Transition
          presentation={wipe({ direction: 'from-left' })}
          timing={springTiming({ config: { damping: 200 }, durationInFrames: 10 })}
        />
        <TransitionSeries.Sequence durationInFrames={75}>
          <ShowcaseScene {...props} />
        </TransitionSeries.Sequence>
        <TransitionSeries.Transition
          presentation={slide({ direction: 'from-right' })}
          timing={springTiming({ config: { damping: 200 }, durationInFrames: 10 })}
        />
        <TransitionSeries.Sequence durationInFrames={CTA_SCENE_DURATION}>
          <CtaScene {...props} />
        </TransitionSeries.Sequence>
      </TransitionSeries>

      {hasCaptionTrack && captionWindow.length > 0 && (
        <div
          style={{
            position: 'absolute',
            left: 0,
            right: 0,
            bottom: layout.captionBottom,
            paddingLeft: layout.paddingLeft,
            paddingRight: layout.paddingRight,
            boxSizing: 'border-box',
            pointerEvents: 'none',
          }}
        >
          <div
            style={{
              width: '100%',
              maxWidth: layout.contentMaxWidth,
              margin: '0 auto',
              display: 'flex',
              justifyContent: 'center',
            }}
          >
            <div
              style={{
                display: 'inline-flex',
                flexWrap: 'wrap',
                justifyContent: 'center',
                alignItems: 'center',
                gap: layout.captionGap,
                padding: `${layout.captionPaddingY}px ${layout.captionPaddingX}px`,
                borderRadius: layout.captionRadius,
                backgroundColor: 'rgba(7, 8, 15, 0.88)',
                border: `1.5px solid ${props.accentHex}77`,
              }}
            >
              {captionWindow.map((cue, idx) => {
                const globalIdx = captionGroupStart + idx;
                const isActive = globalIdx === activeCueIdx;
                return (
                  <span
                    key={`${cue.startFrame}-${idx}`}
                    style={{
                      fontSize: layout.captionFontSize,
                      fontWeight: 800,
                      letterSpacing: '-0.02em',
                      lineHeight: 1.15,
                      color: isActive ? '#ffffff' : '#94a3b8',
                      transform: isActive ? 'scale(1.06)' : 'scale(1)',
                    }}
                  >
                    {cue.text}
                  </span>
                );
              })}
            </div>
          </div>
        </div>
      )}

      <div
        style={{
          position: 'absolute',
          left: 0,
          right: 0,
          bottom: layout.hudBottom,
          paddingLeft: layout.paddingLeft,
          paddingRight: layout.paddingRight,
          boxSizing: 'border-box',
          pointerEvents: 'none',
        }}
      >
        <div
          style={{
            width: '100%',
            maxWidth: layout.contentMaxWidth,
            height: layout.hudHeight,
            margin: '0 auto',
            padding: `${layout.hudPaddingY}px ${layout.hudPaddingX}px`,
            borderRadius: layout.hudRadius,
            backgroundColor: 'rgba(10, 12, 22, 0.88)',
            border: '1.5px solid rgba(148, 163, 184, 0.22)',
            display: 'flex',
            alignItems: 'center',
            gap: layout.hudGap,
            boxSizing: 'border-box',
          }}
        >
          {props.showWaveform !== false && (
            <div
              style={{
                display: 'flex',
                alignItems: 'center',
                gap: layout.waveformBarGap,
                height: layout.waveformMaxHeight,
                flexShrink: 0,
                opacity: props.muted ? 0.28 : 0.94,
              }}
            >
              {Array.from({ length: layout.waveformBarCount }).map((_, idx) => {
                const sample = rawSpectrum
                  ? Math.min(1, Math.pow(Math.max(0, rawSpectrum[idx] ?? 0) * 6.5, 0.65))
                  : Math.abs(Math.sin((frame / Math.max(1, fps)) * Math.PI * 3 + idx * 0.5)) * 0.55;
                const barHeight = Math.round(
                  layout.waveformMinHeight +
                    sample * (layout.waveformMaxHeight - layout.waveformMinHeight),
                );
                return (
                  <div
                    key={idx}
                    style={{
                      width: layout.waveformBarWidth,
                      height: barHeight,
                      borderRadius: 999,
                      backgroundColor: idx % 2 === 0 ? props.accentHex : props.secondaryHex,
                    }}
                  />
                );
              })}
            </div>
          )}

          <div
            style={{
              flex: 1,
              minWidth: 0,
              height: layout.progressHeight,
              borderRadius: 999,
              backgroundColor: 'rgba(255, 255, 255, 0.14)',
              overflow: 'hidden',
              position: 'relative',
            }}
          >
            <div
              style={{
                position: 'absolute',
                inset: 0,
                borderRadius: 999,
                background: `linear-gradient(90deg, ${props.accentHex}, ${props.secondaryHex})`,
                transform: `scaleX(${progress})`,
                transformOrigin: 'left center',
              }}
            />
          </div>

          <div
            style={{
              flexShrink: 0,
              fontFamily: 'ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace',
              fontSize: layout.timeFontSize,
              fontWeight: 700,
              fontVariantNumeric: 'tabular-nums',
              letterSpacing: '-0.01em',
              lineHeight: 1,
              whiteSpace: 'nowrap',
              color: '#94a3b8',
            }}
          >
            <span style={{ color: '#f8fafc' }}>{currentTimecode}</span>
            <span> / {totalTimecode}</span>
          </div>
        </div>
      </div>
    </AbsoluteFill>
  );
};
