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
import { fade } from '@remotion/transitions/fade';
import { slide } from '@remotion/transitions/slide';
import { wipe } from '@remotion/transitions/wipe';
import type { MainVideoProps } from './types';
import { CTA_SCENE_DURATION } from './types';
import { VOICEOVER_AUDIO_PATH, VOICEOVER_CAPTIONS, VOICEOVER_DURATION_FRAMES } from './captions';
import { formatTimecode, getVideoLayoutMetrics } from './layout';
import {
  DEFAULT_VIDEO_FONT_FAMILY,
  buildCaptionPages,
  getActiveCaptionPage,
  getDirectorProfile,
  getReadableTextColor,
  resolveAdaptiveMotionTimeline,
  resolveEffectiveDirectorProfile,
  resolveSurfacePalette,
} from './director';
import { HookScene } from './scenes/HookScene';
import { ShowcaseScene } from './scenes/ShowcaseScene';
import { CtaScene } from './scenes/CtaScene';
import { StoryboardEngine } from './scenes/StoryboardEngine';
import { ClipCompositor } from './ClipCompositor';
import {
  DEFAULT_EDL,
  getActiveEdlClip,
  getEdlSegmentTimeline,
  resolveActiveBgmSegments,
  resolveAmbienceGainAtFrame,
  resolveDynamicBgmVolumeAtFrame,
  resolveEdlCaptionTimeMs,
  type EdlClipSpec,
} from './edl';
import type { CustomCutawayProps } from './MotionCutaways';

/**
 * Adaptive Free Will custom cutaway registry — drop bespoke React/Remotion scenes in
 * `src/remotion/cutaways/*.tsx` and register them here so `kind: 'custom'`
 * cutaways in DEFAULT_EDL render seamlessly over continuous speaker audio.
 */
export const CUSTOM_CUTAWAYS: Record<string, React.ComponentType<CustomCutawayProps>> = {};

const AMBIENT_PARTICLES = [
  { id: 'p1', x: 0.16, y: 0.22, size: 6, speed: 46, sec: false },
  { id: 'p2', x: 0.82, y: 0.26, size: 8, speed: 54, sec: true },
  { id: 'p3', x: 0.24, y: 0.72, size: 5, speed: 42, sec: true },
  { id: 'p4', x: 0.74, y: 0.68, size: 7, speed: 58, sec: false },
  { id: 'p5', x: 0.5, y: 0.16, size: 5, speed: 50, sec: false },
  { id: 'p6', x: 0.62, y: 0.82, size: 6, speed: 44, sec: true },
];

