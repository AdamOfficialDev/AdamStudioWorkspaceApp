import React, { memo, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { staticFile } from 'remotion';
import { preloadAudio, preloadVideo } from '@remotion/preload';
import { Player, type PlayerRef } from '@remotion/player';
import {
  Activity,
  CheckCircle2,
  Download,
  Film,
  Layers,
  Loader2,
  Moon,
  Palette,
  Pause,
  Play,
  RefreshCw,
  RotateCcw,
  Shield,
  SlidersHorizontal,
  Sparkles,
  Square,
  Sun,
  Type,
  Volume2,
  VolumeX,
} from 'lucide-react';
import {
  ClipSelectorPanel,
  type BatchRenderState,
  type ClipJobStatus,
  type ClipRenderMeta,
} from './components/ClipSelectorPanel';
import {
  DEFAULT_EDL,
  getActiveEdlClip,
  getEdlFps,
  getEdlSegmentTimeline,
  getEdlTotalFrames,
  hasEdlClipProxy,
  sortEdlClipsByHook,
} from './remotion/edl';
import {
  clearPreviewBlobUrl,
  setPreviewBlobUrl,
} from './remotion/GenreOverlays';
import { MainVideo } from './remotion/MainVideo';
import {
  ASPECT_DIMENSIONS,
  DEFAULT_VIDEO_PROPS,
  TOTAL_VIDEO_FRAMES,
  VIDEO_SCENES,
  type AspectPreset,
  type MainVideoProps,
  type SceneMarker,
} from './remotion/types';

type LatestRenderMeta = ClipRenderMeta;

interface RenderJobState {
  status: 'idle' | 'rendering' | 'done' | 'error';
  progress?: number;
  stage?: string;
  message?: string;
  error?: string | null;
  clipId?: string | null;
  latest?: LatestRenderMeta | null;
  output?: LatestRenderMeta | null;
  rendersByClip?: Record<string, LatestRenderMeta>;
}

interface StartRenderResponse extends RenderJobState {
  ok?: boolean;
  started?: boolean;
  alreadyRunning?: boolean;
  job?: RenderJobState;
}

type InspectorTab = 'style' | 'controls' | 'scenes';

const FPS = 30;

const STUDIO_PALETTES = [
  { id: 'indigo-cyan', name: 'Indigo × Cyan', accent: '#6366f1', secondary: '#06b6d4' },
  { id: 'cobalt-violet', name: 'Cobalt × Violet', accent: '#3b82f6', secondary: '#8b5cf6' },
  { id: 'emerald-teal', name: 'Emerald × Teal', accent: '#10b981', secondary: '#14b8a6' },
  { id: 'amber-coral', name: 'Amber × Coral', accent: '#f59e0b', secondary: '#f43f5e' },
] as const;

function formatClock(frames: number, fps = FPS): string {
  const totalSec = Math.max(0, Math.floor(frames / Math.max(1, fps)));
  const mins = Math.floor(totalSec / 60);
  const secs = totalSec % 60;
  return `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
}

function getMarkerIndexForFrame(frame: number, markers: readonly SceneMarker[]): number {
  let idx = 0;
  for (let i = 0; i < markers.length; i += 1) {
    if (frame >= (markers[i]?.from ?? 0)) {
      idx = i;
    }
  }
  return idx;
}

function serializeComparableProps(
  p: Partial<MainVideoProps> | null | undefined,
  edlClipMode = false,
): string {
  const merged = { ...DEFAULT_VIDEO_PROPS, ...(p ?? {}) };
  return JSON.stringify({
    ...(edlClipMode
      ? {}
      : {
          title: merged.title,
          subtitle: merged.subtitle,
          badgeText: merged.badgeText,
          ctaLabel: merged.ctaLabel,
          showWaveform: merged.showWaveform !== false,
        }),
    accentHex: (merged.accentHex || '').toLowerCase(),
    secondaryHex: (merged.secondaryHex || '').toLowerCase(),
    aspect: merged.aspect,
    layoutMode: merged.layoutMode ?? 'standard',
    genreProfile: merged.genreProfile ?? 'education',
    activeClipId: merged.activeClipId ?? '',
    bgmPath: merged.bgmPath,
    bgmVolume: Number(merged.bgmVolume ?? 0.42).toFixed(2),
    sfxVolume: Number(merged.sfxVolume ?? 0.55).toFixed(2),
    voiceoverPath: merged.voiceoverPath,
    voiceoverVolume: Number(merged.voiceoverVolume ?? 0.96).toFixed(2),
    showCaptions: merged.showCaptions !== false,
    muted: Boolean(merged.muted),
  });
}

function triggerFileDownload(meta: LatestRenderMeta) {
  if (typeof document === 'undefined' || !meta.publicUrl) return;
  const link = document.createElement('a');
  link.href = meta.publicUrl;
  link.download = meta.fileName || 'video.mp4';
  document.body.appendChild(link);
  link.click();
  document.body.removeChild(link);
}

const ThemeToggleButton = memo(function ThemeToggleButton() {
  const [isDark, setIsDark] = useState<boolean>(() => {
    if (typeof document === 'undefined') return true;
    const attr = document.documentElement.getAttribute('data-theme');
    if (attr === 'dark') return true;
    if (attr === 'light') return false;
    return window.matchMedia?.('(prefers-color-scheme: dark)').matches ?? true;
  });

  const handleToggle = useCallback(() => {
    const nextDark = !isDark;
    const mode = nextDark ? 'dark' : 'light';
    const root = document.documentElement;
    root.classList.toggle('dark', nextDark);
    root.classList.toggle('light', !nextDark);
    root.setAttribute('data-theme', mode);
    root.style.colorScheme = mode;
    try {
      localStorage.setItem('theme', mode);
    } catch {
      // Ignore private browsing storage restriction
    }
    setIsDark(nextDark);
  }, [isDark]);

  return (
    <button
      type="button"
      onClick={handleToggle}
      aria-label={isDark ? 'Aktifkan Light Mode' : 'Aktifkan Dark Mode'}
      title={isDark ? 'Switch ke Light Mode' : 'Switch ke Dark Mode'}
      className="min-h-[44px] min-w-[44px] px-3 rounded-xl border border-[var(--border)] bg-[var(--surface-elevated)] hover:bg-[var(--surface-subtle)] text-[var(--ink)] flex items-center justify-center gap-1.5 text-xs font-semibold active:scale-[0.98]"
    >
      {isDark ? <Sun className="w-4 h-4" /> : <Moon className="w-4 h-4" />}
      <span className="hidden sm:inline">{isDark ? 'Light' : 'Dark'}</span>
    </button>
  );
});

const StudioPlayerCanvas = memo(function StudioPlayerCanvas({
  playerRef,
  inputProps,
  durationInFrames,
  fps,
  width,
  height,
}: {
  playerRef: React.RefObject<PlayerRef>;
  inputProps: MainVideoProps;
  durationInFrames: number;
  fps: number;
  width: number;
  height: number;
}) {
  return (
    <Player
      ref={playerRef}
      component={MainVideo}
      inputProps={inputProps}
      durationInFrames={Math.max(1, durationInFrames)}
      compositionWidth={width}
      compositionHeight={height}
      fps={Math.max(1, fps)}
      controls
      loop
      numberOfSharedAudioTags={6}
      style={{ width: '100%', height: '100%' }}
    />
  );
});

const PlaybackControlsAndScenes = memo(function PlaybackControlsAndScenes({
  playerRef,
  durationInFrames,
  fps,
  markers,
  accentHex,
  secondaryHex,
}: {
  playerRef: React.RefObject<PlayerRef>;
  durationInFrames: number;
  fps: number;
  markers: readonly SceneMarker[];
  accentHex: string;
  secondaryHex: string;
}) {
  const safeDuration = Math.max(1, durationInFrames);
  const safeFps = Math.max(1, fps);
  const [isPlaying, setIsPlaying] = useState(false);
  const [activeSceneIdx, setActiveSceneIdx] = useState(0);
  const activeSceneIdxRef = useRef(0);
  const timeReadoutRef = useRef<HTMLDivElement>(null);
  const frameReadoutRef = useRef<HTMLDivElement>(null);
  const progressBarRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    let cleanup: (() => void) | null = null;
    let rafHandle = 0;
    activeSceneIdxRef.current = 0;
    setActiveSceneIdx(0);

    const bindPlayer = () => {
      const player = playerRef.current;
      if (!player) {
        rafHandle = window.requestAnimationFrame(bindPlayer);
        return;
      }

      const syncTelemetry = (frameValue: number) => {
        const clamped = Math.max(0, Math.min(safeDuration, Math.round(frameValue)));
        if (timeReadoutRef.current) {
          timeReadoutRef.current.textContent = `${formatClock(clamped, safeFps)} / ${formatClock(safeDuration, safeFps)}`;
        }
        if (frameReadoutRef.current) {
          frameReadoutRef.current.textContent = `F ${String(clamped).padStart(3, '0')}/${safeDuration}`;
        }
        if (progressBarRef.current) {
          const ratio = Math.min(1, Math.max(0, clamped / Math.max(1, safeDuration)));
          progressBarRef.current.style.transform = `scaleX(${ratio})`;
        }
        const nextScene = getMarkerIndexForFrame(clamped, markers);
        if (nextScene !== activeSceneIdxRef.current) {
          activeSceneIdxRef.current = nextScene;
          setActiveSceneIdx(nextScene);
        }
      };

      const onFrameUpdate = (e: { detail?: { frame?: number } }) => {
        const f = typeof e?.detail?.frame === 'number' ? e.detail.frame : (player.getCurrentFrame() ?? 0);
        syncTelemetry(f);
      };
      const onPlay = () => setIsPlaying(true);
      const onPause = () => setIsPlaying(false);

      player.addEventListener('frameupdate', onFrameUpdate as never);
      player.addEventListener('play', onPlay as never);
      player.addEventListener('pause', onPause as never);

      syncTelemetry(player.getCurrentFrame() ?? 0);
      setIsPlaying(player.isPlaying());

      cleanup = () => {
        player.removeEventListener('frameupdate', onFrameUpdate as never);
        player.removeEventListener('play', onPlay as never);
        player.removeEventListener('pause', onPause as never);
      };
    };

    bindPlayer();
    return () => {
      if (rafHandle) window.cancelAnimationFrame(rafHandle);
      cleanup?.();
    };
  }, [playerRef, safeDuration, safeFps, markers]);

  const togglePlay = useCallback(() => {
    const player = playerRef.current;
    if (!player) return;
    if (player.isPlaying()) {
      player.pause();
      setIsPlaying(false);
    } else {
      player.play();
      setIsPlaying(true);
    }
  }, [playerRef]);

  const handleScrub = useCallback(
    (e: React.MouseEvent<HTMLButtonElement>) => {
      const player = playerRef.current;
      if (!player) return;
      const rect = e.currentTarget.getBoundingClientRect();
      const ratio = Math.min(1, Math.max(0, (e.clientX - rect.left) / Math.max(1, rect.width)));
      player.seekTo(Math.round(ratio * Math.max(1, safeDuration - 1)));
    },
    [playerRef, safeDuration],
  );

  const gradientBg = useMemo(
    () => `linear-gradient(135deg, ${accentHex}, ${secondaryHex})`,
    [accentHex, secondaryHex],
  );

  return (
    <div className="w-full flex flex-col gap-2.5">
      <div className="flex items-center gap-2.5">
        <button
          type="button"
          onClick={togglePlay}
          aria-label={isPlaying ? 'Pause video' : 'Play video'}
          style={{ background: gradientBg }}
          className="min-h-[44px] px-4 rounded-xl text-white text-xs font-semibold flex items-center gap-1.5 shrink-0 shadow-sm active:scale-[0.98]"
        >
          {isPlaying ? <Pause className="w-3.5 h-3.5" /> : <Play className="w-3.5 h-3.5" />}
          <span>{isPlaying ? 'Pause' : 'Play'}</span>
        </button>

        <button
          type="button"
          onClick={handleScrub}
          aria-label="Timeline video"
          className="flex-1 min-h-[44px] flex items-center px-1 group cursor-pointer"
        >
          <div className="w-full h-2 rounded-full bg-[var(--surface-subtle)] overflow-hidden relative">
            <div
              ref={progressBarRef}
              style={{
                background: gradientBg,
                transform: 'scaleX(0)',
                transformOrigin: 'left center',
              }}
              className="absolute inset-0 rounded-full will-change-transform"
            />
          </div>
        </button>

        <div className="shrink-0 text-right font-mono tabular-nums leading-tight">
          <div ref={timeReadoutRef} className="text-[11px] font-semibold text-[var(--ink)]">
            00:00 / {formatClock(safeDuration, safeFps)}
          </div>
          <div ref={frameReadoutRef} className="text-[10px] text-[var(--ink-muted)]">
            F 000/{safeDuration}
          </div>
        </div>
      </div>

      <div className="studio-no-scrollbar flex items-center gap-1.5 overflow-x-auto pb-0.5 snap-x">
        {markers.map((sc, idx) => {
          const isCurrent = idx === activeSceneIdx;
          return (
            <button
              key={`${sc.name}-${sc.from}`}
              type="button"
              onClick={() => playerRef.current?.seekTo(sc.from ?? 0)}
              style={isCurrent ? { borderColor: accentHex } : undefined}
              className={`snap-start shrink-0 min-h-[44px] sm:min-h-[38px] px-3 rounded-xl border text-xs font-medium flex items-center gap-1.5 active:scale-[0.98] ${
                isCurrent
                  ? 'bg-[var(--surface-elevated)] text-[var(--ink)] font-semibold'
                  : 'bg-[var(--surface)] border-[var(--border)] text-[var(--ink-muted)] hover:text-[var(--ink)]'
              }`}
            >
              <span
                className="w-2 h-2 rounded-full shrink-0"
                style={{
                  background: isCurrent ? gradientBg : 'var(--border)',
                }}
              />
              <span>{sc.name}</span>
              <span className="font-mono text-[10px] opacity-70">{sc.from ?? 0}f</span>
            </button>
          );
        })}
      </div>
    </div>
  );
});

export default function App() {
  const playerRef = useRef<PlayerRef>(null);
  const pollTimeoutRef = useRef<number | null>(null);
  const mountedRef = useRef(true);
  const batchCancelRef = useRef(false);
  const resolvePendingPollRef = useRef<((job: RenderJobState) => void) | null>(null);

  const edlClips = useMemo(() => sortEdlClipsByHook(DEFAULT_EDL.clips), []);
  const hasEdlClips = edlClips.length > 0;
  const initialClip = useMemo(
    () => (hasEdlClips ? (getActiveEdlClip(DEFAULT_EDL) ?? edlClips[0] ?? null) : null),
    [hasEdlClips, edlClips],
  );

  const [aspect, setAspect] = useState<AspectPreset>(
    initialClip?.aspect ?? DEFAULT_VIDEO_PROPS.aspect ?? '9:16',
  );
  const [safeZone, setSafeZone] = useState(
    (initialClip?.layoutMode ?? DEFAULT_VIDEO_PROPS.layoutMode) === 'social',
  );
  const [muted, setMuted] = useState(Boolean(DEFAULT_VIDEO_PROPS.muted));
  const [activeTab, setActiveTab] = useState<InspectorTab>('style');
  const [activeClipId, setActiveClipId] = useState<string | null>(() => initialClip?.id ?? null);
  const [useProxy, setUseProxy] = useState<boolean>(() => hasEdlClipProxy(initialClip));
  const [selectedClipIds, setSelectedClipIds] = useState<string[]>(() => edlClips.map((c) => c.id));
  const [editableProps, setEditableProps] = useState<MainVideoProps>(() => ({
    ...DEFAULT_VIDEO_PROPS,
    ...(initialClip?.genreProfile ? { genreProfile: initialClip.genreProfile } : {}),
    ...(initialClip?.layoutMode ? { layoutMode: initialClip.layoutMode } : {}),
  }));
  const [latestRender, setLatestRender] = useState<LatestRenderMeta | null>(null);
  const [rendersByClip, setRendersByClip] = useState<Record<string, LatestRenderMeta>>({});
  const [clipJobStatuses, setClipJobStatuses] = useState<Record<string, ClipJobStatus>>({});
  const [batchState, setBatchState] = useState<BatchRenderState>({
    active: false,
    total: 0,
    completed: 0,
    failed: 0,
    currentIndex: 0,
    currentClipId: null,
    summary: null,
  });
  const [audioReady, setAudioReady] = useState(false);
  const [videoCacheStatus, setVideoCacheStatus] = useState<'idle' | 'caching' | 'ram' | 'stream'>('idle');
  const [renderJob, setRenderJob] = useState<RenderJobState>({ status: 'idle' });

  const activeClip = useMemo(
    () =>
      hasEdlClips
        ? (getActiveEdlClip(DEFAULT_EDL, activeClipId ?? undefined) ?? edlClips[0] ?? null)
        : null,
    [hasEdlClips, activeClipId, edlClips],
  );
  const activeClipHasProxy = useMemo(() => hasEdlClipProxy(activeClip), [activeClip]);
  const effectiveFps = hasEdlClips ? getEdlFps(DEFAULT_EDL, FPS) : FPS;
  const effectiveDurationFrames = useMemo(
    () =>
      hasEdlClips && activeClip
        ? getEdlTotalFrames(activeClip, effectiveFps, TOTAL_VIDEO_FRAMES)
        : TOTAL_VIDEO_FRAMES,
    [hasEdlClips, activeClip, effectiveFps],
  );
  const timelineMarkers = useMemo<SceneMarker[]>(() => {
    if (!hasEdlClips || !activeClip) return VIDEO_SCENES;
    const segs = getEdlSegmentTimeline(activeClip, effectiveFps);
    if (segs.length === 0) return VIDEO_SCENES;
    return segs.map((item, idx) => ({
      name: item.segment.label?.trim() || `Segmen ${idx + 1}`,
      from: item.fromFrame,
      durationInFrames: item.durationInFrames,
    }));
  }, [hasEdlClips, activeClip, effectiveFps]);

  const dims = ASPECT_DIMENSIONS[aspect] ?? ASPECT_DIMENSIONS['9:16'];
  const isPortrait = dims.height > dims.width;
  const isTallOrSquare = dims.height >= dims.width;
  const showSafeZoneOverlay = safeZone && isPortrait;

  const accentHex = editableProps.accentHex || '#6366f1';
  const secondaryHex = editableProps.secondaryHex || '#06b6d4';
  const twoColorGradient = useMemo(
    () => `linear-gradient(135deg, ${accentHex}, ${secondaryHex})`,
    [accentHex, secondaryHex],
  );

  const inputProps = useMemo<MainVideoProps>(
    () => ({
      ...editableProps,
      aspect,
      muted,
      ...(activeClip
        ? {
            activeClipId: activeClip.id,
            useProxy: activeClipHasProxy && useProxy,
          }
        : {}),
    }),
    [editableProps, aspect, muted, activeClip, activeClipHasProxy, useProxy],
  );

  const activeRenderMeta = activeClip ? (rendersByClip[activeClip.id] ?? null) : latestRender;

  const isPreviewDirty = useMemo(() => {
    if (activeClip) {
      if (!activeRenderMeta?.publicUrl) return true;
      return serializeComparableProps(inputProps, true) !== serializeComparableProps(activeRenderMeta.renderedProps, true);
    }
    const baseline = latestRender?.renderedProps ?? DEFAULT_VIDEO_PROPS;
    return serializeComparableProps(inputProps, false) !== serializeComparableProps(baseline, false);
  }, [activeClip, activeRenderMeta, inputProps, latestRender]);

  const paletteOptions = useMemo(() => {
    const defAccent = (DEFAULT_VIDEO_PROPS.accentHex || '#6366f1').toLowerCase();
    const defSecondary = (DEFAULT_VIDEO_PROPS.secondaryHex || '#06b6d4').toLowerCase();
    const hasDefaultInList = STUDIO_PALETTES.some(
      (p) => p.accent.toLowerCase() === defAccent && p.secondary.toLowerCase() === defSecondary,
    );
    if (hasDefaultInList) return [...STUDIO_PALETTES];
    return [
      {
        id: 'video-default',
        name: 'Tema Bawaan Video',
        accent: DEFAULT_VIDEO_PROPS.accentHex || '#6366f1',
        secondary: DEFAULT_VIDEO_PROPS.secondaryHex || '#06b6d4',
      },
      ...STUDIO_PALETTES,
    ];
  }, []);

  useEffect(() => {
    let active = true;
    const abortController = new AbortController();
    const MAX_PREVIEW_BLOB_BYTES = 25 * 1024 * 1024;
    const createdBlobUrls: string[] = [];
    const registeredKeys: string[] = [];

    const toMediaUrl = (raw: string): string => {
      const trimmed = raw.trim();
      if (/^(https?:|data:|blob:|\/)/i.test(trimmed)) return trimmed;
      return staticFile(trimmed.replace(/^public\//i, ''));
    };

    const audioPaths = [
      editableProps.bgmPath,
      editableProps.voiceoverPath,
      'audio/sfx-pop.wav',
      'audio/sfx-whoosh.wav',
      ...(activeClip?.sfxEvents ?? []).map((ev) => ev?.src || ''),
      activeClip?.outroCta?.sfxSrc || '',
    ]
      .map((p) => (p || '').trim())
      .filter(Boolean);
    const uniqueAudioUrls = Array.from(new Set(audioPaths)).map(toMediaUrl);

    const rawVideoEntries = (activeClip?.segments ?? [])
      .map((seg) =>
        activeClipHasProxy && useProxy && seg?.proxyPath?.trim()
          ? seg.proxyPath
          : seg?.sourcePath || '',
      )
      .map((p) => (p || '').trim())
      .filter(Boolean);
    const uniqueVideoRawPaths = Array.from(new Set(rawVideoEntries));
    const uniqueVideoUrls = uniqueVideoRawPaths.map(toMediaUrl);

    const cleanups = [
      ...uniqueAudioUrls.map((url) => preloadAudio(url)),
      ...uniqueVideoUrls.map((url) => preloadVideo(url)),
    ];

    const primaryAudioUrls = Array.from(
      new Set(
        [editableProps.voiceoverPath, editableProps.bgmPath]
          .map((p) => (p || '').trim())
          .filter(Boolean)
          .map(toMediaUrl),
      ),
    );
    const waitAudioReady = (url: string): Promise<void> =>
      new Promise((resolve) => {
        if (typeof window === 'undefined' || typeof Audio === 'undefined') {
          resolve();
          return;
        }
        const el = new Audio();
        let settled = false;
        let timerId: number | null = null;
        const finish = () => {
          if (settled) return;
          settled = true;
          if (timerId !== null) window.clearTimeout(timerId);
          el.removeEventListener('canplaythrough', finish);
          el.removeEventListener('loadeddata', finish);
          el.removeEventListener('error', finish);
          el.removeAttribute('src');
          try {
            el.load();
          } catch {
            // ignore teardown errors
          }
          resolve();
        };
        timerId = window.setTimeout(finish, 4500);
        el.preload = 'auto';
        el.addEventListener('canplaythrough', finish, { once: true });
        el.addEventListener('loadeddata', finish, { once: true });
        el.addEventListener('error', finish, { once: true });
        abortController.signal.addEventListener('abort', finish, { once: true });
        el.src = url;
        try {
          el.load();
        } catch {
          finish();
        }
      });

    setAudioReady(false);
    const audioReadyGate =
      primaryAudioUrls.length > 0
        ? Promise.all(primaryAudioUrls.map(waitAudioReady))
        : Promise.resolve();
    audioReadyGate.then(() => {
      if (!active) return;
      setAudioReady(true);
    });

    Promise.all(
      [...uniqueAudioUrls, ...uniqueVideoUrls].map((url) =>
        fetch(url, { headers: { Range: 'bytes=0-1' }, signal: abortController.signal })
          .then((res) => ({ url, res }))
          .catch(() => null),
      ),
    ).then(async (probeResults) => {
      if (!active) return;
      if (uniqueVideoRawPaths.length === 0) {
        setVideoCacheStatus('idle');
        return;
      }

      const probeMap = new Map<string, number | null>();
      for (const item of probeResults) {
        if (!item?.res) continue;
        const contentRange = item.res.headers.get('content-range') || '';
        const crMatch = /\/(\d+)\s*$/.exec(contentRange);
        const totalBytes = crMatch
          ? Number(crMatch[1])
          : Number(item.res.headers.get('content-length') || '0');
        probeMap.set(item.url, Number.isFinite(totalBytes) && totalBytes > 0 ? totalBytes : null);
      }

      setVideoCacheStatus('caching');
      let cachedCount = 0;
      let skippedLarge = false;

      await Promise.all(
        uniqueVideoRawPaths.map(async (rawPath) => {
          const resolvedUrl = toMediaUrl(rawPath);
          if (/^(data:|blob:)/i.test(resolvedUrl)) {
            cachedCount += 1;
            return;
          }
          const probedSize = probeMap.get(resolvedUrl);
          if (probedSize !== undefined && probedSize !== null && probedSize > MAX_PREVIEW_BLOB_BYTES) {
            skippedLarge = true;
            return;
          }
          try {
            const resp = await fetch(resolvedUrl, { signal: abortController.signal });
            if (!resp.ok) {
              skippedLarge = true;
              return;
            }
            const lenHeader = Number(resp.headers.get('content-length') || '0');
            if (Number.isFinite(lenHeader) && lenHeader > MAX_PREVIEW_BLOB_BYTES) {
              skippedLarge = true;
              return;
            }
            const blob = await resp.blob();
            if (!active || blob.size === 0 || blob.size > MAX_PREVIEW_BLOB_BYTES) {
              if (blob.size > MAX_PREVIEW_BLOB_BYTES) skippedLarge = true;
              return;
            }
            const blobUrl = URL.createObjectURL(blob);
            createdBlobUrls.push(blobUrl);
            registeredKeys.push(rawPath, resolvedUrl);
            setPreviewBlobUrl(rawPath, blobUrl);
            setPreviewBlobUrl(resolvedUrl, blobUrl);
            cachedCount += 1;
          } catch {
            if (!abortController.signal.aborted) {
              skippedLarge = true;
            }
          }
        }),
      );

      if (!active) return;
      if (cachedCount === uniqueVideoRawPaths.length) {
        setVideoCacheStatus('ram');
      } else if (skippedLarge || cachedCount === 0) {
        setVideoCacheStatus('stream');
      } else {
        setVideoCacheStatus('ram');
      }
    });

    return () => {
      active = false;
      abortController.abort();
      cleanups.forEach((fn) => fn());
      registeredKeys.forEach((key) => clearPreviewBlobUrl(key));
      createdBlobUrls.forEach((url) => {
        try {
          URL.revokeObjectURL(url);
        } catch {
          // Ignore revoke error
        }
      });
    };
  }, [editableProps.bgmPath, editableProps.voiceoverPath, activeClip, activeClipHasProxy, useProxy]);

  useEffect(() => {
    let active = true;
    fetch('/renders/latest.json')
      .then((res) => (res.ok ? res.json() : null))
      .then((data: LatestRenderMeta | null) => {
        if (!active || !data) return;
        if (data.publicUrl) setLatestRender(data);
        const map: Record<string, LatestRenderMeta> =
          data.rendersByClip && typeof data.rendersByClip === 'object'
            ? { ...data.rendersByClip }
            : {};
        if (data.clipId && data.publicUrl && !map[data.clipId]) {
          map[data.clipId] = data;
        }
        if (Object.keys(map).length > 0) {
          setRendersByClip(map);
        }
      })
      .catch(() => {});
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      batchCancelRef.current = true;
      if (pollTimeoutRef.current !== null) {
        window.clearTimeout(pollTimeoutRef.current);
      }
      resolvePendingPollRef.current = null;
    };
  }, []);

  const waitForRenderCompletion = useCallback(
    (
      expectedClipId: string | null,
      onProgress: (job: RenderJobState) => void,
    ): Promise<RenderJobState> =>
      new Promise((resolve) => {
        if (pollTimeoutRef.current !== null) {
          window.clearTimeout(pollTimeoutRef.current);
        }
        const finish = (state: RenderJobState) => {
          if (resolvePendingPollRef.current === finish) {
            resolvePendingPollRef.current = null;
          }
          resolve(state);
        };
        resolvePendingPollRef.current = finish;

        const tick = async () => {
          if (!mountedRef.current) {
            finish({ status: 'idle', stage: 'Render dibatalkan' });
            return;
          }
          try {
            const res = await fetch('/api/remotion-render/status');
            if (!res.ok) throw new Error(`HTTP ${res.status}`);
            const raw = (await res.json()) as RenderJobState;
            const resolvedOutput = raw.output ?? raw.latest ?? null;
            const normalized: RenderJobState = {
              ...raw,
              output: resolvedOutput,
              latest: resolvedOutput,
              clipId: raw.clipId ?? expectedClipId,
            };
            if (mountedRef.current) {
              onProgress(normalized);
            }
            if (normalized.status === 'rendering') {
              pollTimeoutRef.current = window.setTimeout(tick, 900);
              return;
            }
            finish(normalized);
          } catch (err) {
            finish({
              status: 'error',
              clipId: expectedClipId,
              error: err instanceof Error ? err.message : 'Gagal memantau status render',
            });
          }
        };
        pollTimeoutRef.current = window.setTimeout(tick, 700);
      }),
    [],
  );

  const runSingleRender = useCallback(
    async (
      targetProps: MainVideoProps,
      clipId: string | null,
      autoDownloadOnFinish: boolean,
    ): Promise<{ ok: boolean; cancelled: boolean; error?: string }> => {
      const renderProps: MainVideoProps = { ...targetProps, useProxy: false };
      setRenderJob({
        status: 'rendering',
        progress: 5,
        clipId,
        stage: clipId ? `Mengirim render klip ${clipId}…` : 'Mengirim setelan preview…',
        message: 'Merender MP4 sesuai setelan preview…',
      });
      if (clipId) {
        setClipJobStatuses((prev) => ({
          ...prev,
          [clipId]: { status: 'rendering', progress: 5, error: null },
        }));
      }
      try {
        const res = await fetch('/api/remotion-render', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            compositionId: 'MainVideo',
            codec: 'h264',
            ...(clipId ? { clipId } : {}),
            props: renderProps,
          }),
        });
        const raw = (await res.json().catch(() => ({}))) as StartRenderResponse;
        const jobPayload: RenderJobState = raw.job ?? raw;
        if (!res.ok) {
          const msg = raw.error || jobPayload.error || `Gagal memulai render (HTTP ${res.status})`;
          if (mountedRef.current) {
            setRenderJob({ status: 'error', clipId, error: msg });
            if (clipId) {
              setClipJobStatuses((prev) => ({ ...prev, [clipId]: { status: 'error', error: msg } }));
            }
          }
          return { ok: false, cancelled: false, error: msg };
        }
        if (raw.alreadyRunning && jobPayload.clipId && clipId && jobPayload.clipId !== clipId) {
          const msg = `Render lain (${jobPayload.clipId}) masih berjalan di VM.`;
          if (mountedRef.current) {
            setRenderJob({ status: 'error', clipId, error: msg });
            setClipJobStatuses((prev) => ({ ...prev, [clipId]: { status: 'error', error: msg } }));
          }
          return { ok: false, cancelled: false, error: msg };
        }
        if (mountedRef.current) {
          setRenderJob({
            status: jobPayload.status || 'rendering',
            progress: jobPayload.progress ?? 8,
            clipId: jobPayload.clipId ?? clipId,
            stage: jobPayload.stage || 'Rendering H.264 + Audio…',
            message: jobPayload.message,
          });
        }

        const finalJob = await waitForRenderCompletion(clipId, (progressJob) => {
          setRenderJob(progressJob);
          if (clipId && progressJob.status === 'rendering') {
            setClipJobStatuses((prev) => ({
              ...prev,
              [clipId]: { status: 'rendering', progress: progressJob.progress ?? 8, error: null },
            }));
          }
        });

        if (!mountedRef.current) {
          return { ok: false, cancelled: true };
        }
        if (finalJob.status === 'idle') {
          setRenderJob(finalJob);
          if (clipId) {
            setClipJobStatuses((prev) => ({ ...prev, [clipId]: { status: 'idle' } }));
          }
          return { ok: false, cancelled: true };
        }
        const outMeta = finalJob.output ?? finalJob.latest ?? null;
        if (finalJob.status === 'done' && outMeta?.publicUrl) {
          const savedMeta: LatestRenderMeta = {
            ...outMeta,
            clipId: outMeta.clipId ?? clipId,
            renderedProps: outMeta.renderedProps ?? renderProps,
          };
          setRenderJob(finalJob);
          setLatestRender(savedMeta);
          if (finalJob.rendersByClip || clipId) {
            setRendersByClip((prev) => ({
              ...prev,
              ...(finalJob.rendersByClip ?? {}),
              ...(clipId ? { [clipId]: savedMeta } : {}),
            }));
          }
          if (clipId) {
            setClipJobStatuses((prev) => ({
              ...prev,
              [clipId]: { status: 'done', progress: 100, error: null },
            }));
          }
          if (autoDownloadOnFinish) {
            triggerFileDownload(savedMeta);
          }
          return { ok: true, cancelled: false };
        }
        const errMsg = finalJob.error || 'Render gagal, coba lagi.';
        setRenderJob({ status: 'error', clipId, error: errMsg });
        if (clipId) {
          setClipJobStatuses((prev) => ({ ...prev, [clipId]: { status: 'error', error: errMsg } }));
        }
        return { ok: false, cancelled: false, error: errMsg };
      } catch (err) {
        const errMsg = err instanceof Error ? err.message : 'Koneksi ke endpoint render gagal';
        if (mountedRef.current) {
          setRenderJob({ status: 'error', clipId, error: errMsg });
          if (clipId) {
            setClipJobStatuses((prev) => ({ ...prev, [clipId]: { status: 'error', error: errMsg } }));
          }
        }
        return { ok: false, cancelled: false, error: errMsg };
      }
    },
    [waitForRenderCompletion],
  );

  const isRendering = renderJob.status === 'rendering' || batchState.active;

  const handleRenderAndDownload = useCallback(async () => {
    if (isRendering) return;
    if (!isPreviewDirty && activeRenderMeta?.publicUrl) {
      triggerFileDownload(activeRenderMeta);
      return;
    }
    batchCancelRef.current = false;
    setBatchState((prev) => ({ ...prev, summary: null }));
    await runSingleRender(inputProps, activeClip?.id ?? null, true);
  }, [isRendering, isPreviewDirty, activeRenderMeta, runSingleRender, inputProps, activeClip]);

  const handleStartBatchRender = useCallback(async () => {
    if (isRendering || !hasEdlClips) return;
    const queue = edlClips.filter((c) => selectedClipIds.includes(c.id));
    if (queue.length === 0) return;

    batchCancelRef.current = false;
    setClipJobStatuses((prev) => {
      const next = { ...prev };
      for (const clip of queue) {
        next[clip.id] = { status: 'queued', progress: 0, error: null };
      }
      return next;
    });

    let completed = 0;
    let failed = 0;
    for (let i = 0; i < queue.length; i += 1) {
      if (batchCancelRef.current || !mountedRef.current) break;
      const clip = queue[i];
      if (!clip) continue;
      setBatchState({
        active: true,
        total: queue.length,
        completed,
        failed,
        currentIndex: i,
        currentClipId: clip.id,
        summary: null,
      });
      const clipProps: MainVideoProps = {
        ...editableProps,
        aspect: clip.aspect ?? aspect,
        muted,
        activeClipId: clip.id,
        useProxy: false,
        genreProfile: clip.genreProfile ?? editableProps.genreProfile,
        layoutMode: clip.layoutMode ?? editableProps.layoutMode,
      };
      const outcome = await runSingleRender(clipProps, clip.id, false);
      if (outcome.cancelled || batchCancelRef.current) {
        break;
      }
      if (outcome.ok) {
        completed += 1;
      } else {
        failed += 1;
      }
    }

    if (!mountedRef.current) return;
    if (batchCancelRef.current) {
      setClipJobStatuses((prev) => {
        const next = { ...prev };
        for (const clip of queue) {
          if (next[clip.id]?.status === 'queued' || next[clip.id]?.status === 'rendering') {
            next[clip.id] = { status: 'idle' };
          }
        }
        return next;
      });
    }
    const summary = batchCancelRef.current
      ? `Batch dibatalkan (${completed}/${queue.length} klip selesai).`
      : failed > 0
        ? `Batch selesai: ${completed}/${queue.length} klip siap, ${failed} gagal.`
        : `Batch selesai: semua ${completed} klip siap diunduh di kartu masing-masing.`;
    setBatchState({
      active: false,
      total: queue.length,
      completed,
      failed,
      currentIndex: 0,
      currentClipId: null,
      summary,
    });
  }, [isRendering, hasEdlClips, edlClips, selectedClipIds, editableProps, aspect, muted, runSingleRender]);

  const handleCancelRender = useCallback(async () => {
    batchCancelRef.current = true;
    if (pollTimeoutRef.current !== null) {
      window.clearTimeout(pollTimeoutRef.current);
      pollTimeoutRef.current = null;
    }
    await fetch('/api/remotion-render/cancel', { method: 'POST' }).catch(() => {});
    const cancelledState: RenderJobState = {
      status: 'idle',
      progress: 0,
      stage: 'Render dibatalkan',
      error: null,
      clipId: null,
    };
    resolvePendingPollRef.current?.(cancelledState);
    if (!mountedRef.current) return;
    setRenderJob(cancelledState);
    setClipJobStatuses((prev) => {
      const next: Record<string, ClipJobStatus> = {};
      for (const [k, v] of Object.entries(prev)) {
        next[k] = v.status === 'queued' || v.status === 'rendering' ? { status: 'idle' } : v;
      }
      return next;
    });
  }, []);

  const handleSelectClip = useCallback(
    (nextClipId: string) => {
      const found = edlClips.find((c) => c.id === nextClipId);
      if (!found) return;
      setActiveClipId(found.id);
      setUseProxy(hasEdlClipProxy(found));
      setEditableProps((prev) => ({
        ...prev,
        genreProfile: found.genreProfile ?? prev.genreProfile,
        layoutMode: found.layoutMode ?? prev.layoutMode,
      }));
      if (found.aspect) {
        setAspect(found.aspect);
      }
      if (found.layoutMode) {
        setSafeZone(found.layoutMode === 'social');
      }
      window.requestAnimationFrame(() => {
        playerRef.current?.seekTo(0);
      });
    },
    [edlClips],
  );

  const handleToggleSelectClip = useCallback((clipId: string) => {
    setSelectedClipIds((prev) =>
      prev.includes(clipId) ? prev.filter((id) => id !== clipId) : [...prev, clipId],
    );
  }, []);

  const handleToggleSelectAll = useCallback(() => {
    setSelectedClipIds((prev) =>
      prev.length === edlClips.length ? [] : edlClips.map((c) => c.id),
    );
  }, [edlClips]);

  const handleAspectChange = useCallback((nextAspect: AspectPreset) => {
    const player = playerRef.current;
    const savedFrame = player?.getCurrentFrame() ?? 0;
    const wasPlaying = player?.isPlaying() ?? false;
    setAspect(nextAspect);
    window.requestAnimationFrame(() => {
      const p = playerRef.current;
      if (!p) return;
      p.seekTo(savedFrame);
      if (wasPlaying) p.play();
    });
  }, []);

  const handleResetProps = useCallback(() => {
    setEditableProps({
      ...DEFAULT_VIDEO_PROPS,
      ...(initialClip?.genreProfile ? { genreProfile: initialClip.genreProfile } : {}),
      ...(initialClip?.layoutMode ? { layoutMode: initialClip.layoutMode } : {}),
    });
    setAspect(initialClip?.aspect ?? DEFAULT_VIDEO_PROPS.aspect ?? '9:16');
    setMuted(Boolean(DEFAULT_VIDEO_PROPS.muted));
    if (initialClip) {
      setActiveClipId(initialClip.id);
      setUseProxy(hasEdlClipProxy(initialClip));
      window.requestAnimationFrame(() => playerRef.current?.seekTo(0));
    }
  }, [initialClip]);

  const rootStyle = useMemo(
    () =>
      ({
        '--studio-c1': accentHex,
        '--studio-c2': secondaryHex,
      }) as React.CSSProperties,
    [accentHex, secondaryHex],
  );

  return (
    <div style={rootStyle} className="min-h-dvh bg-[var(--bg)] text-[var(--ink)] flex flex-col">
      <header className="sticky top-0 z-30 border-b border-[var(--border)] bg-[var(--surface)] px-3 sm:px-5 lg:px-6 h-14 flex items-center justify-between gap-2">
        <div className="flex items-center gap-2.5 min-w-0">
          <div
            style={{ background: twoColorGradient }}
            className="w-8 h-8 rounded-xl flex items-center justify-center text-white shrink-0 shadow-sm"
          >
            <Film className="w-4 h-4" />
          </div>
          <div className="min-w-0">
            <div className="text-xs sm:text-sm font-bold tracking-tight flex items-center gap-2 truncate">
              <span className="truncate">{editableProps.title || 'Remotion Studio'}</span>
              <span className="hidden sm:inline-flex px-1.5 py-0.5 rounded-md bg-[var(--surface-elevated)] border border-[var(--border)] text-[var(--ink-muted)] font-mono text-[10px] shrink-0">
                {aspect}
              </span>
              <span className="hidden md:inline-flex items-center gap-1 px-1.5 py-0.5 rounded-md bg-[var(--surface-elevated)] border border-[var(--border)] text-[10px] font-medium text-[var(--ink-muted)] shrink-0">
                <CheckCircle2 className={`w-3 h-3 ${audioReady ? 'text-emerald-400' : 'text-amber-400'}`} />
                <span>{audioReady ? 'Audio Siap' : 'Memuat Audio…'}</span>
              </span>
              {videoCacheStatus !== 'idle' && (
                <span className="hidden lg:inline-flex items-center gap-1 px-1.5 py-0.5 rounded-md bg-[var(--surface-elevated)] border border-[var(--border)] text-[10px] font-medium text-[var(--ink-muted)] shrink-0">
                  <span
                    className={`w-1.5 h-1.5 rounded-full ${
                      videoCacheStatus === 'ram'
                        ? 'bg-emerald-400'
                        : videoCacheStatus === 'caching'
                          ? 'bg-amber-400'
                          : 'bg-sky-400'
                    }`}
                  />
                  <span>
                    {videoCacheStatus === 'ram'
                      ? 'Cache RAM'
                      : videoCacheStatus === 'caching'
                        ? 'Buffering RAM…'
                        : 'Streaming'}
                  </span>
                </span>
              )}
            </div>
            <div className="text-[11px] text-[var(--ink-muted)] font-mono tabular-nums truncate">
              {dims.width}×{dims.height} • {effectiveFps}fps • {(effectiveDurationFrames / effectiveFps).toFixed(1)}s
              {activeClip ? ` • ${activeClip.title}` : ''}
            </div>
          </div>
        </div>

        <div className="flex items-center gap-1.5 shrink-0">
          <button
            type="button"
            onClick={handleRenderAndDownload}
            disabled={isRendering}
            style={{ background: twoColorGradient }}
            className="min-h-[44px] px-3 rounded-xl text-white text-xs font-semibold flex items-center gap-1.5 shadow-sm active:scale-[0.98] disabled:opacity-75"
            aria-label={
              isRendering
                ? 'Sedang merender MP4'
                : isPreviewDirty || !activeRenderMeta
                  ? 'Render & Download MP4 sesuai preview'
                  : `Download ${activeRenderMeta.fileName}`
            }
          >
            {isRendering ? (
              <Loader2 className="w-4 h-4 shrink-0 animate-spin" />
            ) : isPreviewDirty || !activeRenderMeta ? (
              <RefreshCw className="w-4 h-4 shrink-0" />
            ) : (
              <Download className="w-4 h-4 shrink-0" />
            )}
            <span className="hidden sm:inline">
              {isRendering
                ? `Render ${renderJob.progress ?? 0}%`
                : isPreviewDirty || !activeRenderMeta
                  ? 'Render & Download'
                  : 'Download MP4'}
            </span>
          </button>
          <button
            type="button"
            onClick={handleResetProps}
            aria-label="Reset setelan video"
            title="Reset setelan video"
            className="min-h-[44px] min-w-[44px] rounded-xl border border-[var(--border)] bg-[var(--surface-elevated)] hover:bg-[var(--surface-subtle)] text-[var(--ink-muted)] hover:text-[var(--ink)] flex items-center justify-center active:scale-[0.98]"
          >
            <RotateCcw className="w-4 h-4" />
          </button>
          <ThemeToggleButton />
        </div>
      </header>

      <main className="w-full max-w-[1360px] mx-auto px-3 sm:px-5 lg:px-6 py-3 sm:py-5 flex-1 grid grid-cols-1 lg:grid-cols-[minmax(0,1fr)_380px] xl:grid-cols-[minmax(0,1fr)_408px] gap-4 lg:gap-6 items-start">
        <section className="flex flex-col gap-3 min-w-0">
          <div className="studio-no-scrollbar flex items-center justify-between gap-2 overflow-x-auto pb-0.5">
            <div className="flex items-center gap-1.5 shrink-0">
              {(['9:16', '16:9', '1:1', '4:5'] as AspectPreset[]).map((ratio) => {
                const active = aspect === ratio;
                return (
                  <button
                    key={ratio}
                    type="button"
                    onClick={() => handleAspectChange(ratio)}
                    style={active ? { background: twoColorGradient } : undefined}
                    className={`min-h-[44px] sm:min-h-[36px] px-3 rounded-xl text-xs font-semibold border active:scale-[0.98] ${
                      active
                        ? 'text-white border-transparent shadow-sm'
                        : 'bg-[var(--surface)] border-[var(--border)] text-[var(--ink-muted)] hover:text-[var(--ink)]'
                    }`}
                  >
                    {ratio}
                  </button>
                );
              })}
            </div>

            <div className="flex items-center gap-1.5 shrink-0">
              <button
                type="button"
                onClick={() => setMuted((v) => !v)}
                className={`min-h-[44px] sm:min-h-[36px] px-3 rounded-xl text-xs font-semibold border flex items-center gap-1.5 active:scale-[0.98] ${
                  !muted
                    ? 'bg-[var(--surface)] border-[var(--border)] text-[var(--ink)]'
                    : 'bg-[var(--surface-elevated)] border-[var(--border)] text-[var(--ink-muted)]'
                }`}
              >
                {muted ? <VolumeX className="w-3.5 h-3.5" /> : <Volume2 className="w-3.5 h-3.5" />}
                <span>{muted ? 'Muted' : 'Audio On'}</span>
              </button>

              <button
                type="button"
                onClick={() => setSafeZone((v) => !v)}
                style={showSafeZoneOverlay ? { borderColor: accentHex } : undefined}
                title={isPortrait ? 'Toggle TikTok / Reels Safe Zone' : 'Safe Zone hanya berlaku untuk rasio portrait (9:16 / 4:5)'}
                className={`min-h-[44px] sm:min-h-[36px] px-3 rounded-xl text-xs font-semibold border flex items-center gap-1.5 active:scale-[0.98] ${
                  showSafeZoneOverlay
                    ? 'bg-[var(--surface-elevated)] text-[var(--ink)]'
                    : 'bg-[var(--surface)] border-[var(--border)] text-[var(--ink-muted)] hover:text-[var(--ink)]'
                }`}
              >
                <Shield className="w-3.5 h-3.5" />
                <span>Safe Zone</span>
              </button>
            </div>
          </div>

          <div className="studio-stage rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-2.5 sm:p-4 shadow-soft flex flex-col items-center gap-3">
            <div
              className="relative rounded-xl overflow-hidden bg-[#06070c] border border-white/10 shadow-lg flex items-center justify-center"
              style={{
                aspectRatio: `${dims.width} / ${dims.height}`,
                width: isTallOrSquare ? 'auto' : '100%',
                height: isTallOrSquare ? 'min(56svh, 540px)' : 'auto',
                maxWidth: isTallOrSquare ? '100%' : '780px',
                maxHeight: '64svh',
              }}
            >
              <StudioPlayerCanvas
                playerRef={playerRef}
                inputProps={inputProps}
                durationInFrames={effectiveDurationFrames}
                fps={effectiveFps}
                width={dims.width}
                height={dims.height}
              />

              {showSafeZoneOverlay && (
                <div className="pointer-events-none absolute inset-0 border-2 border-dashed border-rose-400/70 rounded-xl">
                  <div className="absolute right-2.5 bottom-20 flex flex-col gap-2 text-[11px] text-white/85">
                    <div className="w-7 h-7 rounded-full bg-black/55 border border-white/30 grid place-items-center">♥</div>
                    <div className="w-7 h-7 rounded-full bg-black/55 border border-white/30 grid place-items-center">💬</div>
                    <div className="w-7 h-7 rounded-full bg-black/55 border border-white/30 grid place-items-center">↗</div>
                  </div>
                  <div className="absolute left-3 right-14 bottom-4 px-2.5 py-1.5 rounded-lg border border-dashed border-rose-400/70 bg-black/55 text-[10px] font-medium text-rose-100">
                    TikTok / Reels Safe Zone
                  </div>
                </div>
              )}
            </div>

            <PlaybackControlsAndScenes
              playerRef={playerRef}
              durationInFrames={effectiveDurationFrames}
              fps={effectiveFps}
              markers={timelineMarkers}
              accentHex={accentHex}
              secondaryHex={secondaryHex}
            />
          </div>

          {hasEdlClips && (
            <ClipSelectorPanel
              clips={edlClips}
              activeClipId={activeClip?.id ?? null}
              fps={effectiveFps}
              fallbackFrames={TOTAL_VIDEO_FRAMES}
              activeClipHasProxy={activeClipHasProxy}
              useProxy={useProxy}
              onToggleProxy={() => setUseProxy((v) => !v)}
              onSelectClip={handleSelectClip}
              selectedClipIds={selectedClipIds}
              onToggleSelectClip={handleToggleSelectClip}
              onToggleSelectAll={handleToggleSelectAll}
              rendersByClip={rendersByClip}
              clipJobStatuses={clipJobStatuses}
              batchState={batchState}
              isRendering={isRendering}
              onStartBatchRender={handleStartBatchRender}
              onCancelRender={handleCancelRender}
              onDownloadClip={triggerFileDownload}
              accentHex={accentHex}
              twoColorGradient={twoColorGradient}
            />
          )}

          <div className="studio-panel rounded-2xl border border-[var(--border)] bg-[var(--surface)] px-4 py-3 flex flex-col gap-2.5 shadow-soft">
            <div className="flex items-center justify-between gap-3">
              <div className="flex items-center gap-3 min-w-0">
                <div
                  style={{ background: twoColorGradient }}
                  className="w-9 h-9 rounded-xl text-white flex items-center justify-center shrink-0"
                >
                  {isRendering ? <Loader2 className="w-4 h-4 animate-spin" /> : <Sparkles className="w-4 h-4" />}
                </div>
                <div className="min-w-0">
                  <div className="text-xs font-bold text-[var(--ink)] truncate">
                    {isRendering
                      ? batchState.active
                        ? `Batch Render ${Math.min(batchState.total, batchState.currentIndex + 1)}/${batchState.total} (${renderJob.progress ?? 0}%)`
                        : `Merender MP4 Sesuai Preview (${renderJob.progress ?? 0}%)`
                      : isPreviewDirty || !activeRenderMeta
                        ? activeClip
                          ? `Siap Render Klip: ${activeClip.title}`
                          : 'Setelan Preview Berubah — Render MP4 Baru'
                        : `Video MP4 Sinkron (${activeRenderMeta.fileName})`}
                  </div>
                  <div className="text-[11px] text-[var(--ink-muted)] truncate">
                    {isRendering
                      ? (renderJob.stage || 'Menjalankan Remotion CLI…')
                      : renderJob.status === 'error'
                        ? (renderJob.error || 'Render gagal, coba lagi.')
                        : isPreviewDirty || !activeRenderMeta
                          ? `Warna ${accentHex}, rasio ${aspect}${activeClip && activeClipHasProxy ? ', export Full HD' : ''}${!hasEdlClips ? `, waveform ${inputProps.showWaveform ? 'on' : 'off'}` : ''}, caption ${inputProps.showCaptions ? 'on' : 'off'}`
                          : `${activeRenderMeta.sizeLabel ? `${activeRenderMeta.sizeLabel} • ` : ''}Komposisi ${activeRenderMeta.compositionId || 'MainVideo'} • H.264 + Audio`}
                  </div>
                </div>
              </div>
              <div className="flex items-center gap-1.5 shrink-0">
                {isRendering && (
                  <button
                    type="button"
                    onClick={handleCancelRender}
                    aria-label="Batalkan render MP4"
                    className="min-h-[44px] sm:min-h-[38px] px-3 rounded-xl border border-rose-500/40 bg-rose-500/10 hover:bg-rose-500/20 text-rose-400 text-xs font-semibold flex items-center gap-1.5 active:scale-[0.98]"
                  >
                    <Square className="w-3 h-3" />
                    <span className="hidden sm:inline">Batal</span>
                  </button>
                )}
                <button
                  type="button"
                  onClick={handleRenderAndDownload}
                  disabled={isRendering}
                  style={{ background: twoColorGradient }}
                  className="shrink-0 min-h-[44px] sm:min-h-[38px] px-3.5 rounded-xl text-white text-xs font-semibold flex items-center gap-1.5 active:scale-[0.98] disabled:opacity-75"
                >
                  {isRendering ? (
                    <Loader2 className="w-3.5 h-3.5 animate-spin" />
                  ) : isPreviewDirty || !activeRenderMeta ? (
                    <RefreshCw className="w-3.5 h-3.5" />
                  ) : (
                    <Download className="w-3.5 h-3.5" />
                  )}
                  <span>
                    {isRendering
                      ? 'Merender…'
                      : isPreviewDirty || !activeRenderMeta
                        ? activeClip
                          ? 'Render Klip Ini'
                          : 'Render & Unduh'
                        : 'Simpan MP4'}
                  </span>
                </button>
              </div>
            </div>
            {isRendering && (
              <div className="w-full h-1.5 rounded-full bg-[var(--surface-subtle)] overflow-hidden">
                <div
                  style={{
                    width: `${Math.max(4, Math.min(100, renderJob.progress ?? 5))}%`,
                    background: twoColorGradient,
                  }}
                  className="h-full rounded-full"
                />
              </div>
            )}
          </div>
        </section>

        <aside className="flex flex-col gap-3 lg:sticky lg:top-20 min-w-0">
          <div
            role="tablist"
            aria-label="Panel Kontrol Studio"
            className="lg:hidden grid grid-cols-3 gap-1.5 p-1 rounded-2xl bg-[var(--surface-elevated)] border border-[var(--border)]"
          >
            <button
              type="button"
              role="tab"
              aria-selected={activeTab === 'style'}
              onClick={() => setActiveTab('style')}
              className={`min-h-[44px] rounded-xl text-xs font-semibold flex items-center justify-center gap-1.5 ${
                activeTab === 'style'
                  ? 'bg-[var(--surface)] text-[var(--ink)] shadow-sm border border-[var(--border)]'
                  : 'text-[var(--ink-muted)]'
              }`}
            >
              <Palette className="w-3.5 h-3.5" />
              <span>Warna</span>
            </button>
            <button
              type="button"
              role="tab"
              aria-selected={activeTab === 'controls'}
              onClick={() => setActiveTab('controls')}
              className={`min-h-[44px] rounded-xl text-xs font-semibold flex items-center justify-center gap-1.5 ${
                activeTab === 'controls'
                  ? 'bg-[var(--surface)] text-[var(--ink)] shadow-sm border border-[var(--border)]'
                  : 'text-[var(--ink-muted)]'
              }`}
            >
              <SlidersHorizontal className="w-3.5 h-3.5" />
              <span>Audio & Teks</span>
            </button>
            <button
              type="button"
              role="tab"
              aria-selected={activeTab === 'scenes'}
              onClick={() => setActiveTab('scenes')}
              className={`min-h-[44px] rounded-xl text-xs font-semibold flex items-center justify-center gap-1.5 ${
                activeTab === 'scenes'
                  ? 'bg-[var(--surface)] text-[var(--ink)] shadow-sm border border-[var(--border)]'
                  : 'text-[var(--ink-muted)]'
              }`}
            >
              <Layers className="w-3.5 h-3.5" />
              <span>{hasEdlClips ? 'Segmen' : 'Scene'}</span>
            </button>
          </div>

          <section
            className={`studio-panel rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-4 shadow-soft ${
              activeTab === 'style' ? 'block' : 'hidden lg:block'
            }`}
          >
            <div className="flex items-center justify-between gap-2 mb-3">
              <div className="flex items-center gap-2 text-xs font-bold text-[var(--ink)]">
                <Palette className="w-4 h-4 text-[var(--ink-muted)]" />
                <span>Palet Gradasi 2 Warna</span>
              </div>
              <span className="text-[11px] font-medium text-[var(--ink-muted)]">Maks. 2 Warna</span>
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-1 gap-2">
              {paletteOptions.map((palette) => {
                const selected =
                  accentHex.toLowerCase() === palette.accent.toLowerCase() &&
                  secondaryHex.toLowerCase() === palette.secondary.toLowerCase();
                return (
                  <button
                    key={palette.id}
                    type="button"
                    onClick={() =>
                      setEditableProps((p) => ({
                        ...p,
                        accentHex: palette.accent,
                        secondaryHex: palette.secondary,
                      }))
                    }
                    style={selected ? { borderColor: palette.accent } : undefined}
                    className={`min-h-[48px] px-3 py-2 rounded-xl border flex items-center justify-between gap-3 text-left active:scale-[0.99] ${
                      selected
                        ? 'bg-[var(--surface-elevated)] text-[var(--ink)]'
                        : 'bg-[var(--surface)] border-[var(--border)] text-[var(--ink-muted)] hover:text-[var(--ink)]'
                    }`}
                  >
                    <div className="flex items-center gap-2.5 min-w-0">
                      <span
                        className="w-7 h-7 rounded-lg shrink-0 border border-black/10"
                        style={{
                          background: `linear-gradient(135deg, ${palette.accent}, ${palette.secondary})`,
                        }}
                      />
                      <div className="min-w-0">
                        <div className="text-xs font-semibold text-[var(--ink)] truncate">
                          {palette.name}
                        </div>
                        <div className="text-[10px] font-mono text-[var(--ink-muted)] truncate">
                          {palette.accent} → {palette.secondary}
                        </div>
                      </div>
                    </div>
                    {selected && (
                      <span
                        className="w-2 h-2 rounded-full shrink-0"
                        style={{ backgroundColor: palette.accent }}
                      />
                    )}
                  </button>
                );
              })}
            </div>
          </section>

          <section
            className={`studio-panel rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-4 shadow-soft space-y-3.5 ${
              activeTab === 'controls' ? 'block' : 'hidden lg:block'
            }`}
          >
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-2 text-xs font-bold text-[var(--ink)]">
                <SlidersHorizontal className="w-4 h-4 text-[var(--ink-muted)]" />
                <span>{hasEdlClips ? 'Kontrol Audio & Subtitle' : 'Kontrol Audio, Caption & Teks'}</span>
              </div>
            </div>

            <div className={hasEdlClips ? 'grid grid-cols-1 gap-2' : 'grid grid-cols-2 gap-2'}>
              <button
                type="button"
                onClick={() => setEditableProps((p) => ({ ...p, showCaptions: !(p.showCaptions ?? true) }))}
                style={editableProps.showCaptions !== false ? { borderColor: accentHex } : undefined}
                className={`min-h-[44px] px-3 rounded-xl border text-xs font-semibold flex items-center justify-center gap-1.5 active:scale-[0.98] ${
                  editableProps.showCaptions !== false
                    ? 'bg-[var(--surface-elevated)] text-[var(--ink)]'
                    : 'bg-[var(--surface)] border-[var(--border)] text-[var(--ink-muted)]'
                }`}
              >
                <Type className="w-3.5 h-3.5" />
                <span>{editableProps.showCaptions !== false ? 'Subtitle Aktif' : 'Subtitle Mati'}</span>
              </button>

              {!hasEdlClips && (
                <button
                  type="button"
                  onClick={() => setEditableProps((p) => ({ ...p, showWaveform: !(p.showWaveform ?? true) }))}
                  style={editableProps.showWaveform !== false ? { borderColor: secondaryHex } : undefined}
                  className={`min-h-[44px] px-3 rounded-xl border text-xs font-semibold flex items-center justify-center gap-1.5 active:scale-[0.98] ${
                    editableProps.showWaveform !== false
                      ? 'bg-[var(--surface-elevated)] text-[var(--ink)]'
                      : 'bg-[var(--surface)] border-[var(--border)] text-[var(--ink-muted)]'
                  }`}
                >
                  <Activity className="w-3.5 h-3.5" />
                  <span>{editableProps.showWaveform !== false ? 'Waveform On' : 'Waveform Off'}</span>
                </button>
              )}
            </div>

            <div className="space-y-3">
              <label className="block">
                <div className="flex items-center justify-between text-[11px] font-medium text-[var(--ink-muted)] mb-1.5">
                  <span>Volume BGM</span>
                  <span className="font-mono tabular-nums text-[var(--ink)]">
                    {Math.round((editableProps.bgmVolume ?? 0.42) * 100)}%
                  </span>
                </div>
                <input
                  type="range"
                  min={0}
                  max={1}
                  step={0.05}
                  value={editableProps.bgmVolume ?? 0.42}
                  onChange={(e) => setEditableProps((p) => ({ ...p, bgmVolume: Number(e.target.value) }))}
                  className="studio-range"
                />
              </label>

              <label className="block">
                <div className="flex items-center justify-between text-[11px] font-medium text-[var(--ink-muted)] mb-1.5">
                  <span>Volume Voiceover</span>
                  <span className="font-mono tabular-nums text-[var(--ink)]">
                    {Math.round((editableProps.voiceoverVolume ?? 0.96) * 100)}%
                  </span>
                </div>
                <input
                  type="range"
                  min={0}
                  max={1}
                  step={0.05}
                  value={editableProps.voiceoverVolume ?? 0.96}
                  onChange={(e) =>
                    setEditableProps((p) => ({ ...p, voiceoverVolume: Number(e.target.value) }))
                  }
                  className="studio-range"
                />
              </label>
            </div>

            {!hasEdlClips && (
              <div className="grid grid-cols-1 gap-2.5 pt-1 border-t border-[var(--border)]">
                <label className="flex flex-col gap-1 text-[11px] font-medium text-[var(--ink-muted)]">
                  <span>Badge Hook</span>
                  <input
                    type="text"
                    value={editableProps.badgeText ?? ''}
                    onChange={(e) => setEditableProps((p) => ({ ...p, badgeText: e.target.value }))}
                    className="min-h-[42px] px-3 py-1.5 text-xs text-[var(--ink)]"
                  />
                </label>
                <label className="flex flex-col gap-1 text-[11px] font-medium text-[var(--ink-muted)]">
                  <span>Judul Utama</span>
                  <input
                    type="text"
                    value={editableProps.title ?? ''}
                    onChange={(e) => setEditableProps((p) => ({ ...p, title: e.target.value }))}
                    className="min-h-[42px] px-3 py-1.5 text-xs text-[var(--ink)]"
                  />
                </label>
                <label className="flex flex-col gap-1 text-[11px] font-medium text-[var(--ink-muted)]">
                  <span>Subjudul</span>
                  <input
                    type="text"
                    value={editableProps.subtitle ?? ''}
                    onChange={(e) => setEditableProps((p) => ({ ...p, subtitle: e.target.value }))}
                    className="min-h-[42px] px-3 py-1.5 text-xs text-[var(--ink)]"
                  />
                </label>
                <label className="flex flex-col gap-1 text-[11px] font-medium text-[var(--ink-muted)]">
                  <span>Label CTA</span>
                  <input
                    type="text"
                    value={editableProps.ctaLabel ?? ''}
                    onChange={(e) => setEditableProps((p) => ({ ...p, ctaLabel: e.target.value }))}
                    className="min-h-[42px] px-3 py-1.5 text-xs text-[var(--ink)]"
                  />
                </label>
              </div>
            )}
          </section>

          <section
            className={`studio-panel rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-4 shadow-soft ${
              activeTab === 'scenes' ? 'block' : 'hidden lg:block'
            }`}
          >
            <div className="flex items-center justify-between gap-2 mb-3">
              <div className="flex items-center gap-2 text-xs font-bold text-[var(--ink)]">
                <Layers className="w-4 h-4 text-[var(--ink-muted)]" />
                <span>
                  {hasEdlClips
                    ? `Struktur ${timelineMarkers.length} Segmen`
                    : `Struktur ${timelineMarkers.length} Adegan`}
                </span>
              </div>
              <span className="text-[11px] font-mono tabular-nums text-[var(--ink-muted)]">
                {effectiveDurationFrames}f • {(effectiveDurationFrames / effectiveFps).toFixed(1)}s
              </span>
            </div>

            <div className="space-y-1.5">
              {timelineMarkers.map((sc, idx) => {
                const start = sc.from ?? 0;
                const dur = sc.durationInFrames ?? 60;
                return (
                  <button
                    key={`${sc.name}-${idx}`}
                    type="button"
                    onClick={() => playerRef.current?.seekTo(start)}
                    className="w-full min-h-[48px] px-3 py-2 rounded-xl border border-[var(--border)] bg-[var(--surface-elevated)] hover:bg-[var(--surface-subtle)] flex items-center justify-between gap-3 text-left active:scale-[0.99]"
                  >
                    <div className="flex items-center gap-2.5 min-w-0">
                      <span
                        style={{ background: twoColorGradient }}
                        className="w-6 h-6 rounded-lg text-white font-mono text-[10px] font-bold grid place-items-center shrink-0"
                      >
                        {String(idx + 1).padStart(2, '0')}
                      </span>
                      <span className="text-xs font-semibold text-[var(--ink)] truncate">
                        {sc.name}
                      </span>
                    </div>
                    <span className="font-mono text-[11px] tabular-nums text-[var(--ink-muted)] shrink-0">
                      {start}f • {(dur / effectiveFps).toFixed(1)}s
                    </span>
                  </button>
                );
              })}
            </div>
          </section>
        </aside>
      </main>
    </div>
  );
}
