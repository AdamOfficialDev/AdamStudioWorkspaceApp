import React, { useEffect, useMemo, useState, useSyncExternalStore } from 'react';
import { Lottie, type LottieAnimationData } from '@remotion/lottie';
import { evolvePath } from '@remotion/paths';
import {
  AlertTriangle,
  CheckCircle2,
  Flame,
  Laugh,
  Sparkles,
  Star,
  TrendingUp,
  Zap,
} from 'lucide-react';
import {
  continueRender,
  delayRender,
  interpolate,
  spring,
  staticFile,
  useCurrentFrame,
  useVideoConfig,
} from 'remotion';
import rough from 'roughjs';
import type { ResolvedSurfacePalette } from './director';
import type {
  BuiltinStickerPreset,
  EdlAnnotationEvent,
  EdlStickerEvent,
} from './edl';

const PREVIEW_BLOB_CACHE_KEY = '__ADAM_PREVIEW_BLOB_CACHE__';
let previewBlobVersion = 0;
const previewBlobListeners = new Set<() => void>();

const getPreviewBlobCache = (): Map<string, string> => {
  const host = globalThis as Record<string, unknown>;
  const existing = host[PREVIEW_BLOB_CACHE_KEY];
  if (existing instanceof Map) {
    return existing as Map<string, string>;
  }
  const created = new Map<string, string>();
  host[PREVIEW_BLOB_CACHE_KEY] = created;
  return created;
};

const notifyPreviewBlobListeners = (): void => {
  previewBlobVersion += 1;
  previewBlobListeners.forEach((listener) => listener());
};

const subscribePreviewBlobCache = (listener: () => void): (() => void) => {
  previewBlobListeners.add(listener);
  return () => {
    previewBlobListeners.delete(listener);
  };
};

const getPreviewBlobVersionSnapshot = (): number => previewBlobVersion;

export const usePreviewBlobVersion = (): number =>
  useSyncExternalStore(
    subscribePreviewBlobCache,
    getPreviewBlobVersionSnapshot,
    () => 0,
  );

export const setPreviewBlobUrl = (key: string, blobUrl: string): void => {
  const trimmedKey = key.trim();
  const trimmedBlob = blobUrl.trim();
  if (!trimmedKey || !trimmedBlob) return;
  const cache = getPreviewBlobCache();
  if (cache.get(trimmedKey) === trimmedBlob) return;
  cache.set(trimmedKey, trimmedBlob);
  notifyPreviewBlobListeners();
};

export const clearPreviewBlobUrl = (key: string): void => {
  const trimmedKey = key.trim();
  if (!trimmedKey) return;
  const cache = getPreviewBlobCache();
  if (cache.delete(trimmedKey)) {
    notifyPreviewBlobListeners();
  }
};

export const clearAllPreviewBlobUrls = (): void => {
  const cache = getPreviewBlobCache();
  if (cache.size === 0) return;
  cache.clear();
  notifyPreviewBlobListeners();
};

