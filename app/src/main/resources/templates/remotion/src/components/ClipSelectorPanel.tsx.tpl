import React, { memo } from 'react';
import {
  Check,
  CheckCircle2,
  Clock,
  Download,
  Film,
  Flame,
  Gauge,
  Loader2,
  Square,
  XCircle,
} from 'lucide-react';
import { getEdlTotalFrames, type EdlClipSpec } from '../remotion/edl';
import type { MainVideoProps, VideoGenreProfile } from '../remotion/types';

export interface ClipRenderMeta {
  fileName: string;
  publicUrl: string;
  sizeLabel?: string;
  compositionId?: string;
  clipId?: string | null;
  renderedProps?: Partial<MainVideoProps> | null;
  rendersByClip?: Record<string, ClipRenderMeta>;
}

export interface ClipJobStatus {
  status: 'idle' | 'queued' | 'rendering' | 'done' | 'error';
  progress?: number;
  error?: string | null;
}

export interface BatchRenderState {
  active: boolean;
  total: number;
  completed: number;
  failed: number;
  currentIndex: number;
  currentClipId: string | null;
  summary: string | null;
}

const GENRE_LABELS: Record<VideoGenreProfile, string> = {
  education: 'Edukasi',
  meme: 'Meme',
  podcast: 'Podcast',
  cinematic: 'Cinematic',
};

function formatHookScore(score: number | undefined): string | null {
  if (typeof score !== 'number' || !Number.isFinite(score) || score <= 0) {
    return null;
  }
  if (score <= 10) {
    return `Hook ${Number(score.toFixed(1))}/10`;
  }
  return `Hook ${Math.min(100, Math.round(score))}`;
}

export interface ClipSelectorPanelProps {
  clips: readonly EdlClipSpec[];
  activeClipId: string | null;
  fps: number;
  fallbackFrames: number;
  activeClipHasProxy: boolean;
  useProxy: boolean;
  onToggleProxy: () => void;
  onSelectClip: (clipId: string) => void;
  selectedClipIds: readonly string[];
  onToggleSelectClip: (clipId: string) => void;
  onToggleSelectAll: () => void;
  rendersByClip: Record<string, ClipRenderMeta>;
  clipJobStatuses: Record<string, ClipJobStatus>;
  batchState: BatchRenderState;
  isRendering: boolean;
  onStartBatchRender: () => void;
  onCancelRender: () => void;
  onDownloadClip: (meta: ClipRenderMeta) => void;
  accentHex: string;
  twoColorGradient: string;
}