const MotionMainVideo: React.FC<MainVideoProps> = (props) => {
  const frame = useCurrentFrame();
  const { durationInFrames, fps, width, height } = useVideoConfig();
  const progress = Math.min(1, Math.max(0, frame / Math.max(1, durationInFrames - 1)));

  const profile = props.directorOverride
    ? resolveEffectiveDirectorProfile(props.genreProfile, props.directorOverride)
    : getDirectorProfile(props.genreProfile);
  const surfacePalette = resolveSurfacePalette(
    props.surfaceTheme ?? profile.defaultSurfaceTheme,
    props.genreProfile,
  );
  const adaptiveTimeline = React.useMemo(
    () =>
      resolveAdaptiveMotionTimeline({
        totalFrames: durationInFrames,
        fps,
        voiceoverFrames: VOICEOVER_DURATION_FRAMES,
        genre: props.genreProfile,
        override: props.directorOverride,
        ctaFallbackFrames: CTA_SCENE_DURATION,
        captions: VOICEOVER_CAPTIONS,
      }),
    [durationInFrames, fps, props.genreProfile, props.directorOverride],
  );
  const bgmSrc = (props.bgmPath ?? '').trim() || profile.recommendedBgmPath;
  const voPath = (props.voiceoverPath ?? VOICEOVER_AUDIO_PATH).trim();
  const hasVoiceover = voPath.length > 0;
  const rawBgmVol = props.muted ? 0 : Math.max(0, Math.min(1, props.bgmVolume ?? 0.42));
  const bgmVol = hasVoiceover ? rawBgmVol * 0.42 : rawBgmVol;
  const voVol = props.muted ? 0 : Math.max(0, Math.min(1, props.voiceoverVolume ?? 0.96));
  const sfxVol = props.muted
    ? 0
    : Math.max(0, Math.min(1, (props.sfxVolume ?? 0.55) * profile.sfxVolumeScale));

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

  const captionPages = React.useMemo(
    () => buildCaptionPages(VOICEOVER_CAPTIONS, profile.id, props.directorOverride),
    [profile.id, props.directorOverride],
  );
  const activeCaptionPage = hasCaptionTrack
    ? getActiveCaptionPage(captionPages, frame, fps)
    : null;
  const currentMs = (frame / Math.max(1, fps)) * 1000;
  const buildStrokeShadow = (hex: string) =>
    `3px 0 0 ${hex}, -3px 0 0 ${hex}, 0 3px 0 ${hex}, 0 -3px 0 ${hex}, 2px 2px 0 ${hex}, -2px 2px 0 ${hex}, 2px -2px 0 ${hex}, -2px -2px 0 ${hex}`;

  const currentTimecode = formatTimecode(frame, fps);
  const totalTimecode = formatTimecode(durationInFrames, fps);
  const particleScale = baseUnit / 1080;

  return (
    <AbsoluteFill
      style={{
        backgroundColor: surfacePalette.backdropBg,
        fontFamily: DEFAULT_VIDEO_FONT_FAMILY,
        overflow: 'hidden',
        boxSizing: 'border-box',
      }}
    >
      {(() => {
        const bgmSegments = resolveActiveBgmSegments(props.bgmSegments, fps, durationInFrames);
        if (bgmSegments.length > 0) {
          return bgmSegments.map((seg) => (
            <Sequence key={seg.id} from={seg.fromFrame} durationInFrames={seg.durationInFrames}>
              <Audio
                src={staticFile(seg.src)}
                loop={seg.loop}
                volume={(f) => {
                  const globalF = seg.fromFrame + f;
                  const dynVol =
                    hasVoiceover && VOICEOVER_CAPTIONS.length > 0
                      ? resolveDynamicBgmVolumeAtFrame({
                          frame: globalF,
                          fps,
                          baseVolume: rawBgmVol * seg.volumeScale,
                          duckFactor: profile.bgmDuckFactor,
                          captions: VOICEOVER_CAPTIONS,
                          bgmDrops: props.bgmDrops,
                          volumeKeyframes: props.bgmVolumeKeyframes,
                        })
                      : resolveDynamicBgmVolumeAtFrame({
                          frame: globalF,
                          fps,
                          baseVolume: bgmVol * seg.volumeScale,
                          duckFactor: 1,
                          captions: [],
                          enabled: false,
                          bgmDrops: props.bgmDrops,
                          volumeKeyframes: props.bgmVolumeKeyframes,
                        });
                  const segFadeIn = interpolate(f, [0, seg.fadeInFrames], [0, 1], {
                    extrapolateLeft: 'clamp',
                    extrapolateRight: 'clamp',
                  });
                  const segFadeOut = interpolate(
                    f,
                    [Math.max(1, seg.durationInFrames - seg.fadeOutFrames), seg.durationInFrames],
                    [1, 0],
                    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
                  );
                  return dynVol * segFadeIn * segFadeOut;
                }}
              />
            </Sequence>
          ));
        }
        if (!bgmSrc) return null;
        return (
          <Sequence from={0} durationInFrames={durationInFrames}>
            <Audio
              src={staticFile(bgmSrc)}
              loop
              volume={(f) => {
                const dynVol =
                  hasVoiceover && VOICEOVER_CAPTIONS.length > 0
                    ? resolveDynamicBgmVolumeAtFrame({
                        frame: f,
                        fps,
                        baseVolume: rawBgmVol,
                        duckFactor: profile.bgmDuckFactor,
                        captions: VOICEOVER_CAPTIONS,
                        bgmDrops: props.bgmDrops,
                        volumeKeyframes: props.bgmVolumeKeyframes,
                      })
                    : resolveDynamicBgmVolumeAtFrame({
                        frame: f,
                        fps,
                        baseVolume: bgmVol,
                        duckFactor: 1,
                        captions: [],
                        enabled: false,
                        bgmDrops: props.bgmDrops,
                        volumeKeyframes: props.bgmVolumeKeyframes,
                      });
                return (
                  dynVol *
                  interpolate(
                    f,
                    [0, 8, Math.max(9, durationInFrames - 10), durationInFrames],
                    [0, 1, 1, 0.05],
                    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
                  )
                );
              }}
            />
          </Sequence>
        );
      })()}
      {!props.muted && props.ambienceTrack?.src?.trim() ? (
        <Sequence from={0} durationInFrames={durationInFrames}>
          <Audio
            src={staticFile(props.ambienceTrack.src.trim())}
            loop={props.ambienceTrack.loop !== false}
            volume={(f) =>
              resolveAmbienceGainAtFrame({
                frame: f,
                durationInFrames,
                fps,
                track: props.ambienceTrack,
                muted: props.muted,
                masterScale: 1,
                isSpeechActive: hasVoiceover && Boolean(activeCaptionPage),
              })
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
      {adaptiveTimeline.sfxCues.map((cue) => (
        <Sequence
          key={cue.id}
          from={Math.max(0, Math.min(Math.max(0, durationInFrames - 4), cue.fromFrame))}
          durationInFrames={Math.max(6, cue.durationFrames)}
        >
          <Audio
            src={staticFile(cue.src)}
            volume={(f) =>
              sfxVol *
              cue.volumeScale *
              interpolate(
                f,
                [0, 2, Math.max(3, cue.durationFrames - 4), Math.max(4, cue.durationFrames)],
                [0, 1, 1, 0],
                { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
              )
            }
          />
        </Sequence>
      ))}

      <AbsoluteFill
        style={{
          backgroundImage: surfacePalette.isLight
            ? 'linear-gradient(rgba(17,17,17,0.06) 1px, transparent 1px), linear-gradient(90deg, rgba(17,17,17,0.06) 1px, transparent 1px)'
            : 'linear-gradient(rgba(255,255,255,0.05) 1px, transparent 1px), linear-gradient(90deg, rgba(255,255,255,0.05) 1px, transparent 1px)',
          backgroundSize: `${Math.round(baseUnit / 12)}px ${Math.round(baseUnit / 12)}px`,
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

      {Array.isArray(props.storyboard) && props.storyboard.length > 0 ? (
        <StoryboardEngine
          scenes={props.storyboard}
          defaultAccentHex={props.accentHex}
          defaultBackgroundHex={surfacePalette.backdropBg}
          sfxVolume={sfxVol}
          muted={Boolean(props.muted)}
        />
      ) : (
        <TransitionSeries>
          <TransitionSeries.Sequence durationInFrames={adaptiveTimeline.hookFrames}>
            <HookScene {...props} surfaceTheme={surfacePalette.mode} />
          </TransitionSeries.Sequence>
          <TransitionSeries.Transition
            presentation={
              adaptiveTimeline.hookTransition === 'fade'
                ? fade()
                : adaptiveTimeline.hookTransition === 'slide'
                  ? slide({ direction: 'from-bottom' })
                  : wipe({ direction: 'from-left' })
            }
            timing={springTiming({
              config: { damping: profile.springConfig.damping * 10 },
              durationInFrames: adaptiveTimeline.transitionFrames,
            })}
          />
          <TransitionSeries.Sequence durationInFrames={adaptiveTimeline.showcaseFrames}>
            <ShowcaseScene {...props} surfaceTheme={surfacePalette.mode} />
          </TransitionSeries.Sequence>
          <TransitionSeries.Transition
            presentation={
              adaptiveTimeline.showcaseTransition === 'fade'
                ? fade()
                : adaptiveTimeline.showcaseTransition === 'wipe'
                  ? wipe({ direction: 'from-right' })
                  : slide({ direction: 'from-right' })
            }
            timing={springTiming({
              config: { damping: profile.springConfig.damping * 10 },
              durationInFrames: adaptiveTimeline.transitionFrames,
            })}
          />
          <TransitionSeries.Sequence durationInFrames={adaptiveTimeline.ctaFrames}>
            <CtaScene {...props} surfaceTheme={surfacePalette.mode} />
          </TransitionSeries.Sequence>
        </TransitionSeries>
      )}

      {hasCaptionTrack && activeCaptionPage && activeCaptionPage.tokens.length > 0 && (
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
                padding: profile.captionStroke
                  ? `${Math.round(layout.captionPaddingY * 0.6)}px ${Math.round(layout.captionPaddingX * 0.6)}px`
                  : `${layout.captionPaddingY}px ${layout.captionPaddingX}px`,
                borderRadius: layout.captionRadius,
                backgroundColor: profile.captionStroke ? 'transparent' : surfacePalette.captionBg,
                border: profile.captionStroke ? 'none' : `1.5px solid ${props.accentHex}77`,
              }}
            >
              {activeCaptionPage.tokens.map((token, idx) => {
                const label = token.text.trim();
                if (!label) return null;
                const nextToken = activeCaptionPage.tokens[idx + 1];
                const tokEndMs =
                  nextToken && nextToken.fromMs > token.fromMs
                    ? Math.min(token.toMs, nextToken.fromMs)
                    : token.toMs;
                const isActive = nextToken
                  ? currentMs >= token.fromMs && currentMs < tokEndMs
                  : currentMs >= token.fromMs && currentMs <= tokEndMs;
                const tokenColor = isActive
                  ? surfacePalette.textPrimary
                  : profile.captionStroke
                    ? '#f8fafc'
                    : surfacePalette.captionInactiveText;
                const tokenTextShadow = profile.captionStroke
                  ? buildStrokeShadow(getReadableTextColor(tokenColor, '#020617', '#ffffff'))
                  : undefined;
                return (
                  <span
                    key={`${token.fromMs}-${idx}`}
                    style={{
                      display: 'inline-block',
                      fontSize: layout.captionFontSize,
                      fontWeight: profile.captionFontWeight,
                      letterSpacing: profile.captionLetterSpacing,
                      textTransform: profile.captionUppercase ? 'uppercase' : 'none',
                      lineHeight: 1.15,
                      color: tokenColor,
                      textShadow: tokenTextShadow,
                      transform: `scale(${isActive ? profile.captionActiveScale : 1})`,
                    }}
                  >
                    {label}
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
            backgroundColor: surfacePalette.cardBg,
            border: `1.5px solid ${surfacePalette.cardBorder}`,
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
              backgroundColor: surfacePalette.isLight ? 'rgba(15, 23, 42, 0.14)' : 'rgba(255, 255, 255, 0.14)',
              overflow: 'hidden',
              position: 'relative',
            }}
          >
            <div
              style={{
                position: 'absolute',
                inset: 0,
                borderRadius: 999,
                backgroundColor: props.accentHex,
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
              color: surfacePalette.textMuted,
            }}
          >
            <span style={{ color: surfacePalette.textPrimary }}>{currentTimecode}</span>
            <span> / {totalTimecode}</span>
          </div>
        </div>
      </div>
    </AbsoluteFill>
  );
};

const EdlClipMainVideo: React.FC<MainVideoProps & { clip: EdlClipSpec }> = ({ clip, ...props }) => {
  const { durationInFrames, fps } = useVideoConfig();
  const bgmSrc = (props.bgmPath ?? '').trim();
  const voPath = (props.voiceoverPath ?? VOICEOVER_AUDIO_PATH).trim();
  const hasVoiceover = voPath.length > 0;
  const effectiveDirectorOverride =
    props.directorOverride && clip.directorOverride
      ? {
          ...clip.directorOverride,
          ...props.directorOverride,
          springConfig:
            props.directorOverride.springConfig || clip.directorOverride.springConfig
              ? {
                  ...clip.directorOverride.springConfig,
                  ...props.directorOverride.springConfig,
                }
              : undefined,
        }
      : (props.directorOverride ?? clip.directorOverride);
  const profile = resolveEffectiveDirectorProfile(
    props.genreProfile ?? clip.genreProfile,
    effectiveDirectorOverride,
  );
  const surfacePalette = resolveSurfacePalette(
    props.surfaceTheme ?? clip.surfaceTheme ?? profile.defaultSurfaceTheme,
    props.genreProfile ?? clip.genreProfile,
  );
  const rawBgmVol = props.muted ? 0 : Math.max(0, Math.min(1, props.bgmVolume ?? 0.42));
  const bgmBaseVol = rawBgmVol * 0.5;
  const voVol = props.muted ? 0 : Math.max(0, Math.min(1, props.voiceoverVolume ?? 0.96));
  const effectiveCaptions =
    clip.captions && clip.captions.length > 0 ? clip.captions : VOICEOVER_CAPTIONS;
  const timeline = React.useMemo(() => getEdlSegmentTimeline(clip, fps), [clip, fps]);
  const fadeInEnd = Math.min(8, Math.max(1, durationInFrames * 0.15));
  const fadeOutStart = Math.max(
    fadeInEnd + 0.01,
    durationInFrames - Math.min(10, Math.max(1, durationInFrames * 0.18)),
  );
  const safeEnd = Math.max(fadeOutStart + 0.01, durationInFrames);

  return (
    <AbsoluteFill style={{ backgroundColor: surfacePalette.backdropBg }}>
      <ClipCompositor
        edl={DEFAULT_EDL}
        clipId={clip.id}
        useProxy={Boolean(props.useProxy)}
        layoutMode={props.layoutMode ?? clip.layoutMode}
        genreProfile={props.genreProfile ?? clip.genreProfile}
        surfaceTheme={props.surfaceTheme}
        directorOverride={props.directorOverride}
        accentHex={props.accentHex}
        secondaryHex={props.secondaryHex}
        videoVolume={voVol}
        muted={Boolean(props.muted)}
        sfxVolume={props.sfxVolume}
        captions={effectiveCaptions}
        showCaptions={props.showCaptions !== false}
        showHud={false}
        customCutaways={CUSTOM_CUTAWAYS}
      />
      {(() => {
        const effectiveBgmSegments = resolveActiveBgmSegments(
          clip.bgmSegments ?? props.bgmSegments,
          fps,
          durationInFrames,
        );
        const effectiveDrops = clip.bgmDrops ?? props.bgmDrops;
        const effectiveVolumeKfs = clip.bgmVolumeKeyframes ?? props.bgmVolumeKeyframes;
        if (effectiveBgmSegments.length > 0 && !props.muted) {
          return effectiveBgmSegments.map((seg) => (
            <Sequence key={seg.id} from={seg.fromFrame} durationInFrames={seg.durationInFrames}>
              <Audio
                src={staticFile(seg.src)}
                loop={seg.loop}
                volume={(f) => {
                  const globalF = seg.fromFrame + f;
                  const captionTimeMs = resolveEdlCaptionTimeMs(
                    timeline,
                    globalF,
                    fps,
                    clip.captionTimebase,
                  );
                  const ducked = resolveDynamicBgmVolumeAtFrame({
                    frame: globalF,
                    fps,
                    baseVolume: bgmBaseVol * seg.volumeScale,
                    duckFactor: profile.bgmDuckFactor,
                    captions: effectiveCaptions,
                    enabled: clip.enableDynamicDucking !== false,
                    overrideCurrentMs: captionTimeMs,
                    bgmDrops: effectiveDrops,
                    volumeKeyframes: effectiveVolumeKfs,
                  });
                  const segFadeIn = interpolate(f, [0, seg.fadeInFrames], [0, 1], {
                    extrapolateLeft: 'clamp',
                    extrapolateRight: 'clamp',
                  });
                  const segFadeOut = interpolate(
                    f,
                    [Math.max(1, seg.durationInFrames - seg.fadeOutFrames), seg.durationInFrames],
                    [1, 0],
                    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
                  );
                  return ducked * segFadeIn * segFadeOut;
                }}
              />
            </Sequence>
          ));
        }
        if (!bgmSrc || bgmBaseVol <= 0.001) return null;
        return (
          <Sequence from={0} durationInFrames={durationInFrames}>
            <Audio
              src={staticFile(bgmSrc)}
              loop
              volume={(f) => {
                const captionTimeMs = resolveEdlCaptionTimeMs(
                  timeline,
                  f,
                  fps,
                  clip.captionTimebase,
                );
                const ducked = resolveDynamicBgmVolumeAtFrame({
                  frame: f,
                  fps,
                  baseVolume: bgmBaseVol,
                  duckFactor: profile.bgmDuckFactor,
                  captions: effectiveCaptions,
                  enabled: clip.enableDynamicDucking !== false,
                  overrideCurrentMs: captionTimeMs,
                  bgmDrops: effectiveDrops,
                  volumeKeyframes: effectiveVolumeKfs,
                });
                return (
                  ducked *
                  interpolate(f, [0, fadeInEnd, fadeOutStart, safeEnd], [0, 1, 1, 0.05], {
                    extrapolateLeft: 'clamp',
                    extrapolateRight: 'clamp',
                  })
                );
              }}
            />
          </Sequence>
        );
      })()}
      {(() => {
        const effectiveAmbience = clip.ambienceTrack ?? props.ambienceTrack;
        if (props.muted || !effectiveAmbience?.src?.trim()) return null;
        return (
          <Sequence from={0} durationInFrames={durationInFrames}>
            <Audio
              src={staticFile(effectiveAmbience.src.trim())}
              loop={effectiveAmbience.loop !== false}
              volume={(f) => {
                const captionTimeMs = resolveEdlCaptionTimeMs(
                  timeline,
                  f,
                  fps,
                  clip.captionTimebase,
                );
                const isSpeechActive = effectiveCaptions.some(
                  (c) => captionTimeMs >= c.startMs - 100 && captionTimeMs <= c.endMs + 150,
                );
                return resolveAmbienceGainAtFrame({
                  frame: f,
                  durationInFrames,
                  fps,
                  track: effectiveAmbience,
                  muted: Boolean(props.muted),
                  masterScale: 1,
                  isSpeechActive,
                });
              }}
            />
          </Sequence>
        );
      })()}
      {hasVoiceover && voVol > 0.001 ? (
        <Sequence from={0} durationInFrames={durationInFrames}>
          <Audio
            src={staticFile(voPath)}
            volume={(f) =>
              voVol *
              interpolate(f, [0, Math.min(4, fadeInEnd), fadeOutStart, safeEnd], [0, 1, 1, 0], {
                extrapolateLeft: 'clamp',
                extrapolateRight: 'clamp',
              })
            }
          />
        </Sequence>
      ) : null}
    </AbsoluteFill>
  );
};

export const MainVideo: React.FC<MainVideoProps> = (props) => {
  const activeEdlClip = getActiveEdlClip(DEFAULT_EDL, props.activeClipId);
  if (activeEdlClip && activeEdlClip.segments.length > 0) {
    return <EdlClipMainVideo {...props} clip={activeEdlClip} />;
  }
  return <MotionMainVideo {...props} />;
};
