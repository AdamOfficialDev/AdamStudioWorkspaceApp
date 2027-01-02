import React, { useMemo } from 'react';
import {
  AbsoluteFill,
  Audio,
  Freeze,
  OffthreadVideo,
  Sequence,
  interpolate,
  spring,
  useCurrentFrame,
  useVideoConfig,
} from 'remotion';
import type { WordCaptionCue } from './captions';
import {
  DEFAULT_VIDEO_FONT_FAMILY,
  buildCaptionPages,
  buildCameraTransform,
  fitTextToWidth,
  getActiveCaptionPage,
  getReadableTextColor,
  resolveEffectiveDirectorProfile,
  resolveSurfacePalette,
  type DirectorProfileOverride,
  type ResolvedSurfacePalette,
  type SurfaceThemeMode,
} from './director';
import { getGenreFontFamily, getSerifItalicFontFamily } from './fonts';
import {
  type EdlCalloutEvent,
  type EdlDocument,
  type EdlFaceBox,
  type ResolvedEdlSegment,
  combineCssFilters,
  computeEdlCameraState,
  getActiveEdlClip,
  getEdlContentFrames,
  getEdlOutroTiming,
  getEdlSegmentTimeline,
  getEdlTotalFrames,
  isDynamicSpeedRampSegment,
  resolveColorGradeFilter,
  resolveEdlCaptionTimeMs,
  resolveEdlReframeFocus,
  resolveEdlReframeObjectFit,
  resolveEdlSegmentSourceFrameOffset,
  resolveEdlSegmentSourceTimeSec,
  resolveEdlSpeedRampAudioSlices,
  resolveEdlVideoEffectsState,
  resolveEdlWideShotFaces,
  resolveEdlWideShotLayout,
  resolveSegmentAudioWindow,
  resolveSegmentTransitionFlash,
  resolveSegmentTransitionVisual,
} from './edl';
import {
  LottieOrPresetStickerOverlay,
  RoughAnnotationOverlay,
  resolveEdlMediaSrc,
  usePreviewBlobVersion,
} from './GenreOverlays';
import {
  BeatEffectOverlay,
  ClipProgressBar,
  CutawaySceneOverlay,
  DottedCanvasBackdrop,
  IntroHookOverlay,
  KineticTitleOverlay,
  OutroCtaOverlay,
  VideoEffectOverlay,
  buildLiquidGlassStyle,
  type CustomCutawayProps,
} from './MotionCutaways';
import { OpticalFxOverlay } from './compositor/OpticalFxOverlay';
import { getSceneStageStyle, getVideoLayoutMetrics } from './layout';
import type { VideoGenreProfile, VideoLayoutMode } from './types';

export interface ClipCompositorProps {
  edl: EdlDocument;
  clipId?: string;
  useProxy?: boolean;
  layoutMode?: VideoLayoutMode;
  genreProfile?: VideoGenreProfile;
  surfaceTheme?: SurfaceThemeMode;
  directorOverride?: DirectorProfileOverride;
  accentHex?: string;
  secondaryHex?: string;
  muted?: boolean;
  videoVolume?: number;
  sfxVolume?: number;
  captions?: readonly WordCaptionCue[];
  showCaptions?: boolean;
  showHud?: boolean;
  showProgressBar?: boolean;
  fontFamily?: string;
  emptyLabel?: string;
  customCutaways?: Record<string, React.ComponentType<CustomCutawayProps>>;
}

interface CalloutCardProps {
  callout: EdlCalloutEvent;
  durationInFrames: number;
  accentHex: string;
  maxWidth: number;
  baseUnit: number;
  fontFamily: string;
  damping: number;
  stiffness: number;
  mass: number;
  surfacePalette?: ResolvedSurfacePalette;
}

