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
  const baseUnit = Math.min(width, height);

  const reactiveAudioPath = hasVoiceover ? voPath : bgmSrc || 'audio/bgm-pulse.wav';
  const audioData = useAudioData(staticFile(reactiveAudioPath));
  const rawSpectrum = audioData
    ? visualizeAudio({
        fps,
        frame,
        audioData,
        numberOfSamples: 16,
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

  return (
    <AbsoluteFill
      style={{
        backgroundColor: '#07080f',
        fontFamily: 'Inter, -apple-system, BlinkMacSystemFont, sans-serif',
        overflow: 'hidden',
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
          return (
            <div
              key={pt.id}
              style={{
                position: 'absolute',
                left: `${pt.x * 100}%`,
                top: `${pt.y * 100}%`,
                width: pt.size,
                height: pt.size,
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

      {props.showCaptions !== false && captionWindow.length > 0 && (
        <div
          style={{
            position: 'absolute',
            left: baseUnit * 0.08,
            right: height >= width ? baseUnit * 0.14 : baseUnit * 0.08,
            bottom: Math.round(baseUnit * 0.095),
            display: 'flex',
            justifyContent: 'center',
            pointerEvents: 'none',
          }}
        >
          <div
            style={{
              display: 'inline-flex',
              flexWrap: 'wrap',
              justifyContent: 'center',
              gap: Math.round(baseUnit * 0.014),
              padding: `${Math.round(baseUnit * 0.014)}px ${Math.round(baseUnit * 0.028)}px`,
              borderRadius: Math.round(baseUnit * 0.022),
              backgroundColor: 'rgba(7, 8, 15, 0.84)',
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
                    fontSize: Math.round(baseUnit * 0.04),
                    fontWeight: 800,
                    letterSpacing: '-0.02em',
                    color: isActive ? '#ffffff' : '#94a3b8',
                    transform: isActive ? 'scale(1.08)' : 'scale(1)',
                  }}
                >
                  {cue.text}
                </span>
              );
            })}
          </div>
        </div>
      )}

      {props.showWaveform !== false && (
        <div
          style={{
            position: 'absolute',
            left: 28,
            bottom: 34,
            display: 'flex',
            alignItems: 'flex-end',
            gap: 4,
            height: 26,
            opacity: props.muted ? 0.25 : 0.9,
          }}
        >
          {Array.from({ length: 16 }).map((_, idx) => {
            const sample = rawSpectrum
              ? Math.min(1, Math.pow(Math.max(0, rawSpectrum[idx] ?? 0) * 6.5, 0.65))
              : Math.abs(Math.sin((frame / Math.max(1, fps)) * Math.PI * 3 + idx * 0.5)) * 0.55;
            const hPx = Math.round(5 + sample * 21);
            return (
              <div
                key={idx}
                style={{
                  width: 4,
                  height: hPx,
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
          position: 'absolute',
          left: 28,
          right: 28,
          bottom: 20,
          height: 5,
          borderRadius: 999,
          backgroundColor: 'rgba(255,255,255,0.14)',
          overflow: 'hidden',
        }}
      >
        <div
          style={{
            width: `${progress * 100}%`,
            height: '100%',
            backgroundColor: props.accentHex,
          }}
        />
      </div>
    </AbsoluteFill>
  );
};