export const resolveEdlMediaSrc = (rawPath: string): string => {
  const trimmed = rawPath.trim();
  const cache = getPreviewBlobCache();
  const directBlob = cache.get(trimmed);
  if (directBlob) {
    return directBlob;
  }
  const resolved = /^(https?:|data:|blob:|\/)/i.test(trimmed)
    ? trimmed
    : staticFile(trimmed.replace(/^public\//i, ''));
  return cache.get(resolved) || resolved;
};

const clamp01 = (v: number, fallback: number): number =>
  Number.isFinite(v) ? Math.max(0, Math.min(1, v)) : fallback;

const safeEvolveDash = (
  progress: number,
  d: string,
): { strokeDasharray?: string; strokeDashoffset?: number } => {
  if (!d || progress >= 0.999) {
    return {};
  }
  try {
    const evolved = evolvePath(Math.max(0.001, Math.min(1, progress)), d);
    return {
      strokeDasharray: evolved.strokeDasharray,
      strokeDashoffset: evolved.strokeDashoffset,
    };
  } catch {
    return {};
  }
};

interface GeneratedRoughPath {
  d: string;
  stroke: string;
  strokeWidth: number;
  fill: string;
}

export interface RoughAnnotationOverlayProps {
  annotation: EdlAnnotationEvent;
  index: number;
  durationInFrames: number;
  canvasWidth: number;
  canvasHeight: number;
  baseUnit: number;
  accentHex: string;
  fontFamily: string;
  surfacePalette?: ResolvedSurfacePalette;
}

export const RoughAnnotationOverlay: React.FC<RoughAnnotationOverlayProps> = ({
  annotation,
  index,
  durationInFrames,
  canvasWidth,
  canvasHeight,
  baseUnit,
  accentHex,
  fontFamily,
  surfacePalette,
}) => {
  const localFrame = useCurrentFrame();
  const safeDur = Math.max(2, durationInFrames);
  const drawFrames = Math.max(2, Math.min(12, Math.round(safeDur * 0.35)));
  const drawProgress = interpolate(localFrame, [0, drawFrames], [0, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const fadeStart = Math.max(1, safeDur - 5);
  const fadeEnd = Math.max(fadeStart + 0.01, safeDur);
  const fadeOut = interpolate(localFrame, [fadeStart, fadeEnd], [1, 0], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });

  const color = annotation.color?.trim() || accentHex;
  const strokeWidth = Math.max(
    2,
    annotation.strokeWidth ?? Math.round(baseUnit * 0.0075),
  );
  const roughness = Math.max(0.2, Math.min(3, annotation.roughness ?? 1.4));
  const seed = Math.max(1, Math.round(annotation.seed ?? (index + 1) * 17));

  const boxW = Math.max(24, Math.round(clamp01(annotation.width, 0.3) * canvasWidth));
  const boxH = Math.max(16, Math.round(clamp01(annotation.height, 0.12) * canvasHeight));
  const boxX = Math.round(clamp01(annotation.x, 0.5) * canvasWidth - boxW / 2);
  const boxY = Math.round(clamp01(annotation.y, 0.5) * canvasHeight - boxH / 2);
  const pad = Math.max(12, Math.ceil(strokeWidth * 3));
  const svgW = boxW + pad * 2;
  const svgH = boxH + pad * 2;

  const paths = useMemo<GeneratedRoughPath[]>(() => {
    const gen = rough.generator();
    const drawables: ReturnType<typeof gen.line>[] = [];
    const baseOpts = {
      stroke: color,
      strokeWidth,
      roughness,
      seed,
      bowing: 1.2,
    };

    switch (annotation.kind) {
      case 'circle': {
        const diameter = Math.max(16, Math.min(boxW, boxH));
        drawables.push(
          gen.circle(pad + boxW / 2, pad + boxH / 2, diameter, baseOpts),
        );
        break;
      }
      case 'ellipse': {
        drawables.push(
          gen.ellipse(pad + boxW / 2, pad + boxH / 2, boxW, boxH, baseOpts),
        );
        break;
      }
      case 'box': {
        drawables.push(gen.rectangle(pad, pad, boxW, boxH, baseOpts));
        break;
      }
      case 'underline': {
        const yMid = pad + boxH - Math.max(4, strokeWidth);
        drawables.push(gen.line(pad, yMid, pad + boxW, yMid, baseOpts));
        drawables.push(
          gen.line(
            pad + boxW * 0.06,
            yMid + strokeWidth * 0.9,
            pad + boxW * 0.94,
            yMid + strokeWidth * 0.5,
            { ...baseOpts, strokeWidth: Math.max(1.5, strokeWidth * 0.72), seed: seed + 3 },
          ),
        );
        break;
      }
      case 'highlight': {
        drawables.push(
          gen.rectangle(pad, pad, boxW, boxH, {
            stroke: 'none',
            strokeWidth: 0,
            fill: color,
            fillStyle: 'solid',
            roughness: Math.min(1.6, roughness),
            seed,
          }),
        );
        break;
      }
      case 'arrow': {
        const x1 = pad + boxW * 0.08;
        const y1 = pad + boxH * 0.85;
        const x2 = pad + boxW * 0.92;
        const y2 = pad + boxH * 0.18;
        const angle = Math.atan2(y2 - y1, x2 - x1);
        const headLen = Math.max(14, Math.min(38, Math.hypot(x2 - x1, y2 - y1) * 0.28));
        drawables.push(gen.line(x1, y1, x2, y2, baseOpts));
        drawables.push(
          gen.line(
            x2,
            y2,
            x2 - headLen * Math.cos(angle - Math.PI / 6),
            y2 - headLen * Math.sin(angle - Math.PI / 6),
            { ...baseOpts, seed: seed + 5 },
          ),
        );
        drawables.push(
          gen.line(
            x2,
            y2,
            x2 - headLen * Math.cos(angle + Math.PI / 6),
            y2 - headLen * Math.sin(angle + Math.PI / 6),
            { ...baseOpts, seed: seed + 9 },
          ),
        );
        break;
      }
    }

    const collected: GeneratedRoughPath[] = [];
    for (const drawable of drawables) {
      const infoList = gen.toPaths(drawable);
      for (const info of infoList) {
        collected.push({
          d: info.d,
          stroke: info.stroke,
          strokeWidth: info.strokeWidth,
          fill: info.fill ?? 'none',
        });
      }
    }
    return collected;
  }, [annotation.kind, boxH, boxW, color, pad, roughness, seed, strokeWidth]);

  if (drawProgress <= 0 || fadeOut <= 0.001) {
    return null;
  }

  const isHighlight = annotation.kind === 'highlight';
  const labelText = annotation.label?.trim() ?? '';
  const labelFontSize = Math.max(14, Math.round(baseUnit * 0.022));

  return (
    <div
      style={{
        position: 'absolute',
        left: boxX - pad,
        top: boxY - pad,
        width: svgW,
        height: svgH,
        pointerEvents: 'none',
        opacity: fadeOut,
      }}
    >
      <svg
        width={svgW}
        height={svgH}
        viewBox={`0 0 ${svgW} ${svgH}`}
        style={{
          display: 'block',
          overflow: 'visible',
          clipPath: isHighlight
            ? `inset(0 ${((1 - drawProgress) * 100).toFixed(1)}% 0 0)`
            : undefined,
        }}
      >
        {paths.map((p, pIdx) => {
          const isFillOnly = p.stroke === 'none' || p.strokeWidth <= 0;
          if (isFillOnly) {
            return (
              <path
                key={pIdx}
                d={p.d}
                fill={p.fill}
                stroke="none"
                fillOpacity={isHighlight ? 0.32 : drawProgress * 0.32}
              />
            );
          }
          const segmentStart = paths.length > 1 ? (pIdx / paths.length) * 0.55 : 0;
          const segmentSpan = Math.max(0.2, 1 - segmentStart);
          const localProgress = Math.max(
            0,
            Math.min(1, (drawProgress - segmentStart) / segmentSpan),
          );
          if (localProgress <= 0.001) {
            return null;
          }
          const dash = safeEvolveDash(localProgress, p.d);
          return (
            <path
              key={pIdx}
              d={p.d}
              fill="none"
              stroke={p.stroke}
              strokeWidth={p.strokeWidth}
              strokeLinecap="round"
              strokeLinejoin="round"
              strokeDasharray={dash.strokeDasharray}
              strokeDashoffset={dash.strokeDashoffset}
            />
          );
        })}
      </svg>
      {labelText.length > 0 ? (
        <div
          style={{
            position: 'absolute',
            left: '50%',
            top: Math.max(0, pad - labelFontSize - 18),
            transform: 'translateX(-50%)',
            backgroundColor: surfacePalette?.cardBg || 'rgba(11, 15, 28, 0.94)',
            border: `2px solid ${color}`,
            borderRadius: 999,
            padding: '4px 14px',
            color: surfacePalette?.textPrimary || '#f8fafc',
            fontFamily,
            fontSize: labelFontSize,
            fontWeight: 800,
            whiteSpace: 'nowrap',
            opacity: Math.min(1, drawProgress * 1.4),
          }}
        >
          {labelText}
        </div>
      ) : null}
    </div>
  );
};

interface PresetBadgeMeta {
  defaultLabel: string;
  defaultColor: string;
}

const PRESET_META: Record<BuiltinStickerPreset, PresetBadgeMeta> = {
  fire: { defaultLabel: 'HOT', defaultColor: '#f97316' },
  check: { defaultLabel: 'VALID', defaultColor: '#22c55e' },
  alert: { defaultLabel: 'WAIT', defaultColor: '#ef4444' },
  laugh: { defaultLabel: 'HAHA', defaultColor: '#facc15' },
  sparkle: { defaultLabel: 'KEY', defaultColor: '#38bdf8' },
  'arrow-up': { defaultLabel: 'NAIK', defaultColor: '#10b981' },
  star: { defaultLabel: 'TOP', defaultColor: '#eab308' },
  mindblown: { defaultLabel: 'BOOM', defaultColor: '#a855f7' },
};

const renderPresetIcon = (preset: BuiltinStickerPreset, size: number, color: string) => {
  const props = { size, color, strokeWidth: 2.6 };
  switch (preset) {
    case 'fire':
      return <Flame {...props} />;
    case 'check':
      return <CheckCircle2 {...props} />;
    case 'alert':
      return <AlertTriangle {...props} />;
    case 'laugh':
      return <Laugh {...props} />;
    case 'sparkle':
      return <Sparkles {...props} />;
    case 'arrow-up':
      return <TrendingUp {...props} />;
    case 'star':
      return <Star {...props} />;
    case 'mindblown':
      return <Zap {...props} />;
  }
};

export interface LottieOrPresetStickerOverlayProps {
  sticker: EdlStickerEvent;
  durationInFrames: number;
  canvasWidth: number;
  canvasHeight: number;
  baseUnit: number;
  accentHex: string;
  secondaryHex: string;
  fontFamily: string;
  damping: number;
  stiffness: number;
  mass: number;
  surfacePalette?: ResolvedSurfacePalette;
}

export const LottieOrPresetStickerOverlay: React.FC<
  LottieOrPresetStickerOverlayProps
> = ({
  sticker,
  durationInFrames,
  canvasWidth,
  canvasHeight,
  baseUnit,
  accentHex,
  secondaryHex,
  fontFamily,
  damping,
  stiffness,
  mass,
  surfacePalette,
}) => {
  const localFrame = useCurrentFrame();
  const { fps } = useVideoConfig();

  const hasInlineLottie = Boolean(
    sticker.animationData && typeof sticker.animationData === 'object',
  );
  const srcTrimmed = sticker.src?.trim() ?? '';
  const shouldFetchLottie = !hasInlineLottie && srcTrimmed.length > 0;

  const [remoteData, setRemoteData] = useState<LottieAnimationData | null>(null);
  const [remoteFailed, setRemoteFailed] = useState(false);
  const [renderHandle] = useState<number | null>(() =>
    shouldFetchLottie ? delayRender(`Loading Lottie sticker: ${srcTrimmed}`) : null,
  );

  useEffect(() => {
    if (renderHandle === null || !shouldFetchLottie) {
      return;
    }
    let cancelled = false;
    let settled = false;
    const finish = () => {
      if (!settled) {
        settled = true;
        continueRender(renderHandle);
      }
    };

    const controller = new AbortController();
    const timeoutId = globalThis.setTimeout(() => controller.abort(), 8000);

    fetch(resolveEdlMediaSrc(srcTrimmed), { signal: controller.signal })
      .then((res) => {
        if (!res.ok) {
          throw new Error(`HTTP ${res.status}`);
        }
        return res.json() as Promise<LottieAnimationData>;
      })
      .then((json) => {
        if (!cancelled) {
          setRemoteData(json);
        }
        finish();
      })
      .catch(() => {
        if (!cancelled) {
          setRemoteFailed(true);
        }
        finish();
      })
      .finally(() => {
        globalThis.clearTimeout(timeoutId);
      });

    return () => {
      cancelled = true;
      globalThis.clearTimeout(timeoutId);
      controller.abort();
      finish();
    };
  }, [renderHandle, shouldFetchLottie, srcTrimmed]);

  const enter = spring({
    frame: localFrame,
    fps,
    config: { damping: Math.max(8, damping * 0.85), stiffness, mass },
  });
  const safeDur = Math.max(2, durationInFrames);
  const fadeStart = Math.max(1, safeDur - 5);
  const fadeEnd = Math.max(fadeStart + 0.01, safeDur);
  const fadeOut = interpolate(localFrame, [fadeStart, fadeEnd], [1, 0], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const opacity = Math.min(1, enter) * fadeOut;
  const scaleVal = interpolate(enter, [0, 1], [0.45, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });

  if (opacity <= 0.001) {
    return null;
  }

  const sizeRatio =
    sticker.size !== undefined && Number.isFinite(sticker.size)
      ? Math.max(0.08, Math.min(0.45, sticker.size))
      : 0.16;
  const pxSize = Math.max(72, Math.round(baseUnit * sizeRatio));
  const posX = Math.round(clamp01(sticker.x, 0.5) * canvasWidth);
  const posY = Math.round(clamp01(sticker.y, 0.35) * canvasHeight);
  const rot = Number.isFinite(sticker.rotationDeg ?? 0) ? (sticker.rotationDeg ?? 0) : 0;

  const activeLottie: LottieAnimationData | null = hasInlineLottie
    ? (sticker.animationData as unknown as LottieAnimationData)
    : remoteData;

  const preset: BuiltinStickerPreset | null = sticker.preset
    ? sticker.preset
    : !shouldFetchLottie && !hasInlineLottie
      ? 'sparkle'
      : null;

  let content: React.ReactNode = null;
  if (activeLottie) {
    content = (
      <Lottie
        animationData={activeLottie}
        loop={sticker.loop ?? true}
        playbackRate={sticker.playbackRate ?? 1}
        style={{ width: pxSize, height: pxSize }}
      />
    );
  } else if (preset && (!shouldFetchLottie || remoteFailed)) {
    const meta = PRESET_META[preset] ?? {
      defaultLabel: 'NOTE',
      defaultColor: accentHex || secondaryHex,
    };
    const badgeColor = sticker.color?.trim() || meta.defaultColor;
    const badgeLabel = (sticker.label?.trim() || meta.defaultLabel).toUpperCase();
    const iconSize = Math.max(28, Math.round(pxSize * 0.42));
    const fontSize = Math.max(14, Math.round(pxSize * 0.18));
    content = (
      <div
        style={{
          minWidth: pxSize,
          minHeight: Math.round(pxSize * 0.62),
          padding: `${Math.round(pxSize * 0.14)}px ${Math.round(pxSize * 0.22)}px`,
          borderRadius: Math.round(pxSize * 0.24),
          backgroundColor: surfacePalette?.cardBg || 'rgba(11, 15, 28, 0.94)',
          border: `3px solid ${badgeColor}`,
          boxShadow: '0 10px 22px rgba(0, 0, 0, 0.38)',
          display: 'flex',
          flexDirection: 'row',
          alignItems: 'center',
          justifyContent: 'center',
          gap: Math.max(8, Math.round(pxSize * 0.1)),
          fontFamily,
        }}
      >
        {renderPresetIcon(preset, iconSize, badgeColor)}
        <span
          style={{
            fontSize,
            fontWeight: 900,
            letterSpacing: '0.06em',
            color: surfacePalette?.textPrimary || '#f8fafc',
            lineHeight: 1,
            whiteSpace: 'nowrap',
          }}
        >
          {badgeLabel}
        </span>
      </div>
    );
  }

  if (!content) {
    return null;
  }

  return (
    <div
      style={{
        position: 'absolute',
        left: posX,
        top: posY,
        transform: `translate(-50%, -50%) rotate(${rot.toFixed(1)}deg) scale(${scaleVal.toFixed(3)})`,
        opacity,
        pointerEvents: 'none',
      }}
    >
      {content}
    </div>
  );
};