const CalloutCard: React.FC<CalloutCardProps> = ({
  callout,
  durationInFrames,
  accentHex,
  maxWidth,
  baseUnit,
  fontFamily,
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
    [Math.max(1, durationInFrames - 6), Math.max(2, durationInFrames)],
    [1, 0],
    { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
  );
  const opacity = Math.min(1, enter) * fadeOut;
  const translateY = interpolate(enter, [0, 1], [18, 0], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const scaleVal = interpolate(enter, [0, 1], [0.94, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });

  const padX = Math.max(18, Math.round(baseUnit * 0.032));
  const padY = Math.max(12, Math.round(baseUnit * 0.02));
  const cardMaxWidth = Math.max(220, Math.round(maxWidth * 0.92));
  const textFontSize = fitTextToWidth({
    text: callout.text,
    withinWidth: Math.max(180, cardMaxWidth - padX * 2),
    fontFamily,
    fontWeight: 900,
    minFontSize: Math.max(22, Math.round(baseUnit * 0.034)),
    maxFontSize: Math.max(30, Math.round(baseUnit * 0.052)),
    fallbackFontSize: Math.max(24, Math.round(baseUnit * 0.04)),
  });
  const badgeFontSize = Math.max(18, Math.round(baseUnit * 0.025));
  const borderColor = callout.accentHex?.trim() || accentHex;
  const isGlass = callout.surfaceStyle === 'liquid-glass';
  const isLightTheme = Boolean(surfacePalette?.isLight);
  const radiusPx = Math.max(14, Math.round(baseUnit * 0.022));

  return (
    <div
      style={{
        maxWidth: cardMaxWidth,
        ...(isGlass
          ? {
              ...buildLiquidGlassStyle(radiusPx, isLightTheme),
              border: `2px solid ${borderColor}`,
            }
          : {
              backgroundColor: surfacePalette?.cardBg || 'rgba(11, 15, 28, 0.94)',
              border: `2px solid ${borderColor}`,
              borderRadius: radiusPx,
              boxShadow: '0 8px 20px rgba(0, 0, 0, 0.35)',
            }),
        padding: `${padY}px ${padX}px`,
        opacity,
        transform: `translateY(${translateY.toFixed(1)}px) scale(${scaleVal.toFixed(3)})`,
        display: 'flex',
        flexDirection: 'column',
        alignItems: 'center',
        textAlign: 'center',
        gap: Math.max(6, Math.round(baseUnit * 0.01)),
        fontFamily,
      }}
    >
      {callout.badge && callout.badge.trim().length > 0 ? (
        <span
          style={{
            fontSize: badgeFontSize,
            fontWeight: 800,
            letterSpacing: '0.08em',
            textTransform: 'uppercase',
            color: borderColor,
          }}
        >
          {callout.badge.trim()}
        </span>
      ) : null}
      <span
        style={{
          fontSize: textFontSize,
          fontWeight: 800,
          lineHeight: 1.2,
          color: surfacePalette?.textPrimary || '#f8fafc',
        }}
      >
        {callout.text}
      </span>
    </div>
  );
};

function computeSpeakerPanelStyle(
  face: EdlFaceBox,
  combinedVideoFilter?: string,
  extraZoomCap = 1.22,
): React.CSSProperties {
  const cx = Math.max(0.08, Math.min(0.92, face.x + face.w * 0.5));
  const cy = Math.max(0.14, Math.min(0.84, face.y + face.h * 0.55));
  const zoom =
    face.w < 0.12
      ? Math.max(1.0, Math.min(extraZoomCap, 0.14 / Math.max(0.05, face.w)))
      : 1.0;
  return {
    width: '100%',
    height: '100%',
    objectFit: 'cover',
    objectPosition: `${(cx * 100).toFixed(1)}% ${(cy * 100).toFixed(1)}%`,
    ...(zoom > 1.02
      ? {
          transform: `scale(${zoom.toFixed(2)})`,
          transformOrigin: `${(cx * 100).toFixed(1)}% ${(cy * 100).toFixed(1)}%`,
        }
      : {}),
    ...(combinedVideoFilter ? { filter: combinedVideoFilter } : {}),
  };
}

interface SpeedRampVideoFrameProps {
  item: ResolvedEdlSegment;
  fps: number;
  srcUrl: string;
  style: React.CSSProperties;
  transparent?: boolean;
}

/**
 * Remaps each output frame onto a monotonically non-decreasing source frame
 * using Freeze + constant playbackRate=1 so Remotion never jumps backward
 * during decelerating speed-ramp curves and respects outer freeze-reaction.
 */
const SpeedRampVideoFrame: React.FC<SpeedRampVideoFrameProps> = ({
  item,
  fps,
  srcUrl,
  style,
  transparent = false,
}) => {
  const localFrame = useCurrentFrame();
  const relSourceFrame = resolveEdlSegmentSourceFrameOffset(item, localFrame, fps);
  return (
    <Freeze frame={relSourceFrame}>
      <OffthreadVideo
        src={srcUrl}
        trimBefore={item.trimBeforeFrames}
        playbackRate={1}
        volume={0}
        muted
        {...(transparent ? { transparent: true } : {})}
        style={style}
      />
    </Freeze>
  );
};

export const ClipCompositor: React.FC<ClipCompositorProps> = ({
  edl,
  clipId,
  useProxy = false,
  layoutMode,
  genreProfile,
  surfaceTheme,
  directorOverride,
  accentHex = '#6366f1',
  secondaryHex = '#06b6d4',
  muted = false,
  videoVolume = 1,
  sfxVolume = 0.7,
  captions = [],
  showCaptions = true,
  showHud = true,
  showProgressBar,
  fontFamily = DEFAULT_VIDEO_FONT_FAMILY,
  emptyLabel = 'Belum ada klip EDL aktif.',
  customCutaways,
}) => {
  const frame = useCurrentFrame();
  const { width, height, fps, durationInFrames } = useVideoConfig();
  // Trigger reactive swap to browser RAM blob: URLs once cached (always 0 in server CLI renders)
  usePreviewBlobVersion();

  const clip = useMemo(() => getActiveEdlClip(edl, clipId), [edl, clipId]);
  const timeline = useMemo(() => getEdlSegmentTimeline(clip, fps), [clip, fps]);
  const contentFrames = useMemo(
    () => getEdlContentFrames(clip, fps, durationInFrames),
    [clip, fps, durationInFrames],
  );
  const outroTiming = useMemo(() => getEdlOutroTiming(clip, fps), [clip, fps]);
  const totalFrames = useMemo(
    () => getEdlTotalFrames(clip, fps, durationInFrames),
    [clip, fps, durationInFrames],
  );

  const effectiveLayoutMode: VideoLayoutMode =
    layoutMode ?? clip?.layoutMode ?? 'standard';
  const effectiveGenre: VideoGenreProfile =
    genreProfile ?? clip?.genreProfile ?? 'education';
  const effectiveDirectorOverride = useMemo(
    () =>
      directorOverride && clip?.directorOverride
        ? {
            ...clip.directorOverride,
            ...directorOverride,
            springConfig:
              directorOverride.springConfig || clip.directorOverride.springConfig
                ? {
                    ...clip.directorOverride.springConfig,
                    ...directorOverride.springConfig,
                  }
                : undefined,
          }
        : (directorOverride ?? clip?.directorOverride),
    [directorOverride, clip?.directorOverride],
  );
  const profile = useMemo(
    () => resolveEffectiveDirectorProfile(effectiveGenre, effectiveDirectorOverride),
    [effectiveGenre, effectiveDirectorOverride],
  );
  const surfacePalette = useMemo(
    () =>
      resolveSurfacePalette(
        surfaceTheme ?? clip?.surfaceTheme ?? profile.defaultSurfaceTheme,
        effectiveGenre,
      ),
    [surfaceTheme, clip?.surfaceTheme, profile.defaultSurfaceTheme, effectiveGenre],
  );
  const resolvedFontFamily = useMemo(() => {
    if (fontFamily && fontFamily !== DEFAULT_VIDEO_FONT_FAMILY) {
      return fontFamily;
    }
    const wantsComicFont =
      effectiveGenre === 'meme' && /bangers/i.test(profile.fontFamily || '');
    const fontRole =
      profile.captionStyle === 'news-bar'
        ? 'news'
        : profile.captionStyle === 'poster-editorial'
          ? 'news'
          : profile.captionStyle === 'saas-mixed'
            ? 'podcast'
            : wantsComicFont
              ? 'meme'
              : effectiveGenre === 'meme'
                ? 'education'
                : effectiveGenre;
    return getGenreFontFamily(fontRole) || profile.fontFamily || DEFAULT_VIDEO_FONT_FAMILY;
  }, [fontFamily, effectiveGenre, profile.captionStyle, profile.fontFamily]);

  const serifItalicFontFamily = useMemo(() => getSerifItalicFontFamily(), []);

  const effectiveCaptions =
    clip?.captions && clip.captions.length > 0 ? clip.captions : captions;
  const hasCaptionCues = showCaptions && effectiveCaptions.length > 0;
  const layout = useMemo(
    () =>
      getVideoLayoutMetrics(width, height, effectiveLayoutMode, {
        hasCaptions: hasCaptionCues,
        showHud,
      }),
    [width, height, effectiveLayoutMode, hasCaptionCues, showHud],
  );
  const stageStyle = useMemo(() => getSceneStageStyle(layout), [layout]);

  const captionPages = useMemo(
    () =>
      hasCaptionCues
        ? buildCaptionPages(effectiveCaptions, effectiveGenre, effectiveDirectorOverride)
        : [],
    [hasCaptionCues, effectiveCaptions, effectiveGenre, effectiveDirectorOverride],
  );
  const captionTimeMs = resolveEdlCaptionTimeMs(
    timeline,
    frame,
    fps,
    clip?.captionTimebase,
  );
  const activePage = hasCaptionCues
    ? getActiveCaptionPage(captionPages, frame, fps, captionTimeMs)
    : null;

  const activeSegment = timeline.find(
    (item) => frame >= item.fromFrame && frame < item.fromFrame + item.durationInFrames,
  );
  const activeSegZoom = activeSegment?.segment.reframe?.zoom ?? 1;
  const activeLocalTimeSec = activeSegment
    ? resolveEdlSegmentSourceTimeSec(
        activeSegment,
        Math.max(0, frame - activeSegment.fromFrame),
        fps,
      )
    : 0;
  const activeSegObjectFit = activeSegment
    ? resolveEdlReframeObjectFit(activeSegment.segment.reframe, activeLocalTimeSec)
    : 'cover';
  const activeSegWideLayout = activeSegment
    ? resolveEdlWideShotLayout(activeSegment.segment.reframe, activeLocalTimeSec)
    : 'cover';
  const activeSegWideFaces = activeSegment
    ? resolveEdlWideShotFaces(activeSegment.segment.reframe, activeLocalTimeSec)
    : [];
  const activeUseGrid3 =
    activeSegWideLayout === 'grid-3' && activeSegWideFaces.length >= 3;
  const activeUseGrid2 =
    !activeUseGrid3 &&
    (activeSegWideLayout === 'grid-2' || activeSegWideLayout === 'grid-3') &&
    activeSegWideFaces.length >= 2;
  const activeUseBrandedContain =
    !activeUseGrid3 &&
    !activeUseGrid2 &&
    (activeSegWideLayout === 'contain' || activeSegObjectFit === 'contain');

  const rawCamera = computeEdlCameraState(
    clip,
    frame,
    fps,
    contentFrames,
    layout.baseUnit,
    activeSegZoom,
  );
  const videoFxState = resolveEdlVideoEffectsState(clip, frame, fps);
  const camera = {
    ...rawCamera,
    scale: rawCamera.scale * videoFxState.cameraScaleBoost,
    offsetX: rawCamera.offsetX + videoFxState.offsetX,
  };

  if (!clip || timeline.length === 0) {
    return (
      <AbsoluteFill
        style={{
          ...stageStyle,
          backgroundColor: '#070a14',
          fontFamily,
        }}
      >
        <div
          style={{
            padding: `${Math.round(layout.baseUnit * 0.028)}px ${Math.round(layout.baseUnit * 0.04)}px`,
            borderRadius: Math.round(layout.baseUnit * 0.024),
            backgroundColor: 'rgba(15, 23, 42, 0.92)',
            border: `1.5px solid ${accentHex}`,
            color: '#e2e8f0',
            fontSize: Math.max(18, Math.round(layout.baseUnit * 0.03)),
            fontWeight: 700,
            textAlign: 'center',
          }}
        >
          {emptyLabel}
        </div>
      </AbsoluteFill>
    );
  }

  const safeMasterVol = Math.max(0, Math.min(1, videoVolume));
  const safeSfxVol = Math.max(0, Math.min(1, sfxVolume * profile.sfxVolumeScale));
  const currentMs = (Math.max(0, frame) / Math.max(1, fps)) * 1000;
  const sfxEvents = clip.sfxEvents ?? [];
  const callouts = clip.callouts ?? [];
  const annotations = clip.annotations ?? [];
  const stickers = clip.stickers ?? [];
  const cutaways = clip.cutaways ?? [];
  const kineticTitles = clip.kineticTitles ?? [];
  const behindSubjectTitles = kineticTitles.filter((kt) => kt.layer === 'behind-subject');
  const frontKineticTitles = kineticTitles.filter((kt) => kt.layer !== 'behind-subject');
  const hasAnyForegroundMask = timeline.some((item) =>
    Boolean(item.segment.foregroundMaskPath && item.segment.foregroundMaskPath.trim().length > 0),
  );
  const hasAnyAudioOverlap = timeline.some(
    (item) => (item.segment.audioPreRollSec ?? 0) > 0.01 || (item.segment.audioPostRollSec ?? 0) > 0.01,
  );
  const beatEffects = clip.beatEffects ?? [];
  const videoEffects = clip.videoEffects ?? [];
  const zoomEvents = clip.zoomEvents ?? [];
  const colorGradeFilter = resolveColorGradeFilter(clip.colorGrade);
  const exposureFilter =
    typeof camera.exposure === 'number' && Number.isFinite(camera.exposure) && Math.abs(camera.exposure - 1) > 0.01
      ? `brightness(${camera.exposure.toFixed(2)})`
      : undefined;
  const combinedVideoFilter = combineCssFilters(colorGradeFilter, exposureFilter, videoFxState.filterCss);
  const cameraOpacity =
    typeof camera.opacity === 'number' && Number.isFinite(camera.opacity)
      ? Math.max(0, Math.min(1, camera.opacity))
      : 1;
  const tintHex = clip.colorGrade?.tintHex?.trim();
  const tintOpacity = Math.max(0, Math.min(0.45, clip.colorGrade?.tintOpacity ?? 0));
  const gradeVignette = Math.max(0, Math.min(0.85, clip.colorGrade?.vignette ?? 0));
  const effectiveProgressBar = showProgressBar ?? Boolean(clip.showProgressBar);
  const introHook = clip.introHook;
  const hasIntroHook = Boolean(introHook && introHook.enabled !== false && introHook.title?.trim());
  const introDurationFrames = hasIntroHook
    ? Math.max(
        10,
        Math.min(
          contentFrames,
          Math.round((introHook?.durationSec ?? 2.0) * fps),
        ),
      )
    : 0;
  const showLetterbox = Boolean(clip.genreEffects?.letterbox) && !layout.isPortrait;
  const showZoomFlash =
    Boolean(clip.genreEffects?.flashOnZoom) &&
    zoomEvents.some((ev) => {
      if (!ev) return false;
      const startF = Math.max(0, Math.round(ev.fromSec * fps));
      const diff = frame - startF;
      return diff === 0 || diff === 1;
    });

  return (
    <AbsoluteFill style={{ backgroundColor: '#05070d', overflow: 'hidden' }}>
      {/* Layer 1 — Base Footage, Segment Transitions & True Freeze-Frame */}
      <AbsoluteFill
        style={{
          transform: buildCameraTransform(camera),
          transformOrigin: 'center center',
          opacity: cameraOpacity,
        }}
      >
        {(() => {
          const tileBorderPx = Math.max(4, Math.round(layout.baseUnit * 0.006));
          const renderSegmentMediaContent = (
            targetItem: ResolvedEdlSegment,
            targetSrcUrl: string,
            targetTimeSec: number,
            targetSegVol: number,
            targetKeyPrefix: string,
            outgoingHoldTrimBefore?: number,
          ) => {
            const targetSeg = targetItem.segment;
            const isOutgoingHold = outgoingHoldTrimBefore !== undefined;
            const { focusX, focusY } = resolveEdlReframeFocus(targetSeg.reframe, targetTimeSec);
            const segObjectFit = resolveEdlReframeObjectFit(targetSeg.reframe, targetTimeSec);
            const segWideLayout = resolveEdlWideShotLayout(targetSeg.reframe, targetTimeSec);
            const segWideFaces = resolveEdlWideShotFaces(targetSeg.reframe, targetTimeSec);
            const segObjectPosition =
              segObjectFit === 'contain'
                ? '50% 50%'
                : `${(focusX * 100).toFixed(1)}% ${(focusY * 100).toFixed(1)}%`;
            const segHasSpeedRamp = !isOutgoingHold && isDynamicSpeedRampSegment(targetSeg);
            const useGrid3 = segWideLayout === 'grid-3' && segWideFaces.length >= 3;
            const useGrid2 =
              !useGrid3 && (segWideLayout === 'grid-2' || segWideLayout === 'grid-3') && segWideFaces.length >= 2;
            const useBrandedContain = !useGrid3 && !useGrid2 && (segWideLayout === 'contain' || segObjectFit === 'contain');
            const effectiveTrimBefore = outgoingHoldTrimBefore ?? targetItem.trimBeforeFrames;
            const effectivePlaybackRate = targetItem.playbackRate;
            const effectiveVol = isOutgoingHold ? 0 : targetSegVol;
            const renderVideoTile = (
              face: EdlFaceBox,
              panelIdx: number,
              tileStyle: React.CSSProperties,
              extraZoomCap = 1.22,
            ) => (
              <div
                key={`${targetKeyPrefix}-tile-${targetItem.index}-${panelIdx}`}
                style={{
                  position: 'relative',
                  overflow: 'hidden',
                  backgroundColor: surfacePalette.tileBg,
                  ...tileStyle,
                }}
              >
                {segHasSpeedRamp ? (
                  <SpeedRampVideoFrame
                    item={targetItem}
                    fps={fps}
                    srcUrl={targetSrcUrl}
                    style={computeSpeakerPanelStyle(face, combinedVideoFilter, extraZoomCap)}
                  />
                ) : (
                  <OffthreadVideo
                    src={targetSrcUrl}
                    trimBefore={effectiveTrimBefore}
                    playbackRate={effectivePlaybackRate}
                    volume={panelIdx === 0 ? effectiveVol : 0}
                    muted={isOutgoingHold || panelIdx > 0 || effectiveVol <= 0}
                    style={computeSpeakerPanelStyle(face, combinedVideoFilter, extraZoomCap)}
                  />
                )}
              </div>
            );
            if (useGrid3) {
              return (
                <div
                  style={{
                    width: '100%',
                    height: '100%',
                    backgroundColor: '#05070d',
                    display: 'flex',
                    flexDirection: layout.isPortrait ? 'column' : 'row',
                    gap: tileBorderPx,
                    padding: tileBorderPx,
                    boxSizing: 'border-box',
                  }}
                >
                  {layout.isPortrait ? (
                    <>
                      {renderVideoTile(segWideFaces[0], 0, {
                        flex: 1.05,
                        width: '100%',
                        borderRadius: Math.round(layout.baseUnit * 0.016),
                        border: `2px solid ${accentHex}aa`,
                      })}
                      <div
                        style={{
                          flex: 1,
                          width: '100%',
                          display: 'flex',
                          flexDirection: 'row',
                          gap: tileBorderPx,
                        }}
                      >
                        {renderVideoTile(segWideFaces[1], 1, {
                          flex: 1,
                          height: '100%',
                          borderRadius: Math.round(layout.baseUnit * 0.016),
                          border: `2px solid ${secondaryHex}88`,
                        }, 1.0)}
                        {renderVideoTile(segWideFaces[2], 2, {
                          flex: 1,
                          height: '100%',
                          borderRadius: Math.round(layout.baseUnit * 0.016),
                          border: '2px solid rgba(255,255,255,0.22)',
                        }, 1.0)}
                      </div>
                    </>
                  ) : (
                    <>
                      {segWideFaces.slice(0, 3).map((face, panelIdx) =>
                        renderVideoTile(face, panelIdx, {
                          flex: 1,
                          height: '100%',
                          borderRadius: Math.round(layout.baseUnit * 0.016),
                          border:
                            panelIdx === 0
                              ? `2px solid ${accentHex}aa`
                              : panelIdx === 1
                                ? `2px solid ${secondaryHex}88`
                                : '2px solid rgba(255,255,255,0.22)',
                        }),
                      )}
                    </>
                  )}
                </div>
              );
            }
            if (useGrid2) {
              return (
                <div
                  style={{
                    width: '100%',
                    height: '100%',
                    backgroundColor: '#05070d',
                    display: 'flex',
                    flexDirection: layout.isPortrait ? 'column' : 'row',
                    gap: tileBorderPx,
                    padding: tileBorderPx,
                    boxSizing: 'border-box',
                  }}
                >
                  {segWideFaces.slice(0, 2).map((face, panelIdx) =>
                    renderVideoTile(face, panelIdx, {
                      flex: 1,
                      width: layout.isPortrait ? '100%' : undefined,
                      height: layout.isPortrait ? undefined : '100%',
                      borderRadius: Math.round(layout.baseUnit * 0.016),
                      border:
                        panelIdx === 0
                          ? `2px solid ${accentHex}aa`
                          : `2px solid ${secondaryHex}88`,
                    }),
                  )}
                </div>
              );
            }
            if (useBrandedContain) {
              return (
                <DottedCanvasBackdrop
                  bgHex={surfacePalette.backdropBg}
                  accentHex={accentHex}
                  backdropStyle={profile.backdropStyle}
                >
                  <div
                    style={{
                      position: 'absolute',
                      inset: 0,
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'center',
                      paddingLeft: Math.round(layout.baseUnit * 0.02),
                      paddingRight: Math.round(layout.baseUnit * 0.02),
                      boxSizing: 'border-box',
                    }}
                  >
                    <div
                      style={{
                        width: '100%',
                        height: 'auto',
                        maxHeight: '100%',
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'center',
                        borderTop: `3px solid ${accentHex}`,
                        borderBottom: `3px solid ${secondaryHex}`,
                        backgroundColor: surfacePalette.tileBg,
                      }}
                    >
                      {segHasSpeedRamp ? (
                        <SpeedRampVideoFrame
                          item={targetItem}
                          fps={fps}
                          srcUrl={targetSrcUrl}
                          style={{
                            width: '100%',
                            height: 'auto',
                            maxHeight: '100%',
                            display: 'block',
                            objectFit: segObjectFit,
                            objectPosition: segObjectPosition,
                            ...(combinedVideoFilter ? { filter: combinedVideoFilter } : {}),
                          }}
                        />
                      ) : (
                        <OffthreadVideo
                          src={targetSrcUrl}
                          trimBefore={effectiveTrimBefore}
                          playbackRate={effectivePlaybackRate}
                          volume={effectiveVol}
                          muted={isOutgoingHold || effectiveVol <= 0}
                          style={{
                            width: '100%',
                            height: 'auto',
                            maxHeight: '100%',
                            display: 'block',
                            objectFit: segObjectFit,
                            objectPosition: segObjectPosition,
                            ...(combinedVideoFilter ? { filter: combinedVideoFilter } : {}),
                          }}
                        />
                      )}
                    </div>
                  </div>
                </DottedCanvasBackdrop>
              );
            }
            if (segHasSpeedRamp) {
              return (
                <SpeedRampVideoFrame
                  item={targetItem}
                  fps={fps}
                  srcUrl={targetSrcUrl}
                  style={{
                    width: '100%',
                    height: '100%',
                    objectFit: segObjectFit,
                    objectPosition: segObjectPosition,
                    ...(combinedVideoFilter ? { filter: combinedVideoFilter } : {}),
                  }}
                />
              );
            }
            return (
              <OffthreadVideo
                src={targetSrcUrl}
                trimBefore={effectiveTrimBefore}
                playbackRate={effectivePlaybackRate}
                volume={effectiveVol}
                muted={isOutgoingHold || effectiveVol <= 0}
                style={{
                  width: '100%',
                  height: '100%',
                  objectFit: segObjectFit,
                  objectPosition: segObjectPosition,
                  ...(combinedVideoFilter ? { filter: combinedVideoFilter } : {}),
                }}
              />
            );
          };

          const footageNodes = timeline.map((item) => {
            const seg = item.segment;
            const mediaPath =
              useProxy && seg.proxyPath && seg.proxyPath.trim().length > 0
                ? seg.proxyPath
                : seg.sourcePath;
            const localFrame = frame - item.fromFrame;
            const localTimeSec = resolveEdlSegmentSourceTimeSec(
              item,
              Math.max(0, localFrame),
              fps,
            );
            const segTransition = resolveSegmentTransitionVisual(
              seg.transition,
              Math.max(0, localFrame),
              item.durationInFrames,
              fps,
              seg.transitionDurationSec,
            );
            const segTransitionFlash = resolveSegmentTransitionFlash(
              seg.transition,
              Math.max(0, localFrame),
              item.durationInFrames,
              fps,
              seg.transitionDurationSec,
            );
            const segHasSpeedRamp = isDynamicSpeedRampSegment(seg);
            const keepRampAudio = clip.preserveAudioOnRamp !== false;
            const segVol =
              muted || seg.muted || videoFxState.isFrozen || hasAnyAudioOverlap || segHasSpeedRamp
                ? 0
                : Math.max(0, Math.min(1, (seg.volume ?? 1) * safeMasterVol));
            const srcUrl = resolveEdlMediaSrc(mediaPath);
            const segKey = seg.id || `seg-${item.index}`;
            const trKind = seg.transition ?? 'cut';
            const hasOutgoingUnderlay =
              item.index > 0 && trKind !== 'cut' && item.durationInFrames > 2;
            const txFrames = hasOutgoingUnderlay
              ? Math.max(
                  2,
                  Math.min(
                    Math.floor(item.durationInFrames * 0.45),
                    Math.round((seg.transitionDurationSec ?? 0.28) * Math.max(1, fps || 30)),
                  ),
                )
              : 0;
            let outgoingUnderlayNode: React.ReactNode = null;
            if (hasOutgoingUnderlay && txFrames > 0) {
              const prevItem = timeline[item.index - 1];
              const prevSeg = prevItem.segment;
              const prevMediaPath =
                useProxy && prevSeg.proxyPath && prevSeg.proxyPath.trim().length > 0
                  ? prevSeg.proxyPath
                  : prevSeg.sourcePath;
              const prevSrcUrl = resolveEdlMediaSrc(prevMediaPath);
              const prevEndLocalFrame = Math.max(0, prevItem.durationInFrames - 1);
              const prevEndSourceOffset = isDynamicSpeedRampSegment(prevSeg)
                ? resolveEdlSegmentSourceFrameOffset(prevItem, prevEndLocalFrame, fps)
                : Math.max(0, Math.round(prevEndLocalFrame * prevItem.playbackRate));
              const prevTailTrimBefore = prevItem.trimBeforeFrames + prevEndSourceOffset;
              const prevLocalOffset = Math.max(0, Math.min(txFrames, frame - item.fromFrame));
              const prevMovingTimeSec =
                resolveEdlSegmentSourceTimeSec(prevItem, prevEndLocalFrame, fps) +
                (prevLocalOffset / Math.max(1, fps)) * prevItem.playbackRate;
              // True dual-video A/B moving transition: outgoing clip keeps playing forward during overlap window
              outgoingUnderlayNode = (
                <Sequence
                  key={`${segKey}-tx-out`}
                  from={item.fromFrame}
                  durationInFrames={txFrames}
                  premountFor={Math.round(fps * 1.0)}
                >
                  <AbsoluteFill style={{ pointerEvents: 'none' }}>
                    {renderSegmentMediaContent(
                      prevItem,
                      prevSrcUrl,
                      prevMovingTimeSec,
                      0,
                      `${segKey}-tx-out`,
                      prevTailTrimBefore,
                    )}
                  </AbsoluteFill>
                </Sequence>
              );
            }
            const rampAudioSlices =
              segHasSpeedRamp && keepRampAudio && !muted && !seg.muted && !videoFxState.isFrozen
                ? resolveEdlSpeedRampAudioSlices(item, fps)
                : [];
            const rampAudioNode =
              rampAudioSlices.length > 0 ? (
                <React.Fragment key={`${segKey}-ramp-audio`}>
                  {rampAudioSlices.map((slice, sIdx) => (
                    <Sequence
                      key={`${segKey}-ramp-audio-${sIdx}`}
                      from={slice.fromFrame}
                      durationInFrames={slice.durationInFrames}
                      premountFor={Math.round(fps * 0.5)}
                    >
                      <Audio
                        src={srcUrl}
                        trimBefore={slice.trimBeforeFrames}
                        playbackRate={slice.playbackRate}
                        volume={(f) => {
                          const baseVol = Math.max(0, Math.min(1, (seg.volume ?? 1) * safeMasterVol));
                          const fadeIn = interpolate(f, [0, 2], [0, 1], { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' });
                          const fadeOut = interpolate(
                            f,
                            [Math.max(1, slice.durationInFrames - 2), slice.durationInFrames],
                            [1, 0],
                            { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
                          );
                          return baseVol * fadeIn * fadeOut;
                        }}
                      />
                    </Sequence>
                  ))}
                </React.Fragment>
              ) : null;
            return (
              <React.Fragment key={segKey}>
                {outgoingUnderlayNode}
                {rampAudioNode}
                <Sequence
                  from={item.fromFrame}
                  durationInFrames={item.durationInFrames}
                  premountFor={Math.round(fps * 1.5)}
                >
                  <AbsoluteFill
                    style={{
                      opacity: segTransition.opacity,
                      transform: segTransition.transform,
                      clipPath: segTransition.clipPath,
                    }}
                  >
                    {renderSegmentMediaContent(item, srcUrl, localTimeSec, segVol, segKey)}
                    {segTransitionFlash ? (
                      <AbsoluteFill
                        style={{
                          backgroundColor: segTransitionFlash.color,
                          opacity: segTransitionFlash.opacity,
                          pointerEvents: 'none',
                        }}
                      />
                    ) : null}
                  </AbsoluteFill>
                </Sequence>
              </React.Fragment>
            );
          });
          const behindTitleNodes = behindSubjectTitles.map((kt, idx) => {
            const fromF = Math.max(0, Math.round(kt.fromSec * fps));
            const durF = Math.max(6, Math.round(kt.durationSec * fps));
            return (
              <Sequence
                key={kt.id || `kt-behind-${idx}`}
                from={fromF}
                durationInFrames={durF}
              >
                <KineticTitleOverlay
                  title={kt}
                  durationInFrames={durF}
                  layout={layout}
                  accentHex={accentHex}
                  secondaryHex={secondaryHex}
                  fontFamily={resolvedFontFamily}
                  damping={profile.springConfig.damping}
                  stiffness={profile.springConfig.stiffness}
                  mass={profile.springConfig.mass}
                  surfacePalette={surfacePalette}
                />
              </Sequence>
            );
          });
          const foregroundMaskNodes = hasAnyForegroundMask
            ? timeline.map((item) => {
                const seg = item.segment;
                const maskPath = (
                  useProxy && seg.foregroundMaskProxyPath && seg.foregroundMaskProxyPath.trim().length > 0
                    ? seg.foregroundMaskProxyPath
                    : seg.foregroundMaskPath ?? ''
                ).trim();
                if (!maskPath) return null;
                const localFrame = frame - item.fromFrame;
                const localTimeSec = resolveEdlSegmentSourceTimeSec(
                  item,
                  Math.max(0, localFrame),
                  fps,
                );
                const maskHasSpeedRamp = isDynamicSpeedRampSegment(seg);
                const { focusX, focusY } = resolveEdlReframeFocus(seg.reframe, localTimeSec);
                const segObjectFit = resolveEdlReframeObjectFit(seg.reframe, localTimeSec);
                const segWideLayout = resolveEdlWideShotLayout(seg.reframe, localTimeSec);
                const segWideFaces = resolveEdlWideShotFaces(seg.reframe, localTimeSec);
                const maskUseGrid3 = segWideLayout === 'grid-3' && segWideFaces.length >= 3;
                const maskUseGrid2 =
                  !maskUseGrid3 && (segWideLayout === 'grid-2' || segWideLayout === 'grid-3') && segWideFaces.length >= 2;
                const maskUseContain = !maskUseGrid3 && !maskUseGrid2 && (segWideLayout === 'contain' || segObjectFit === 'contain');
                const segObjectPosition =
                  segObjectFit === 'contain'
                    ? '50% 50%'
                    : `${(focusX * 100).toFixed(1)}% ${(focusY * 100).toFixed(1)}%`;
                const segTransition = resolveSegmentTransitionVisual(
                  seg.transition,
                  Math.max(0, localFrame),
                  item.durationInFrames,
                  fps,
                  seg.transitionDurationSec,
                );
                const maskSrcUrl = resolveEdlMediaSrc(maskPath);
                const maskTileGap = Math.max(4, Math.round(layout.baseUnit * 0.006));
                const renderMaskTile = (
                  face: EdlFaceBox,
                  panelIdx: number,
                  tileStyle: React.CSSProperties,
                  extraZoomCap = 1.22,
                ) => (
                  <div
                    key={`mask-tile-${item.index}-${panelIdx}`}
                    style={{
                      position: 'relative',
                      overflow: 'hidden',
                      ...tileStyle,
                    }}
                  >
                    {maskHasSpeedRamp ? (
                      <SpeedRampVideoFrame
                        item={item}
                        fps={fps}
                        srcUrl={maskSrcUrl}
                        transparent
                        style={computeSpeakerPanelStyle(face, combinedVideoFilter, extraZoomCap)}
                      />
                    ) : (
                      <OffthreadVideo
                        src={maskSrcUrl}
                        trimBefore={item.trimBeforeFrames}
                        playbackRate={item.playbackRate}
                        volume={0}
                        muted
                        transparent
                        style={computeSpeakerPanelStyle(face, combinedVideoFilter, extraZoomCap)}
                      />
                    )}
                  </div>
                );
                return (
                  <Sequence
                    key={`${seg.id || `seg-${item.index}`}-fgmask`}
                    from={item.fromFrame}
                    durationInFrames={item.durationInFrames}
                    premountFor={Math.round(fps * 1.5)}
                  >
                    <AbsoluteFill
                      style={{
                        opacity: segTransition.opacity,
                        transform: segTransition.transform,
                        clipPath: segTransition.clipPath,
                        pointerEvents: 'none',
                      }}
                    >
                      {maskUseGrid3 ? (
                        <div
                          style={{
                            width: '100%',
                            height: '100%',
                            display: 'flex',
                            flexDirection: layout.isPortrait ? 'column' : 'row',
                            gap: maskTileGap,
                            padding: maskTileGap,
                            boxSizing: 'border-box',
                          }}
                        >
                          {layout.isPortrait ? (
                            <>
                              {renderMaskTile(segWideFaces[0], 0, {
                                flex: 1.05,
                                width: '100%',
                                borderRadius: Math.round(layout.baseUnit * 0.016),
                              })}
                              <div style={{ flex: 1, width: '100%', display: 'flex', flexDirection: 'row', gap: maskTileGap }}>
                                {renderMaskTile(segWideFaces[1], 1, { flex: 1, height: '100%', borderRadius: Math.round(layout.baseUnit * 0.016) }, 1.0)}
                                {renderMaskTile(segWideFaces[2], 2, { flex: 1, height: '100%', borderRadius: Math.round(layout.baseUnit * 0.016) }, 1.0)}
                              </div>
                            </>
                          ) : (
                            segWideFaces.slice(0, 3).map((face, panelIdx) =>
                              renderMaskTile(face, panelIdx, { flex: 1, height: '100%', borderRadius: Math.round(layout.baseUnit * 0.016) }),
                            )
                          )}
                        </div>
                      ) : maskUseGrid2 ? (
                        <div
                          style={{
                            width: '100%',
                            height: '100%',
                            display: 'flex',
                            flexDirection: layout.isPortrait ? 'column' : 'row',
                            gap: maskTileGap,
                            padding: maskTileGap,
                            boxSizing: 'border-box',
                          }}
                        >
                          {segWideFaces.slice(0, 2).map((face, panelIdx) =>
                            renderMaskTile(face, panelIdx, {
                              flex: 1,
                              width: layout.isPortrait ? '100%' : undefined,
                              height: layout.isPortrait ? undefined : '100%',
                              borderRadius: Math.round(layout.baseUnit * 0.016),
                            }),
                          )}
                        </div>
                      ) : maskUseContain ? (
                        <div
                          style={{
                            position: 'absolute',
                            inset: 0,
                            display: 'flex',
                            alignItems: 'center',
                            justifyContent: 'center',
                            paddingLeft: Math.round(layout.baseUnit * 0.02),
                            paddingRight: Math.round(layout.baseUnit * 0.02),
                            boxSizing: 'border-box',
                          }}
                        >
                          {maskHasSpeedRamp ? (
                            <SpeedRampVideoFrame
                              item={item}
                              fps={fps}
                              srcUrl={maskSrcUrl}
                              transparent
                              style={{
                                width: '100%',
                                height: 'auto',
                                maxHeight: '100%',
                                display: 'block',
                                objectFit: 'contain',
                                objectPosition: '50% 50%',
                                ...(combinedVideoFilter ? { filter: combinedVideoFilter } : {}),
                              }}
                            />
                          ) : (
                            <OffthreadVideo
                              src={maskSrcUrl}
                              trimBefore={item.trimBeforeFrames}
                              playbackRate={item.playbackRate}
                              volume={0}
                              muted
                              transparent
                              style={{
                                width: '100%',
                                height: 'auto',
                                maxHeight: '100%',
                                display: 'block',
                                objectFit: 'contain',
                                objectPosition: '50% 50%',
                                ...(combinedVideoFilter ? { filter: combinedVideoFilter } : {}),
                              }}
                            />
                          )}
                        </div>
                      ) : maskHasSpeedRamp ? (
                        <SpeedRampVideoFrame
                          item={item}
                          fps={fps}
                          srcUrl={maskSrcUrl}
                          transparent
                          style={{
                            width: '100%',
                            height: '100%',
                            objectFit: segObjectFit,
                            objectPosition: segObjectPosition,
                            ...(combinedVideoFilter ? { filter: combinedVideoFilter } : {}),
                          }}
                        />
                      ) : (
                        <OffthreadVideo
                          src={maskSrcUrl}
                          trimBefore={item.trimBeforeFrames}
                          playbackRate={item.playbackRate}
                          volume={0}
                          muted
                          transparent
                          style={{
                            width: '100%',
                            height: '100%',
                            objectFit: segObjectFit,
                            objectPosition: segObjectPosition,
                            ...(combinedVideoFilter ? { filter: combinedVideoFilter } : {}),
                          }}
                        />
                      )}
                    </AbsoluteFill>
                  </Sequence>
                );
              })
            : null;
          if (videoFxState.freezeFrame !== null) {
            return (
              <>
                <Freeze frame={videoFxState.freezeFrame}>{footageNodes}</Freeze>
                {behindTitleNodes}
                {foregroundMaskNodes ? (
                  <Freeze frame={videoFxState.freezeFrame}>{foregroundMaskNodes}</Freeze>
                ) : null}
              </>
            );
          }
          return (
            <>
              {footageNodes}
              {behindTitleNodes}
              {foregroundMaskNodes}
            </>
          );
        })()}
      </AbsoluteFill>

      {tintHex && tintOpacity > 0.005 ? (
        <AbsoluteFill
          style={{
            backgroundColor: tintHex,
            opacity: tintOpacity,
            pointerEvents: 'none',
          }}
        />
      ) : null}

      <AbsoluteFill
        style={{
          background: 'linear-gradient(to bottom, rgba(5, 7, 13, 0.14), rgba(5, 7, 13, 0.62))',
          pointerEvents: 'none',
        }}
      />

      {gradeVignette > 0.01 ? (
        <AbsoluteFill
          style={{
            background: `radial-gradient(circle at center, transparent 42%, rgba(0, 0, 0, ${gradeVignette.toFixed(2)}) 100%)`,
            pointerEvents: 'none',
          }}
        />
      ) : null}

      {showLetterbox ? (
        <>
          <div
            style={{
              position: 'absolute',
              top: 0,
              left: 0,
              right: 0,
              height: '8%',
              backgroundColor: '#000000',
              pointerEvents: 'none',
            }}
          />
          <div
            style={{
              position: 'absolute',
              bottom: 0,
              left: 0,
              right: 0,
              height: '8%',
              backgroundColor: '#000000',
              pointerEvents: 'none',
            }}
          />
        </>
      ) : null}

      {showZoomFlash ? (
        <AbsoluteFill
          style={{
            backgroundColor: 'rgba(255, 255, 255, 0.34)',
            pointerEvents: 'none',
          }}
        />
      ) : null}

      {/* Layer 2 — Full-Screen Cutaway Motion Scenes (voice audio continues uninterrupted) */}
      {cutaways.map((scene, idx) => {
        const fromF = Math.max(0, Math.round(scene.fromSec * fps));
        const durF = Math.max(6, Math.round(scene.durationSec * fps));
        return (
          <Sequence
            key={scene.id || `cutaway-${idx}`}
            from={fromF}
            durationInFrames={durF}
          >
            <CutawaySceneOverlay
              scene={scene}
              durationInFrames={durF}
              layout={layout}
              accentHex={accentHex}
              secondaryHex={secondaryHex}
              fontFamily={resolvedFontFamily}
              backdropStyle={profile.backdropStyle}
              damping={profile.springConfig.damping}
              stiffness={profile.springConfig.stiffness}
              mass={profile.springConfig.mass}
              customCutaways={customCutaways}
              surfacePalette={surfacePalette}
            />
          </Sequence>
        );
      })}

      {/* Layer 3 — Optical Hero FX, Time-Ranged Video FX, Beat FX & Dynamic Kinetic Overlays */}
      <OpticalFxOverlay fxState={videoFxState} width={width} height={height} />
      {videoEffects.map((eff, idx) => {
        const fromF = Math.max(0, Math.round(eff.fromSec * fps));
        const durF = Math.max(2, Math.round(eff.durationSec * fps));
        return (
          <Sequence
            key={eff.id || `vfx-${idx}`}
            from={fromF}
            durationInFrames={durF}
          >
            <VideoEffectOverlay
              effect={eff}
              durationInFrames={durF}
              layout={layout}
              accentHex={accentHex}
              secondaryHex={secondaryHex}
              fontFamily={resolvedFontFamily}
            />
          </Sequence>
        );
      })}

      {hasIntroHook && introHook && introDurationFrames > 0 ? (
        <Sequence from={0} durationInFrames={introDurationFrames}>
          <IntroHookOverlay
            hook={introHook}
            durationInFrames={introDurationFrames}
            layout={layout}
            accentHex={accentHex}
            secondaryHex={secondaryHex}
            fontFamily={resolvedFontFamily}
            damping={profile.springConfig.damping}
            stiffness={profile.springConfig.stiffness}
            mass={profile.springConfig.mass}
            surfacePalette={surfacePalette}
          />
        </Sequence>
      ) : null}

      {beatEffects.map((eff, idx) => {
        const fromF = Math.max(0, Math.round(eff.fromSec * fps));
        const durF = Math.max(2, Math.round(eff.durationSec * fps));
        return (
          <Sequence
            key={eff.id || `beat-${idx}`}
            from={fromF}
            durationInFrames={durF}
          >
            <BeatEffectOverlay
              effect={eff}
              durationInFrames={durF}
              accentHex={accentHex}
            />
          </Sequence>
        );
      })}

      {frontKineticTitles.map((kt, idx) => {
        const fromF = Math.max(0, Math.round(kt.fromSec * fps));
        const durF = Math.max(6, Math.round(kt.durationSec * fps));
        return (
          <Sequence
            key={kt.id || `kt-${idx}`}
            from={fromF}
            durationInFrames={durF}
          >
            <KineticTitleOverlay
              title={kt}
              durationInFrames={durF}
              layout={layout}
              accentHex={accentHex}
              secondaryHex={secondaryHex}
              fontFamily={resolvedFontFamily}
              damping={profile.springConfig.damping}
              stiffness={profile.springConfig.stiffness}
              mass={profile.springConfig.mass}
              surfacePalette={surfacePalette}
            />
          </Sequence>
        );
      })}

      {annotations.length > 0 ? (
        <AbsoluteFill
          style={{
            transform: buildCameraTransform(camera),
            transformOrigin: 'center center',
            pointerEvents: 'none',
          }}
        >
          {annotations.map((annotation, idx) => {
            const fromF = Math.max(0, Math.round(annotation.fromSec * fps));
            const durF = Math.max(4, Math.round(annotation.durationSec * fps));
            return (
              <Sequence
                key={annotation.id || `ann-${idx}`}
                from={fromF}
                durationInFrames={durF}
              >
                <AbsoluteFill style={{ pointerEvents: 'none' }}>
                  <RoughAnnotationOverlay
                    annotation={annotation}
                    index={idx}
                    durationInFrames={durF}
                    canvasWidth={width}
                    canvasHeight={height}
                    baseUnit={layout.baseUnit}
                    accentHex={accentHex}
                    fontFamily={fontFamily}
                    surfacePalette={surfacePalette}
                  />
                </AbsoluteFill>
              </Sequence>
            );
          })}
        </AbsoluteFill>
      ) : null}

      {stickers.map((sticker, idx) => {
        const fromF = Math.max(0, Math.round(sticker.fromSec * fps));
        const durF = Math.max(4, Math.round(sticker.durationSec * fps));
        return (
          <Sequence
            key={sticker.id || `sticker-${idx}`}
            from={fromF}
            durationInFrames={durF}
          >
            <AbsoluteFill style={{ pointerEvents: 'none' }}>
              <LottieOrPresetStickerOverlay
                sticker={sticker}
                durationInFrames={durF}
                canvasWidth={width}
                canvasHeight={height}
                baseUnit={layout.baseUnit}
                accentHex={accentHex}
                secondaryHex={secondaryHex}
                fontFamily={fontFamily}
                damping={profile.springConfig.damping}
                stiffness={profile.springConfig.stiffness}
                mass={profile.springConfig.mass}
                surfacePalette={surfacePalette}
              />
            </AbsoluteFill>
          </Sequence>
        );
      })}

      {callouts.map((callout, idx) => {
        const fromF = Math.max(0, Math.round(callout.fromSec * fps));
        const durF = Math.max(4, Math.round(callout.durationSec * fps));
        const justify =
          callout.position === 'top'
            ? 'flex-start'
            : callout.position === 'bottom'
              ? 'flex-end'
              : 'center';
        return (
          <Sequence
            key={callout.id || `callout-${idx}`}
            from={fromF}
            durationInFrames={durF}
          >
            <AbsoluteFill
              style={{
                ...stageStyle,
                justifyContent: justify,
                pointerEvents: 'none',
              }}
            >
              <CalloutCard
                callout={callout}
                durationInFrames={durF}
                accentHex={accentHex}
                maxWidth={layout.contentMaxWidth}
                baseUnit={layout.baseUnit}
                fontFamily={fontFamily}
                damping={profile.springConfig.damping}
                stiffness={profile.springConfig.stiffness}
                mass={profile.springConfig.mass}
                surfacePalette={surfacePalette}
              />
            </AbsoluteFill>
          </Sequence>
        );
      })}

      {effectiveProgressBar ? (
        <ClipProgressBar
          frame={frame}
          totalFrames={totalFrames}
          accentHex={accentHex}
          secondaryHex={secondaryHex}
          paddingTop={layout.safeTop}
          paddingLeft={layout.paddingLeft}
          paddingRight={layout.paddingRight}
        />
      ) : null}

      {/* Layer 4 — Adaptive Per-Genre Caption Styles & Multi-Camera Seam Placement */}
      {activePage ? (() => {
        const capStyle = profile.captionStyle ?? 'edu-pill';
        const explicitCaptionHighlight = effectiveDirectorOverride?.captionHighlightHex?.trim();
        const activeColor = explicitCaptionHighlight || secondaryHex?.trim() || profile.captionHighlightHex;
        const isGridSeamMode =
          layout.isPortrait && (activeUseGrid2 || activeUseGrid3);
        const gridSeamTopPct = activeUseGrid3 ? '51.2%' : '50%';
        const showBottomScrim =
          !isGridSeamMode &&
          !activeUseBrandedContain &&
          (capStyle === 'meme-pop' || capStyle === 'podcast-highlight');
        const effectiveCaptionBottom =
          layout.isPortrait && activeUseBrandedContain
            ? Math.max(layout.captionBottom, Math.round(height * 0.145))
            : layout.captionBottom;
        const containerStyle: React.CSSProperties =
          isGridSeamMode
            ? {
                maxWidth: Math.min(layout.contentMaxWidth, Math.round(width * 0.9)),
                backgroundColor: surfacePalette.captionBg,
                border: `1.5px solid ${surfacePalette.captionBorder}`,
                borderRadius: Math.max(12, Math.round(layout.captionRadius * 0.9)),
                padding: `${Math.max(8, Math.round(layout.captionPaddingY * 0.8))}px ${Math.round(layout.captionPaddingX * 1.05)}px`,
                boxShadow: '0 8px 24px rgba(0, 0, 0, 0.5)',
              }
            : capStyle === 'meme-pop'
              ? {
                  maxWidth: layout.contentMaxWidth,
                  backgroundColor: surfacePalette.isLight ? 'rgba(255, 255, 255, 0.72)' : 'rgba(9, 13, 24, 0.52)',
                  border: `1px solid ${surfacePalette.captionBorder}`,
                  borderRadius: Math.max(12, Math.round(layout.captionRadius * 0.85)),
                  padding: `${Math.round(layout.captionPaddingY * 0.65)}px ${Math.round(layout.captionPaddingX * 0.9)}px`,
                }
              : capStyle === 'news-bar'
                ? {
                    width: '100%',
                    maxWidth: layout.contentMaxWidth,
                    backgroundColor: surfacePalette.cardBg,
                    borderTop: `1px solid ${surfacePalette.cardBorder}`,
                    borderRight: `1px solid ${surfacePalette.cardBorder}`,
                    borderBottom: `1px solid ${surfacePalette.cardBorder}`,
                    borderLeft: `6px solid ${accentHex}`,
                    borderRadius: 6,
                    padding: `${layout.captionPaddingY}px ${Math.round(layout.captionPaddingX * 1.15)}px`,
                  }
                : capStyle === 'cinematic-minimal'
                  ? {
                      maxWidth: layout.contentMaxWidth,
                      backgroundColor: surfacePalette.captionBg,
                      border: 'none',
                      borderBottom: `1.5px solid ${activeColor}66`,
                      borderRadius: 4,
                      padding: `${Math.round(layout.captionPaddingY * 0.85)}px ${Math.round(layout.captionPaddingX * 1.25)}px`,
                    }
                  : capStyle === 'poster-editorial'
                    ? {
                        maxWidth: layout.contentMaxWidth,
                        backgroundColor: surfacePalette.isLight ? 'rgba(244, 241, 234, 0.94)' : 'rgba(10, 10, 10, 0.92)',
                        borderTop: `3px solid ${accentHex}`,
                        borderBottom: `1.5px solid ${surfacePalette.isLight ? '#0a0a0a' : '#f4f1ea'}`,
                        borderLeft: 'none',
                        borderRight: 'none',
                        borderRadius: 0,
                        padding: `${Math.round(layout.captionPaddingY * 0.8)}px ${Math.round(layout.captionPaddingX * 1.2)}px`,
                      }
                    : capStyle === 'saas-mixed'
                      ? {
                          maxWidth: layout.contentMaxWidth,
                          backgroundColor: surfacePalette.isLight ? 'rgba(255, 255, 255, 0.88)' : 'rgba(7, 10, 9, 0.86)',
                          border: `1.5px solid ${surfacePalette.isLight ? 'rgba(15, 23, 42, 0.14)' : 'rgba(255, 255, 255, 0.18)'}`,
                          borderRadius: Math.max(12, layout.captionRadius),
                          padding: `${Math.round(layout.captionPaddingY * 0.85)}px ${Math.round(layout.captionPaddingX * 1.2)}px`,
                        }
                      : {
                          maxWidth: layout.contentMaxWidth,
                          backgroundColor: surfacePalette.captionBg,
                          borderRadius: layout.captionRadius,
                          padding: `${layout.captionPaddingY}px ${layout.captionPaddingX}px`,
                          border:
                            capStyle === 'edu-pill'
                              ? `2px solid ${accentHex}aa`
                              : `1.5px solid ${surfacePalette.captionBorder}`,
                        };

        return (
          <>
            {showBottomScrim ? (
              <div
                style={{
                  position: 'absolute',
                  left: 0,
                  right: 0,
                  bottom: 0,
                  height: layout.isPortrait ? '34%' : '26%',
                  background:
                    'linear-gradient(to top, rgba(5, 7, 13, 0.72) 0%, rgba(5, 7, 13, 0) 100%)',
                  pointerEvents: 'none',
                }}
              />
            ) : null}
            <div
              style={{
                position: 'absolute',
                left: layout.paddingLeft,
                right: layout.paddingRight,
                ...(isGridSeamMode
                  ? {
                      top: gridSeamTopPct,
                      transform: 'translateY(-50%)',
                    }
                  : {
                      bottom: effectiveCaptionBottom,
                    }),
                display: 'flex',
                justifyContent: 'center',
                pointerEvents: 'none',
                fontFamily: resolvedFontFamily,
              }}
            >
              <div
                style={{
                  ...containerStyle,
                  display: 'flex',
                  flexWrap: 'wrap',
                  justifyContent: capStyle === 'news-bar' && !isGridSeamMode ? 'flex-start' : 'center',
                  alignItems: 'center',
                  gap: layout.captionGap,
                  textAlign: capStyle === 'news-bar' && !isGridSeamMode ? 'left' : 'center',
                }}
              >
              {activePage.tokens.map((tok, tIdx) => {
                const nextTok = activePage.tokens[tIdx + 1];
                const tokEndMs =
                  nextTok && nextTok.fromMs > tok.fromMs
                    ? Math.min(tok.toMs, nextTok.fromMs)
                    : tok.toMs;
                const isActive = nextTok
                  ? captionTimeMs >= tok.fromMs && captionTimeMs < tokEndMs
                  : captionTimeMs >= tok.fromMs && captionTimeMs <= tokEndMs;
                const rawText = tok.text.trim();
                if (!rawText) return null;
                const isPosterEditorial = capStyle === 'poster-editorial';
                const isSaasMixed = capStyle === 'saas-mixed';
                const displayText =
                  profile.captionUppercase || capStyle === 'meme-pop' || (isPosterEditorial && !isActive)
                    ? rawText.toUpperCase()
                    : rawText;
                const fontSize = Math.round(layout.captionFontSize);
                const memeTilt =
                  capStyle === 'meme-pop' && isActive
                    ? ` rotate(${tIdx % 2 === 0 ? -3 : 3}deg)`
                    : '';
                const eduPillHighlight = capStyle === 'edu-pill' && isActive;
                const podcastBar = capStyle === 'podcast-highlight' && isActive;
                const tokenColor = eduPillHighlight
                  ? getReadableTextColor(activeColor, '#05070d', '#f8fafc')
                  : isActive
                    ? activeColor
                    : capStyle === 'cinematic-minimal'
                      ? surfacePalette.captionInactiveText
                      : surfacePalette.textPrimary;
                const strokeHex = getReadableTextColor(tokenColor, '#000000', '#ffffff');
                return (
                  <span
                    key={`${activePage.startMs}-${tIdx}`}
                    style={{
                      display: 'inline-block',
                      fontFamily: isSaasMixed && isActive ? serifItalicFontFamily : resolvedFontFamily,
                      fontStyle: isSaasMixed && isActive ? 'italic' : 'normal',
                      fontSize,
                      fontWeight: isPosterEditorial
                        ? isActive
                          ? 900
                          : 700
                        : isSaasMixed && isActive
                          ? 700
                          : profile.captionFontWeight,
                      letterSpacing: isPosterEditorial
                        ? isActive
                          ? '-0.03em'
                          : '0.14em'
                        : isSaasMixed && isActive
                          ? '0em'
                          : profile.captionLetterSpacing,
                      lineHeight: 1.15,
                      color: tokenColor,
                      backgroundColor: eduPillHighlight ? activeColor : 'transparent',
                      padding: eduPillHighlight ? '2px 10px' : '0px',
                      borderRadius: eduPillHighlight ? 8 : 0,
                      borderBottom: podcastBar
                        ? `4px solid ${activeColor}`
                        : isPosterEditorial && isActive
                          ? `3px solid ${activeColor}`
                          : 'none',
                      transform: `scale(${isActive ? profile.captionActiveScale : 1})${memeTilt}`,
                      transformOrigin: 'center center',
                      textShadow:
                        capStyle === 'meme-pop' || profile.captionStroke
                          ? `3px 0 0 ${strokeHex}, -3px 0 0 ${strokeHex}, 0 3px 0 ${strokeHex}, 0 -3px 0 ${strokeHex}, 3px 3px 0 ${strokeHex}, -3px 3px 0 ${strokeHex}, 3px -3px 0 ${strokeHex}, -3px -3px 0 ${strokeHex}`
                          : 'none',
                    }}
                  >
                    {displayText}
                  </span>
                );
              })}
            </div>
          </div>
          </>
        );
      })() : null}

      {!muted && safeSfxVol > 0
        ? sfxEvents.map((ev, idx) => {
            if (!ev.src || !ev.src.trim()) return null;
            const fromF = Math.max(0, Math.round(ev.fromSec * fps));
            const durF = Math.max(
              4,
              Math.round((ev.durationSec ?? 1.2) * fps),
            );
            const evBaseVol = Math.max(
              0,
              Math.min(1, (ev.volume ?? 0.85) * safeSfxVol),
            );
            return (
              <Sequence
                key={ev.id || `sfx-${idx}`}
                from={fromF}
                durationInFrames={durF}
                premountFor={Math.round(fps)}
              >
                <Audio
                  src={resolveEdlMediaSrc(ev.src)}
                  volume={(f) => {
                    const fadeIn = interpolate(f, [0, 1], [0.2, 1], {
                      extrapolateLeft: 'clamp',
                      extrapolateRight: 'clamp',
                    });
                    const fadeOut = interpolate(
                      f,
                      [Math.max(1, durF - 3), durF],
                      [1, 0],
                      { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
                    );
                    return evBaseVol * fadeIn * fadeOut;
                  }}
                />
              </Sequence>
            );
          })
        : null}
      {!muted && hasAnyAudioOverlap && !videoFxState.isFrozen
        ? timeline.map((item) => {
            const seg = item.segment;
            // Skip constant-rate audio on ramped segments to prevent audio/video drift;
            // use FFmpeg cut_clip(speedFactor=...) for pitch-preserved ramped speech.
            if (seg.muted || isDynamicSpeedRampSegment(seg)) return null;
            const win = resolveSegmentAudioWindow(item, fps, contentFrames);
            const segBaseVol = Math.max(0, Math.min(1, (seg.volume ?? 1) * safeMasterVol));
            if (segBaseVol <= 0.001) return null;
            const audioMediaPath =
              useProxy && seg.proxyPath && seg.proxyPath.trim().length > 0
                ? seg.proxyPath
                : seg.sourcePath;
            return (
              <Sequence
                key={`${seg.id || `seg-${item.index}`}-jl-audio`}
                from={win.fromFrame}
                durationInFrames={win.durationInFrames}
                premountFor={Math.round(fps)}
              >
                <Audio
                  src={resolveEdlMediaSrc(audioMediaPath)}
                  trimBefore={win.trimBeforeFrames}
                  playbackRate={item.playbackRate}
                  volume={(f) => {
                    const fadeInFrames = Math.max(2, win.preRollFrames || 3);
                    const fadeOutFrames = Math.max(2, win.postRollFrames || 3);
                    const fadeIn = interpolate(f, [0, fadeInFrames], [0, 1], {
                      extrapolateLeft: 'clamp',
                      extrapolateRight: 'clamp',
                    });
                    const fadeOut = interpolate(
                      f,
                      [Math.max(1, win.durationInFrames - fadeOutFrames), win.durationInFrames],
                      [1, 0],
                      { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
                    );
                    return segBaseVol * fadeIn * fadeOut;
                  }}
                />
              </Sequence>
            );
          })
        : null}
      {/* Layer 5 — Adaptive Official AI Outro CTA Card */}
      {outroTiming.enabled && clip.outroCta ? (
        <Sequence
          from={outroTiming.fromFrame}
          durationInFrames={outroTiming.durationInFrames}
        >
          <OutroCtaOverlay
            outro={clip.outroCta}
            durationInFrames={outroTiming.durationInFrames}
            layout={layout}
            accentHex={accentHex}
            secondaryHex={secondaryHex}
            fontFamily={resolvedFontFamily}
            backdropStyle={profile.backdropStyle}
            damping={profile.springConfig.damping}
            stiffness={profile.springConfig.stiffness}
            mass={profile.springConfig.mass}
            surfacePalette={surfacePalette}
          />
          {!muted && safeSfxVol > 0 && clip.outroCta.sfxSrc?.trim() ? (
            <Audio
              src={resolveEdlMediaSrc(clip.outroCta.sfxSrc.trim())}
              volume={(f) => {
                const durF = outroTiming.durationInFrames;
                const fadeIn = interpolate(f, [0, 2], [0.2, 1], {
                  extrapolateLeft: 'clamp',
                  extrapolateRight: 'clamp',
                });
                const fadeOut = interpolate(
                  f,
                  [Math.max(2, durF - 5), durF],
                  [1, 0],
                  { extrapolateLeft: 'clamp', extrapolateRight: 'clamp' },
                );
                return Math.max(0, Math.min(1, 0.85 * safeSfxVol)) * fadeIn * fadeOut;
              }}
            />
          ) : null}
        </Sequence>
      ) : null}
    </AbsoluteFill>
  );
};