export const ClipSelectorPanel = memo(function ClipSelectorPanel({
  clips,
  activeClipId,
  fps,
  fallbackFrames,
  activeClipHasProxy,
  useProxy,
  onToggleProxy,
  onSelectClip,
  selectedClipIds,
  onToggleSelectClip,
  onToggleSelectAll,
  rendersByClip,
  clipJobStatuses,
  batchState,
  isRendering,
  onStartBatchRender,
  onCancelRender,
  onDownloadClip,
  accentHex,
  twoColorGradient,
}: ClipSelectorPanelProps) {
  if (clips.length === 0) {
    return null;
  }

  const showBatchControls = clips.length > 1;
  const selectedSet = new Set(selectedClipIds);
  const allSelected = showBatchControls && clips.every((c) => selectedSet.has(c.id));
  const selectedCount = clips.filter((c) => selectedSet.has(c.id)).length;
  const safeFps = Math.max(1, fps);

  const batchPct =
    batchState.active && batchState.total > 0
      ? Math.min(
          100,
          Math.max(
            4,
            Math.round(
              ((batchState.completed + batchState.failed + (clipJobStatuses[batchState.currentClipId ?? '']?.progress ?? 5) / 100) /
                batchState.total) *
                100,
            ),
          ),
        )
      : 0;

  return (
    <div className="studio-panel rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-3.5 sm:p-4 shadow-soft flex flex-col gap-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2 min-w-0">
          <div
            style={{ background: twoColorGradient }}
            className="w-7 h-7 rounded-lg text-white flex items-center justify-center shrink-0"
          >
            <Film className="w-3.5 h-3.5" />
          </div>
          <div className="min-w-0">
            <div className="text-xs font-bold text-[var(--ink)] truncate">
              Kandidat Klip ({clips.length})
            </div>
            <div className="text-[11px] text-[var(--ink-muted)] truncate">
              {showBatchControls
                ? 'Pilih klip untuk preview atau ekspor MP4 berurutan'
                : 'Klip EDL aktif siap preview & render MP4'}
            </div>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-1.5">
          {activeClipHasProxy && (
            <button
              type="button"
              onClick={onToggleProxy}
              aria-pressed={useProxy}
              title="Proxy mempercepat preview browser; render MP4 selalu Full HD"
              style={useProxy ? { borderColor: accentHex } : undefined}
              className={`min-h-[44px] sm:min-h-[36px] px-2.5 rounded-xl border text-[11px] font-semibold flex items-center gap-1.5 active:scale-[0.98] ${
                useProxy
                  ? 'bg-[var(--surface-elevated)] text-[var(--ink)]'
                  : 'bg-[var(--surface)] border-[var(--border)] text-[var(--ink-muted)] hover:text-[var(--ink)]'
              }`}
            >
              <Gauge className="w-3.5 h-3.5 shrink-0" />
              <span>{useProxy ? 'Proxy 480p' : 'Full HD'}</span>
            </button>
          )}

          {showBatchControls && !isRendering && (
            <>
              <button
                type="button"
                onClick={onToggleSelectAll}
                className="min-h-[44px] sm:min-h-[36px] px-2.5 rounded-xl border border-[var(--border)] bg-[var(--surface-elevated)] hover:bg-[var(--surface-subtle)] text-[var(--ink)] text-[11px] font-semibold active:scale-[0.98]"
              >
                {allSelected ? 'Hapus Pilihan' : 'Pilih Semua'}
              </button>
              <button
                type="button"
                onClick={onStartBatchRender}
                disabled={selectedCount === 0}
                style={selectedCount > 0 ? { background: twoColorGradient } : undefined}
                className={`min-h-[44px] sm:min-h-[36px] px-3 rounded-xl text-[11px] font-semibold flex items-center gap-1.5 active:scale-[0.98] disabled:opacity-50 ${
                  selectedCount > 0
                    ? 'text-white shadow-sm'
                    : 'border border-[var(--border)] bg-[var(--surface-subtle)] text-[var(--ink-muted)]'
                }`}
              >
                <Download className="w-3.5 h-3.5 shrink-0" />
                <span>
                  {selectedCount === clips.length
                    ? `Render Semua (${selectedCount})`
                    : `Render ${selectedCount} Klip`}
                </span>
              </button>
            </>
          )}

          {isRendering && (
            <button
              type="button"
              onClick={onCancelRender}
              aria-label="Batalkan proses render"
              className="min-h-[44px] sm:min-h-[36px] px-3 rounded-xl border border-rose-500/40 bg-rose-500/10 hover:bg-rose-500/20 text-rose-400 text-[11px] font-semibold flex items-center gap-1.5 active:scale-[0.98]"
            >
              <Square className="w-3 h-3 shrink-0" />
              <span>Batalkan</span>
            </button>
          )}
        </div>
      </div>

      {batchState.active && (
        <div className="rounded-xl border border-[var(--border)] bg-[var(--surface-elevated)] px-3 py-2 flex flex-col gap-1.5">
          <div className="flex items-center justify-between gap-2 text-[11px] font-semibold text-[var(--ink)]">
            <span className="flex items-center gap-1.5 truncate">
              <Loader2 className="w-3.5 h-3.5 animate-spin shrink-0" />
              <span>
                Batch: Klip {Math.min(batchState.total, batchState.currentIndex + 1)}/{batchState.total}
              </span>
            </span>
            <span className="font-mono tabular-nums shrink-0">{batchPct}%</span>
          </div>
          <div className="w-full h-1.5 rounded-full bg-[var(--surface-subtle)] overflow-hidden">
            <div
              style={{ width: `${batchPct}%`, background: twoColorGradient }}
              className="h-full rounded-full"
            />
          </div>
        </div>
      )}

      {!batchState.active && batchState.summary && (
        <div className="rounded-xl border border-[var(--border)] bg-[var(--surface-elevated)] px-3 py-2 text-[11px] font-medium text-[var(--ink)]">
          {batchState.summary}
        </div>
      )}

      <div className="grid grid-cols-1 sm:grid-cols-2 xl:grid-cols-3 gap-2">
        {clips.map((clip, idx) => {
          const isActive = clip.id === activeClipId;
          const isSelected = selectedSet.has(clip.id);
          const totalFrames = getEdlTotalFrames(clip, safeFps, fallbackFrames);
          const durSec = (totalFrames / safeFps).toFixed(1);
          const hookLabel = formatHookScore(clip.hookScore);
          const genreLabel = clip.genreProfile ? GENRE_LABELS[clip.genreProfile] : null;
          const job = clipJobStatuses[clip.id];
          const renderedMeta = rendersByClip[clip.id] ?? null;

          return (
            <div
              key={clip.id}
              style={isActive ? { borderColor: accentHex } : undefined}
              className={`rounded-xl border p-2.5 flex flex-col gap-2 ${
                isActive
                  ? 'bg-[var(--surface-elevated)]'
                  : 'bg-[var(--surface)] border-[var(--border)] hover:bg-[var(--surface-elevated)]'
              }`}
            >
              <div className="flex items-start gap-2">
                {showBatchControls && (
                  <button
                    type="button"
                    role="checkbox"
                    aria-checked={isSelected}
                    aria-label={`Pilih ${clip.title || `Klip ${idx + 1}`} untuk batch render`}
                    disabled={isRendering}
                    onClick={() => onToggleSelectClip(clip.id)}
                    className="min-w-[44px] min-h-[44px] -m-2 flex items-center justify-center shrink-0 disabled:opacity-50"
                  >
                    <span
                      style={isSelected ? { background: twoColorGradient } : undefined}
                      className={`w-5 h-5 rounded-md border flex items-center justify-center ${
                        isSelected
                          ? 'border-transparent text-white'
                          : 'border-[var(--border)] bg-[var(--surface)]'
                      }`}
                    >
                      {isSelected && <Check className="w-3.5 h-3.5" />}
                    </span>
                  </button>
                )}

                <button
                  type="button"
                  onClick={() => onSelectClip(clip.id)}
                  aria-pressed={isActive}
                  className="flex-1 min-w-0 min-h-[44px] text-left flex flex-col justify-center gap-1"
                >
                  <div className="flex items-center gap-1.5 min-w-0">
                    <span
                      style={isActive ? { background: twoColorGradient } : undefined}
                      className={`px-1.5 py-0.5 rounded-md font-mono text-[10px] font-bold shrink-0 ${
                        isActive
                          ? 'text-white'
                          : 'bg-[var(--surface-subtle)] text-[var(--ink-muted)]'
                      }`}
                    >
                      #{idx + 1}
                    </span>
                    <span className="text-xs font-bold text-[var(--ink)] truncate">
                      {clip.title || `Klip ${idx + 1}`}
                    </span>
                  </div>

                  {clip.hookReason && clip.hookReason.trim().length > 0 && (
                    <div className="text-[11px] text-[var(--ink-muted)] truncate">
                      {clip.hookReason.trim()}
                    </div>
                  )}

                  <div className="flex flex-wrap items-center gap-1 text-[10px] font-semibold">
                    {hookLabel && (
                      <span className="inline-flex items-center gap-0.5 px-1.5 py-0.5 rounded-md bg-amber-500/15 text-amber-400">
                        <Flame className="w-2.5 h-2.5" />
                        <span>{hookLabel}</span>
                      </span>
                    )}
                    {genreLabel && (
                      <span className="px-1.5 py-0.5 rounded-md bg-[var(--surface-subtle)] text-[var(--ink-muted)]">
                        {genreLabel}
                      </span>
                    )}
                    <span className="inline-flex items-center gap-0.5 px-1.5 py-0.5 rounded-md bg-[var(--surface-subtle)] text-[var(--ink-muted)] font-mono tabular-nums">
                      <Clock className="w-2.5 h-2.5" />
                      <span>{durSec}s</span>
                    </span>
                  </div>
                </button>
              </div>

              <div className="flex items-center justify-between gap-2 pt-1.5 border-t border-[var(--border)]">
                <div className="text-[10px] font-semibold flex items-center gap-1 min-w-0 truncate">
                  {job?.status === 'rendering' ? (
                    <span className="inline-flex items-center gap-1 text-sky-400">
                      <Loader2 className="w-3 h-3 animate-spin shrink-0" />
                      <span className="font-mono tabular-nums">Merender {job.progress ?? 0}%</span>
                    </span>
                  ) : job?.status === 'queued' ? (
                    <span className="inline-flex items-center gap-1 text-[var(--ink-muted)]">
                      <Clock className="w-3 h-3 shrink-0" />
                      <span>Antre</span>
                    </span>
                  ) : job?.status === 'error' ? (
                    <span
                      title={job.error || 'Render gagal'}
                      className="inline-flex items-center gap-1 text-rose-400 truncate"
                    >
                      <XCircle className="w-3 h-3 shrink-0" />
                      <span className="truncate">{job.error || 'Gagal'}</span>
                    </span>
                  ) : renderedMeta ? (
                    <span className="inline-flex items-center gap-1 text-emerald-400 truncate">
                      <CheckCircle2 className="w-3 h-3 shrink-0" />
                      <span className="truncate">
                        MP4 Siap{renderedMeta.sizeLabel ? ` • ${renderedMeta.sizeLabel}` : ''}
                      </span>
                    </span>
                  ) : (
                    <span className="text-[var(--ink-muted)]">Belum render</span>
                  )}
                </div>

                {renderedMeta?.publicUrl && (
                  <button
                    type="button"
                    onClick={(e) => {
                      e.stopPropagation();
                      onDownloadClip(renderedMeta);
                    }}
                    aria-label={`Unduh ${renderedMeta.fileName || clip.title}`}
                    className="min-h-[44px] sm:min-h-[32px] px-2.5 -my-1.5 sm:my-0 rounded-lg border border-[var(--border)] bg-[var(--surface)] hover:bg-[var(--surface-subtle)] text-[var(--ink)] text-[10px] font-semibold inline-flex items-center gap-1 shrink-0 active:scale-[0.98]"
                  >
                    <Download className="w-3 h-3" />
                    <span>Unduh</span>
                  </button>
                )}
              </div>
            </div>
          );
        })}
      </div>
    </div>
  );
});
