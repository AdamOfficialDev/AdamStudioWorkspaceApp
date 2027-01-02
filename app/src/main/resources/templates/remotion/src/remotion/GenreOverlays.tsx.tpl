import React, { useEffect, useMemo, useState, useSyncExternalStore } from 'react';
import { Lottie, type LottieAnimationData } from '@remotion/lottie';
import { evolvePath } from '@remotion/paths';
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
  inkColor: string;
}

const PRESET_META: Record<BuiltinStickerPreset, PresetBadgeMeta> = {
  fire: { defaultLabel: 'HOT', defaultColor: '#f97316', inkColor: '#111827' },
  check: { defaultLabel: 'VALID', defaultColor: '#22c55e', inkColor: '#052e16' },
  alert: { defaultLabel: 'WAIT', defaultColor: '#ef4444', inkColor: '#1f0909' },
  laugh: { defaultLabel: 'HAHA', defaultColor: '#facc15', inkColor: '#1e1b08' },
  sparkle: { defaultLabel: 'KEY', defaultColor: '#38bdf8', inkColor: '#082f49' },
  'arrow-up': { defaultLabel: 'NAIK', defaultColor: '#10b981', inkColor: '#022c22' },
  star: { defaultLabel: 'TOP', defaultColor: '#eab308', inkColor: '#1c1917' },
  mindblown: { defaultLabel: 'BOOM', defaultColor: '#a855f7', inkColor: '#1e1b4b' },
};

const renderExpressiveMotionStickerSvg = (
  preset: BuiltinStickerPreset,
  label: string,
  primaryColor: string,
  inkColor: string,
  localFrame: number,
  sizePx: number,
  fontFamily: string,
) => {
  const pulse = Math.sin(localFrame * 0.28);
  const rayScale = 0.88 + 0.16 * Math.abs(pulse);
  const wobble = Math.sin(localFrame * 0.34) * 5;
  const burstAngles = [0, 45, 90, 135, 180, 225, 270, 315];

  const renderArtwork = () => {
    switch (preset) {
      case 'fire':
        return (
          <g transform={`translate(100 72) scale(${(1 + pulse * 0.06).toFixed(3)} ${(1 - pulse * 0.05).toFixed(3)})`}>
            <path
              d="M0,-44 C18,-24 34,-6 30,18 C27,36 14,44 0,44 C-16,44 -29,34 -30,16 C-31,0 -18,-10 -12,-24 C-6,-14 -8,-4 -2,0 C-4,-18 -4,-30 0,-44 Z"
              fill={primaryColor}
              stroke={inkColor}
              strokeWidth="6"
              strokeLinejoin="round"
            />
            <path
              d="M0,-16 C10,-4 15,6 13,19 C11,29 5,33 0,33 C-6,33 -12,28 -12,18 C-12,8 -5,0 0,-16 Z"
              fill="#fef08a"
              stroke={inkColor}
              strokeWidth="4"
            />
          </g>
        );
      case 'check':
        return (
          <g transform={`translate(100 72) rotate(${(wobble * 0.4).toFixed(1)})`}>
            <circle cx="0" cy="0" r="42" fill={primaryColor} stroke={inkColor} strokeWidth="6" />
            <path
              d="M-20,2 L-6,16 L22,-16"
              fill="none"
              stroke="#ffffff"
              strokeWidth="12"
              strokeLinecap="round"
              strokeLinejoin="round"
            />
            <path
              d="M-20,2 L-6,16 L22,-16"
              fill="none"
              stroke={inkColor}
              strokeWidth="4"
              strokeLinecap="round"
              strokeLinejoin="round"
              opacity="0.2"
            />
          </g>
        );
      case 'alert':
        return (
          <g transform={`translate(100 74) rotate(${wobble.toFixed(1)})`}>
            <path
              d="M0,-44 L44,32 L-44,32 Z"
              fill={primaryColor}
              stroke={inkColor}
              strokeWidth="6"
              strokeLinejoin="round"
            />
            <rect x="-5" y="-18" width="10" height="24" rx="5" fill="#ffffff" />
            <circle cx="0" cy="17" r="6" fill="#ffffff" />
          </g>
        );
      case 'laugh':
        return (
          <g transform={`translate(100 72) rotate(${(wobble * 1.1).toFixed(1)}) scale(${(1 + pulse * 0.05).toFixed(3)})`}>
            <circle cx="0" cy="0" r="42" fill={primaryColor} stroke={inkColor} strokeWidth="6" />
            <path d="M-24,-10 L-10,-4 L-24,2" fill="none" stroke={inkColor} strokeWidth="6" strokeLinecap="round" strokeLinejoin="round" />
            <path d="M24,-10 L10,-4 L24,2" fill="none" stroke={inkColor} strokeWidth="6" strokeLinecap="round" strokeLinejoin="round" />
            <path d="M-24,10 Q0,34 24,10 Z" fill="#ffffff" stroke={inkColor} strokeWidth="5" strokeLinejoin="round" />
            <path d="M-36,-10 C-44,-2 -44,12 -34,14 C-28,15 -28,2 -36,-10 Z" fill="#38bdf8" stroke={inkColor} strokeWidth="3.5" />
            <path d="M36,-10 C44,-2 44,12 34,14 C28,15 28,2 36,-10 Z" fill="#38bdf8" stroke={inkColor} strokeWidth="3.5" />
          </g>
        );
      case 'sparkle':
        return (
          <g transform={`translate(100 72) scale(${rayScale.toFixed(3)})`}>
            <path
              d="M0,-44 Q8,-8 44,0 Q8,8 0,44 Q-8,8 -44,0 Q-8,-8 0,-44 Z"
              fill={primaryColor}
              stroke={inkColor}
              strokeWidth="6"
              strokeLinejoin="round"
            />
            <circle cx="0" cy="0" r="10" fill="#ffffff" stroke={inkColor} strokeWidth="4" />
          </g>
        );
      case 'arrow-up':
        return (
          <g transform={`translate(100 ${74 - Math.abs(pulse) * 6})`}>
            <path
              d="M-38,24 L-12,0 L4,14 L30,-20"
              fill="none"
              stroke={inkColor}
              strokeWidth="16"
              strokeLinecap="round"
              strokeLinejoin="round"
            />
            <path
              d="M-38,24 L-12,0 L4,14 L30,-20"
              fill="none"
              stroke={primaryColor}
              strokeWidth="9"
              strokeLinecap="round"
              strokeLinejoin="round"
            />
            <path
              d="M12,-22 L34,-24 L32,-2"
              fill="none"
              stroke={inkColor}
              strokeWidth="12"
              strokeLinecap="round"
              strokeLinejoin="round"
            />
            <path
              d="M12,-22 L34,-24 L32,-2"
              fill="none"
              stroke={primaryColor}
              strokeWidth="6"
              strokeLinecap="round"
              strokeLinejoin="round"
            />
          </g>
        );
      case 'star':
        return (
          <g transform={`translate(100 72) rotate(${(localFrame * 1.4).toFixed(1)}) scale(${(0.95 + pulse * 0.06).toFixed(3)})`}>
            <path
              d="M0,-44 L12,-14 L44,-14 L18,6 L28,38 L0,18 L-28,38 L-18,6 L-44,-14 L-12,-14 Z"
              fill={primaryColor}
              stroke={inkColor}
              strokeWidth="6"
              strokeLinejoin="round"
            />
            <circle cx="0" cy="-2" r="8" fill="#fef9c3" />
          </g>
        );
      case 'mindblown':
        return (
          <g transform={`translate(100 72) scale(${(0.94 + Math.abs(pulse) * 0.12).toFixed(3)})`}>
            <path
              d="M0,-48 L12,-20 L42,-30 L24,-4 L48,14 L18,16 L24,44 L0,24 L-24,44 L-18,16 L-48,14 L-24,-4 L-42,-30 L-12,-20 Z"
              fill={primaryColor}
              stroke={inkColor}
              strokeWidth="6"
              strokeLinejoin="round"
            />
            <path
              d="M-6,-22 L10,-22 L2,-2 L14,-2 L-8,26 L-2,4 L-14,4 Z"
              fill="#fef08a"
              stroke={inkColor}
              strokeWidth="4"
              strokeLinejoin="round"
            />
          </g>
        );
    }
  };

  return (
    <svg
      width={Math.round(sizePx * 1.25)}
      height={Math.round(sizePx * 1.05)}
      viewBox="0 0 200 168"
      style={{ overflow: 'visible', display: 'block' }}
    >
      {/* Animated comic action burst rays */}
      <g transform={`translate(100 72) scale(${rayScale.toFixed(3)})`}>
        {burstAngles.map((deg) => (
          <line
            key={deg}
            x1="54"
            y1="0"
            x2="68"
            y2="0"
            stroke={primaryColor}
            strokeWidth="5"
            strokeLinecap="round"
            transform={`rotate(${deg + localFrame * 0.8})`}
            opacity="0.88"
          />
        ))}
      </g>

      {renderArtwork()}

      {/* Hand-inked slanted ribbon label */}
      <g transform="translate(100 138) rotate(-3)">
        <rect
          x="-68"
          y="-20"
          width="136"
          height="38"
          rx="10"
          fill="#ffffff"
          stroke={inkColor}
          strokeWidth="6"
        />
        <rect
          x="-64"
          y="-16"
          width="128"
          height="30"
          rx="7"
          fill={inkColor}
        />
        <text
          x="0"
          y="6"
          textAnchor="middle"
          fontFamily={fontFamily}
          fontSize="22"
          fontWeight="900"
          letterSpacing="1.6"
          fill="#ffffff"
        >
          {label.slice(0, 10)}
        </text>
      </g>
    </svg>
  );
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
    config: { damping: Math.max(7, damping * 0.72), stiffness: stiffness * 1.15, mass },
  });
  const anticipation =
    localFrame < 3
      ? interpolate(localFrame, [0, 2], [0.82, 1.06], {
          extrapolateLeft: 'clamp',
          extrapolateRight: 'clamp',
        })
      : 1;
  const safeDur = Math.max(2, durationInFrames);
  const fadeStart = Math.max(1, safeDur - 5);
  const fadeEnd = Math.max(fadeStart + 0.01, safeDur);
  const fadeOut = interpolate(localFrame, [fadeStart, fadeEnd], [1, 0], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const opacity = Math.min(1, enter * 1.2) * fadeOut;
  const baseScale = interpolate(enter, [0, 1], [0.35, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  // Squash-and-stretch settle during entrance bounce
  const settleEnergy = Math.max(0, 1 - localFrame / Math.max(10, fps * 0.4));
  const squashOsc = Math.sin(localFrame * 0.65) * 0.12 * settleEnergy;
  const scaleX = baseScale * anticipation * (1 + squashOsc);
  const scaleY = baseScale * anticipation * (1 - squashOsc * 0.85);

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
      inkColor: '#0f172a',
    };
    const badgeColor = sticker.color?.trim() || meta.defaultColor;
    const badgeLabel = (sticker.label?.trim() || meta.defaultLabel).toUpperCase();
    const inkColor = surfacePalette?.isLight ? '#0f172a' : meta.inkColor;
    content = renderExpressiveMotionStickerSvg(
      preset,
      badgeLabel,
      badgeColor,
      inkColor,
      localFrame,
      pxSize,
      fontFamily,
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
        transform: `translate(-50%, -50%) rotate(${rot.toFixed(1)}deg) scale(${scaleX.toFixed(3)}, ${scaleY.toFixed(3)})`,
        transformOrigin: 'center center',
        opacity,
        pointerEvents: 'none',
      }}
    >
      {content}
    </div>
  );
};
