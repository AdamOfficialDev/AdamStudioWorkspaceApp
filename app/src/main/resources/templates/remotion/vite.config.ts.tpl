import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import path from 'path';
import fs from 'fs';
import crypto from 'crypto';
import os from 'os';
import { spawn, spawnSync, type ChildProcess } from 'child_process';
import type { IncomingMessage, ServerResponse } from 'http';

interface RenderJobState {
  status: 'idle' | 'rendering' | 'done' | 'error';
  progress: number;
  stage: string;
  error: string | null;
  clipId: string | null;
  latest: Record<string, unknown> | null;
  output: Record<string, unknown> | null;
  rendersByClip: Record<string, Record<string, unknown>>;
  updatedAt: number;
}

const sanitizeRenderSlug = (raw: unknown): string =>
  String(raw || '')
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9_-]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 48);

const readExistingRendersByClip = (
  pubRendersDir: string,
): Record<string, Record<string, unknown>> => {
  try {
    const metaPath = path.join(pubRendersDir, 'latest.json');
    if (!fs.existsSync(metaPath)) return {};
    const parsed = JSON.parse(fs.readFileSync(metaPath, 'utf8')) as {
      rendersByClip?: unknown;
    };
    if (!parsed || typeof parsed.rendersByClip !== 'object' || !parsed.rendersByClip) {
      return {};
    }
    const entries = Object.entries(
      parsed.rendersByClip as Record<string, Record<string, unknown>>,
    ).slice(-50);
    return Object.fromEntries(entries);
  } catch {
    return {};
  }
};

const hashLargeMediaFile = (h: crypto.Hash, rel: string, full: string, size: number): void => {
  const SAMPLE_BYTES = 65536;
  h.update(`${rel}:${size}:`);
  const fd = fs.openSync(full, 'r');
  try {
    const head = Buffer.alloc(Math.min(SAMPLE_BYTES, size));
    fs.readSync(fd, head, 0, head.length, 0);
    h.update(head);
    if (size > SAMPLE_BYTES) {
      const tailLen = Math.min(SAMPLE_BYTES, size - SAMPLE_BYTES);
      const tail = Buffer.alloc(tailLen);
      fs.readSync(fd, tail, 0, tailLen, size - tailLen);
      h.update(tail);
    }
  } finally {
    fs.closeSync(fd);
  }
  h.update('\n');
};

const canonicalizeJson = (value: unknown): string => {
  if (value === null || value === undefined) return 'null';
  if (Array.isArray(value)) return `[${value.map(canonicalizeJson).join(',')}]`;
  if (typeof value === 'object') {
    const obj = value as Record<string, unknown>;
    const keys = Object.keys(obj).sort();
    return `{${keys.map((k) => `${JSON.stringify(k)}:${canonicalizeJson(obj[k])}`).join(',')}}`;
  }
  return JSON.stringify(value);
};

const readStaticCompositionFrames = (rootDir: string, compId: string): number => {
  try {
    const candidates = [
      path.join(rootDir, 'src', 'remotion', 'Root.tsx'),
      path.join(rootDir, 'src', 'remotion', 'Root.jsx'),
    ];
    for (const file of candidates) {
      if (!fs.existsSync(file)) continue;
      const content = fs.readFileSync(file, 'utf8');
      const tags = content.match(/<Composition\b[\s\S]*?\/>/g) || [];
      for (const tag of tags) {
        const idMatch = /\bid\s*=\s*["']([^"']+)["']/.exec(tag);
        if (idMatch && idMatch[1] === compId) {
          const durMatch = /\bdurationInFrames\s*=\s*\{(\d+)\}/.exec(tag);
          if (durMatch) {
            const parsed = Number(durMatch[1]);
            if (Number.isFinite(parsed) && parsed > 0) return parsed;
          }
        }
      }
    }
  } catch {
    // Ignore static parse error
  }
  return 0;
};

const computeRemotionSourceHash = (rootDir: string): string => {
  try {
    const h = crypto.createHash('sha256');
    const skipDirs = new Set(['renders', '.adam-media', 'raw', 'node_modules', '.git', '.remotion', 'out', 'dist']);
    const walk = (rel: string) => {
      const full = path.join(rootDir, rel);
      if (!fs.existsSync(full)) return;
      const st = fs.statSync(full);
      if (st.isDirectory()) {
        for (const name of fs.readdirSync(full).sort()) {
          if (skipDirs.has(name)) continue;
          walk(path.join(rel, name));
        }
      } else if (st.size > 2 * 1024 * 1024) {
        hashLargeMediaFile(h, rel, full, st.size);
      } else {
        h.update(`${rel}:${st.size}:`);
        h.update(fs.readFileSync(full));
        h.update('\n');
      }
    };
    ['package.json', 'remotion.config.ts', 'remotion.config.mjs', 'src', 'public'].forEach(walk);
    return h.digest('hex');
  } catch {
    return '';
  }
};

const computeSafeConcurrency = (rootDir: string): number | null => {
  try {
    for (const cfgName of ['remotion.config.ts', 'remotion.config.mjs']) {
      const cfgPath = path.join(rootDir, cfgName);
      if (fs.existsSync(cfgPath) && /setConcurrency\s*\(/.test(fs.readFileSync(cfgPath, 'utf8'))) {
        return null;
      }
    }
    let memMb = Math.floor(os.totalmem() / (1024 * 1024));
    if (fs.existsSync('/sys/fs/cgroup/memory.max')) {
      const cgRaw = fs.readFileSync('/sys/fs/cgroup/memory.max', 'utf8').trim();
      const cgVal = /^\d+$/.test(cgRaw) ? Math.floor(Number(cgRaw) / (1024 * 1024)) : 0;
      if (cgVal > 0 && (memMb <= 0 || cgVal < memMb)) memMb = cgVal;
    }
    const cpus = Math.max(1, os.cpus().length || 2);
    if (memMb > 0 && memMb < 9216) return 1;
    return Math.min(2, cpus);
  } catch {
    return 1;
  }
};

const CHUNK_SIZE = 300;
const SUB_CHUNK_SIZE = 150;

const cleanTempRemotionDirs = (): void => {
  try {
    const tmpDir = os.tmpdir();
    for (const entry of fs.readdirSync(tmpDir)) {
      if (entry.startsWith('remotion-') || entry.startsWith('react-motion-render')) {
        fs.rmSync(path.join(tmpDir, entry), { recursive: true, force: true });
      }
    }
  } catch {
    // Best-effort temp cleanup
  }
};

const getDiskFreeMb = (targetDir: string): number => {
  try {
    const res = spawnSync('df', ['-Pm', targetDir], { encoding: 'utf8' });
    if (res.status !== 0 || !res.stdout) return 0;
    const lines = res.stdout.trim().split('\n');
    if (lines.length < 2) return 0;
    const parts = lines[1].trim().split(/\s+/);
    const val = Number(parts[3] || '0');
    return Number.isFinite(val) ? val : 0;
  } catch {
    return 0;
  }
};

const hasFfmpegBin = (): boolean => {
  try {
    const res = spawnSync('ffmpeg', ['-version'], { stdio: 'ignore' });
    return res.status === 0;
  } catch {
    return false;
  }
};

const fileHasAudioStream = (filePath: string): boolean => {
  try {
    if (!fs.existsSync(filePath) || fs.statSync(filePath).size <= 0) return false;
    const res = spawnSync(
      'ffprobe',
      [
        '-v',
        'error',
        '-select_streams',
        'a',
        '-show_entries',
        'stream=codec_type',
        '-of',
        'csv=p=0',
        filePath,
      ],
      { encoding: 'utf8' },
    );
    return res.status === 0 && String(res.stdout || '').trim().length > 0;
  } catch {
    return false;
  }
};

const isNonEmptyFile = (filePath: string): boolean => {
  try {
    return fs.existsSync(filePath) && fs.statSync(filePath).size > 0;
  } catch {
    return false;
  }
};

const readTextTrimmed = (filePath: string): string => {
  try {
    return fs.existsSync(filePath) ? fs.readFileSync(filePath, 'utf8').trim() : '';
  } catch {
    return '';
  }
};

const writeAtomicText = (filePath: string, content: string): void => {
  const tmp = `${filePath}.tmp`;
  fs.writeFileSync(tmp, content, 'utf8');
  fs.renameSync(tmp, filePath);
};

function remotionRenderBridgePlugin(): Plugin {
  const rootDir = __dirname;
  let activeChild: ChildProcess | null = null;
  let cancelRequested = false;
  let job: RenderJobState = {
    status: 'idle',
    progress: 0,
    stage: '',
    error: null,
    clipId: null,
    latest: null,
    output: null,
    rendersByClip: {},
    updatedAt: 0,
  };

  const sendJson = (res: ServerResponse, code: number, data: unknown) => {
    res.writeHead(code, {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'no-store',
    });
    res.end(JSON.stringify(data));
  };

  const readJson = (req: IncomingMessage): Promise<Record<string, unknown>> =>
    new Promise((resolve, reject) => {
      const chunks: Buffer[] = [];
      let total = 0;
      req.on('data', (chunk: Buffer) => {
        total += chunk.length;
        if (total > 512 * 1024) {
          reject(new Error('Payload too large'));
          req.destroy();
          return;
        }
        chunks.push(chunk);
      });
      req.on('end', () => {
        try {
          const raw = Buffer.concat(chunks).toString('utf8').trim();
          resolve(raw ? (JSON.parse(raw) as Record<string, unknown>) : {});
        } catch (err) {
          reject(err);
        }
      });
      req.on('error', reject);
    });

  const resetCancelledJob = () => {
    job = {
      status: 'idle',
      progress: 0,
      stage: 'Render dibatalkan',
      error: null,
      clipId: null,
      latest: job.latest,
      output: job.output,
      rendersByClip: job.rendersByClip,
      updatedAt: Date.now(),
    };
  };

  const failJob = (stage: string, error: string, clipId: string | null) => {
    job = {
      status: 'error',
      progress: 0,
      stage,
      error,
      clipId,
      latest: job.latest,
      output: job.output,
      rendersByClip: job.rendersByClip,
      updatedAt: Date.now(),
    };
  };

  const runCli = (
    cmd: string,
    args: string[],
    onLog?: (txt: string) => void,
  ): Promise<{ code: number; stdout: string; tailErr: string }> =>
    new Promise((resolve) => {
      if (cancelRequested) {
        resolve({ code: -1, stdout: '', tailErr: 'cancelled' });
        return;
      }
      const child = spawn(cmd, args, {
        cwd: rootDir,
        env: { ...process.env, CI: 'true' },
        detached: process.platform !== 'win32',
        stdio: ['ignore', 'pipe', 'pipe'],
      });
      activeChild = child;
      let stdout = '';
      let tailErr = '';
      child.stdout?.on('data', (buf: Buffer) => {
        const txt = buf.toString('utf8');
        stdout = (stdout + txt).slice(-8000);
        onLog?.(txt);
      });
      child.stderr?.on('data', (buf: Buffer) => {
        const txt = buf.toString('utf8');
        tailErr = (tailErr + txt).slice(-2000);
        onLog?.(txt);
      });
      child.on('error', (err) => {
        if (activeChild === child) activeChild = null;
        resolve({ code: -1, stdout, tailErr: err.message || 'Spawn error' });
      });
      child.on('close', (code) => {
        if (activeChild === child) activeChild = null;
        resolve({ code: code ?? 1, stdout, tailErr });
      });
    });

  const finalizeRenderedOutput = (
    outFile: string,
    pubFile: string,
    outName: string,
    compId: string,
    clipId: string | null,
    codec: string,
    mime: string,
    inputProps: Record<string, unknown>,
    pubRendersDir: string,
    distDir: string,
    distRendersDir: string,
  ) => {
    try {
      if (fs.existsSync(pubFile)) fs.unlinkSync(pubFile);
      fs.renameSync(outFile, pubFile);
    } catch {
      fs.copyFileSync(outFile, pubFile);
      try {
        fs.unlinkSync(outFile);
      } catch {
        // Ignore temp unlink failure
      }
    }
    const st = fs.statSync(pubFile);
    const kb = st.size / 1024;
    const sizeLabel =
      kb >= 1024 ? `${(kb / 1024).toFixed(2)} MB` : `${Math.max(1, Math.round(kb))} KB`;
    const latest: Record<string, unknown> = {
      fileName: outName,
      publicUrl: `/renders/${outName}?v=${Date.now()}`,
      sizeBytes: st.size,
      sizeLabel,
      compositionId: compId,
      clipId,
      codec,
      renderType: 'video',
      mimeType: mime,
      renderedAt: Date.now(),
      renderedProps: inputProps,
    };
    const mergedByClip: Record<string, Record<string, unknown>> = {
      ...readExistingRendersByClip(pubRendersDir),
      ...job.rendersByClip,
    };
    if (clipId) {
      mergedByClip[clipId] = { ...latest };
    }
    const trimmedByClip = Object.fromEntries(Object.entries(mergedByClip).slice(-50));
    const latestJson = JSON.stringify({ ...latest, rendersByClip: trimmedByClip }, null, 2);
    fs.writeFileSync(path.join(pubRendersDir, 'latest.json'), latestJson, 'utf8');
    if (fs.existsSync(distDir)) {
      fs.mkdirSync(distRendersDir, { recursive: true });
      const distOut = path.join(distRendersDir, outName);
      try {
        if (fs.existsSync(distOut)) fs.unlinkSync(distOut);
      } catch {
        // Ignore unlink failure
      }
      try {
        fs.linkSync(pubFile, distOut);
      } catch {
        fs.copyFileSync(pubFile, distOut);
      }
      fs.writeFileSync(path.join(distRendersDir, 'latest.json'), latestJson, 'utf8');
    }
    job = {
      status: 'done',
      progress: 100,
      stage: 'Selesai',
      error: null,
      clipId,
      latest,
      output: latest,
      rendersByClip: trimmedByClip,
      updatedAt: Date.now(),
    };
  };

  const startRender = (payload: Record<string, unknown>) => {
    if (job.status === 'rendering') {
      return { started: false, alreadyRunning: true, job };
    }
    const compId = String(payload?.compositionId || 'MainVideo').replace(/[^A-Za-z0-9_-]/g, '') || 'MainVideo';
    const codecRaw = String(payload?.codec || 'h264').toLowerCase();
    const codec = codecRaw === 'vp8' || codecRaw === 'webm' ? 'vp8' : 'h264';
    const ext = codec === 'vp8' ? 'webm' : 'mp4';
    const mime = codec === 'vp8' ? 'video/webm' : 'video/mp4';
    const rawProps =
      payload?.props && typeof payload.props === 'object'
        ? (payload.props as Record<string, unknown>)
        : {};
    const inputProps: Record<string, unknown> = { ...rawProps, useProxy: false };
    const clipIdRaw = String(payload?.clipId || inputProps.activeClipId || '').trim();
    const clipId = clipIdRaw.length > 0 ? clipIdRaw : null;
    const safeSlug = sanitizeRenderSlug(payload?.outputSlug || clipIdRaw);
    const outName = safeSlug ? `clip-${safeSlug}.${ext}` : `mainvideo-custom.${ext}`;
    const outDir = path.join(rootDir, 'out');
    const pubRendersDir = path.join(rootDir, 'public', 'renders');
    const distDir = path.join(rootDir, 'dist');
    const distRendersDir = path.join(distDir, 'renders');
    fs.mkdirSync(outDir, { recursive: true });
    fs.mkdirSync(pubRendersDir, { recursive: true });

    const propsJsonStr = JSON.stringify(inputProps);
    const propsPath = `/tmp/adam_web_preview_props_${process.pid}_${Date.now()}.json`;
    fs.writeFileSync(propsPath, propsJsonStr, 'utf8');
    const cleanupProps = () => {
      try {
        if (fs.existsSync(propsPath)) fs.unlinkSync(propsPath);
      } catch {
        // Ignore temp cleanup error
      }
    };

    const outFile = path.join(outDir, outName);
    const pubFile = path.join(pubRendersDir, outName);

    cancelRequested = false;
    job = {
      status: 'rendering',
      progress: 4,
      stage: clipId ? `Menyiapkan render klip ${clipId}…` : 'Menyiapkan render sesuai setting Preview…',
      error: null,
      clipId,
      latest: job.latest,
      output: job.output,
      rendersByClip: job.rendersByClip,
      updatedAt: Date.now(),
    };

    const runPipeline = async () => {
      try {
        cleanTempRemotionDirs();
        const freeMbStart = getDiskFreeMb(rootDir);
        if (freeMbStart > 0 && freeMbStart < 1536) {
          cleanTempRemotionDirs();
          try {
            fs.rmSync(path.join(os.homedir(), '.cache', 'npm'), { recursive: true, force: true });
          } catch {
            // Ignore npm cache cleanup failure
          }
        }

        const bundleDir = path.join(rootDir, '.remotion', 'bundle');
        const hashFile = path.join(bundleDir, '.adam-hash');
        const srcHash = computeRemotionSourceHash(rootDir);
        const cachedHash = readTextTrimmed(hashFile);
        const bundleIsFresh =
          Boolean(srcHash) &&
          fs.existsSync(path.join(bundleDir, 'index.html')) &&
          cachedHash === srcHash;

        let entrySrc = 'src/remotion/index.ts';
        if (bundleIsFresh) {
          entrySrc = bundleDir;
        } else {
          job.stage = 'Bundling komposisi Remotion…';
          job.progress = 7;
          job.updatedAt = Date.now();
          const bRes = await runCli('npx', [
            'remotion',
            'bundle',
            'src/remotion/index.ts',
            '--out-dir=.remotion/bundle',
          ]);
          if (cancelRequested) {
            resetCancelledJob();
            return;
          }
          if (bRes.code === 0 && fs.existsSync(path.join(bundleDir, 'index.html'))) {
            entrySrc = bundleDir;
            if (srcHash) {
              try {
                fs.writeFileSync(hashFile, srcHash, 'utf8');
              } catch {
                // Ignore cache hash write failure
              }
            }
          }
        }

        const safeConc = computeSafeConcurrency(rootDir);
        const concArgs = safeConc !== null ? [`--concurrency=${safeConc}`] : [];
        const retryConcArgs = ['--concurrency=1'];
        const commonEncodeArgs = [
          '--gl=swangle',
          '--enable-multi-process-on-linux',
          '--image-format=jpeg',
          '--jpeg-quality=85',
          '--overwrite',
        ];
        if (codec === 'h264') {
          commonEncodeArgs.push('--x264-preset=veryfast', '--crf=18', '--pixel-format=yuv420p');
        }
        const isMuted = Boolean(inputProps.muted);

        let totalFrames = 0;
        const hasFfmpeg = hasFfmpegBin();
        if (codec === 'h264' && hasFfmpeg) {
          job.stage = 'Membaca durasi komposisi…';
          job.progress = 9;
          job.updatedAt = Date.now();
          const compRes = await runCli('npx', [
            'remotion',
            'compositions',
            entrySrc,
            `--props=${propsPath}`,
            '--gl=swangle',
            '--enable-multi-process-on-linux',
          ]);
          if (cancelRequested) {
            resetCancelledJob();
            return;
          }
          const rawOut = `${compRes.stdout}\n${compRes.tailErr}`.replace(
            new RegExp(String.fromCharCode(27) + '\\[[0-9;]*[A-Za-z]', 'g'),
            '',
          );
          const escId = compId.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
          const idRx = new RegExp(`(?:^|[^a-z0-9_-])${escId}(?:[^a-z0-9_-]|$)`, 'i');
          for (const line of rawOut.split(/\r?\n/)) {
            if (!idRx.test(line)) continue;
            const f1 = /(\d+)\s*frames?\b/i.exec(line);
            const f2 = /(\d+)\s*\(\s*\d+(?:\.\d+)?\s*(?:sec|s)\b/i.exec(line);
            const f3 = /\b\d+\s*x\s*\d+\s+(\d+)(?![\d.]|\s*(?:sec|s|fps|ms)\b)/i.exec(line);
            const fpsM = /\b(\d+(?:\.\d+)?)\s*fps\b/i.exec(line);
            const secM = /\b(\d+(?:\.\d+)?)\s*(?:sec|s)\b/i.exec(line);
            if (f1 && Number(f1[1]) > 0) {
              totalFrames = Number(f1[1]);
              break;
            }
            if (f2 && Number(f2[1]) > 0) {
              totalFrames = Number(f2[1]);
              break;
            }
            if (f3 && Number(f3[1]) > 0) {
              totalFrames = Number(f3[1]);
              break;
            }
            if (fpsM && secM) {
              const est = Math.round(Number(fpsM[1]) * Number(secM[1]));
              if (est > 0) {
                totalFrames = est;
                break;
              }
            }
          }
          if (totalFrames <= 0) {
            totalFrames = readStaticCompositionFrames(rootDir, compId);
          }
        }

        const makeProgressHandler = (basePct: number, spanPct: number, labelPrefix: string) => (txt: string) => {
          const rMatch = /Rendered\s+(\d+)\s*\/\s*(\d+)/i.exec(txt);
          const eMatch = /Encoded\s+(\d+)\s*\/\s*(\d+)/i.exec(txt);
          if (rMatch) {
            const done = Number(rMatch[1]) || 0;
            const tot = Math.max(1, Number(rMatch[2]) || 1);
            job.progress = Math.min(95, Math.round(basePct + (done / tot) * spanPct));
            job.stage = `${labelPrefix} • frame ${done}/${tot}`;
            job.updatedAt = Date.now();
          } else if (eMatch) {
            const done = Number(eMatch[1]) || 0;
            const tot = Math.max(1, Number(eMatch[2]) || 1);
            job.stage = `${labelPrefix} • encode ${done}/${tot}`;
            job.updatedAt = Date.now();
          }
        };

        if (codec === 'h264' && hasFfmpeg && totalFrames > CHUNK_SIZE) {
          const totalChunks = Math.ceil(totalFrames / CHUNK_SIZE);
          const propsHash = crypto.createHash('sha256').update(canonicalizeJson(inputProps)).digest('hex');
          const ckptKey = crypto
            .createHash('sha256')
            .update([srcHash || 'nosrc', compId, totalFrames, codec, isMuted, CHUNK_SIZE, propsHash].join('|'))
            .digest('hex')
            .slice(0, 16);
          const ckptRoot = path.join(outDir, '.adam_ckpt');
          const ckptDir = path.join(ckptRoot, ckptKey);
          fs.mkdirSync(ckptRoot, { recursive: true });
          const freeMbCkpt = getDiskFreeMb(rootDir);
          const keepSiblings = freeMbCkpt > 0 && freeMbCkpt < 2048 ? 0 : 2;
          const siblings = fs
            .readdirSync(ckptRoot)
            .filter((entry) => entry !== ckptKey)
            .map((entry) => {
              const full = path.join(ckptRoot, entry);
              try {
                const st = fs.statSync(full);
                return st.isDirectory() ? { full, mtimeMs: st.mtimeMs } : null;
              } catch {
                return null;
              }
            })
            .filter((x): x is { full: string; mtimeMs: number } => x !== null)
            .sort((a, b) => b.mtimeMs - a.mtimeMs);
          siblings.slice(keepSiblings).forEach(({ full }) => {
            try {
              fs.rmSync(full, { recursive: true, force: true });
            } catch {
              // Ignore stale ckpt removal failure
            }
          });
          fs.mkdirSync(ckptDir, { recursive: true });
          try {
            const now = new Date();
            fs.utimesSync(ckptDir, now, now);
          } catch {
            // Ignore mtime touch error
          }

          const concatLines: string[] = [];
          const segFiles: string[] = [];
          const chunkSpanPct = 76 / Math.max(1, totalChunks);

          for (let idx = 0; idx < totalChunks; idx += 1) {
            if (cancelRequested) {
              resetCancelledJob();
              return;
            }
            const chunkNum = idx + 1;
            const curS = idx * CHUNK_SIZE;
            const curE = Math.min(totalFrames - 1, curS + CHUNK_SIZE - 1);
            const expectedTag = `${curS}-${curE}`;
            const segFile = path.join(ckptDir, `seg_${chunkNum}.mp4`);
            const doneMarker = path.join(ckptDir, `seg_${chunkNum}.done`);
            const chunkBasePct = 10 + idx * chunkSpanPct;
            const chunkLabel = `Chunk ${chunkNum}/${totalChunks} (${expectedTag})`;

            if (isNonEmptyFile(segFile) && readTextTrimmed(doneMarker) === expectedTag) {
              job.progress = Math.round(chunkBasePct + chunkSpanPct);
              job.stage = `${chunkLabel} • resume checkpoint`;
              job.updatedAt = Date.now();
            } else {
              if (fs.existsSync(doneMarker)) fs.unlinkSync(doneMarker);
              job.progress = Math.round(chunkBasePct);
              job.stage = `${chunkLabel}…`;
              job.updatedAt = Date.now();

              const buildSegArgs = (targetFile: string, rangeTag: string, extraConc: string[]) => [
                'remotion',
                'render',
                entrySrc,
                compId,
                targetFile,
                '--codec=h264',
                `--frames=${rangeTag}`,
                ...(isMuted ? ['--muted'] : []),
                `--props=${propsPath}`,
                ...extraConc,
                ...commonEncodeArgs,
              ];

              const onLog = makeProgressHandler(chunkBasePct, chunkSpanPct * 0.96, chunkLabel);
              let segRes = await runCli('npx', buildSegArgs(segFile, expectedTag, concArgs), onLog);
              if (cancelRequested) {
                resetCancelledJob();
                return;
              }
              let segOk = segRes.code === 0 && isNonEmptyFile(segFile);

              if (!segOk) {
                job.stage = `${chunkLabel} • retry concurrency=1…`;
                job.updatedAt = Date.now();
                cleanTempRemotionDirs();
                segRes = await runCli('npx', buildSegArgs(segFile, expectedTag, retryConcArgs), onLog);
                if (cancelRequested) {
                  resetCancelledJob();
                  return;
                }
                segOk = segRes.code === 0 && isNonEmptyFile(segFile);
              }

              const chunkLen = curE - curS + 1;
              if (!segOk && chunkLen > SUB_CHUNK_SIZE) {
                const subLines: string[] = [];
                const subFilesToClean: string[] = [];
                let subAllOk = true;
                let subIdx = 0;
                for (let subS = curS; subS <= curE; subS += SUB_CHUNK_SIZE) {
                  if (cancelRequested) {
                    resetCancelledJob();
                    return;
                  }
                  subIdx += 1;
                  const subE = Math.min(curE, subS + SUB_CHUNK_SIZE - 1);
                  const subTag = `${subS}-${subE}`;
                  const subFile = path.join(ckptDir, `sub_${chunkNum}_${subIdx}.mp4`);
                  const subDone = path.join(ckptDir, `sub_${chunkNum}_${subIdx}.done`);
                  subFilesToClean.push(subFile, subDone);
                  if (!(isNonEmptyFile(subFile) && readTextTrimmed(subDone) === subTag)) {
                    if (fs.existsSync(subDone)) fs.unlinkSync(subDone);
                    const subLabel = `Sub-chunk ${chunkNum}.${subIdx} (${subTag})`;
                    job.stage = `${subLabel}…`;
                    job.updatedAt = Date.now();
                    const subRes = await runCli(
                      'npx',
                      buildSegArgs(subFile, subTag, retryConcArgs),
                      makeProgressHandler(chunkBasePct, chunkSpanPct * 0.96, subLabel),
                    );
                    if (cancelRequested) {
                      resetCancelledJob();
                      return;
                    }
                    if (subRes.code !== 0 || !isNonEmptyFile(subFile)) {
                      subAllOk = false;
                      segRes = subRes;
                      break;
                    }
                    writeAtomicText(subDone, subTag);
                    cleanTempRemotionDirs();
                  }
                  subLines.push(`file '${subFile.replace(/'/g, "'\\''")}'`);
                }
                if (subAllOk) {
                  const subListPath = path.join(ckptDir, `sub_${chunkNum}.txt`);
                  fs.writeFileSync(subListPath, `${subLines.join('\n')}\n`, 'utf8');
                  const subMp4s = subFilesToClean.filter((p) => p.endsWith('.mp4'));
                  const subAllHaveAudio =
                    !isMuted && subMp4s.length > 0 && subMp4s.every(fileHasAudioStream);
                  const subConcat = await runCli('ffmpeg', [
                    '-y',
                    '-f',
                    'concat',
                    '-safe',
                    '0',
                    '-i',
                    subListPath,
                    '-c:v',
                    'copy',
                    ...(subAllHaveAudio ? ['-c:a', 'aac', '-b:a', '192k'] : []),
                    segFile,
                  ]);
                  if (subConcat.code === 0 && isNonEmptyFile(segFile)) {
                    segOk = true;
                    [...subFilesToClean, subListPath].forEach((p) => {
                      try {
                        if (fs.existsSync(p)) fs.unlinkSync(p);
                      } catch {
                        // Ignore cleanup error
                      }
                    });
                  } else {
                    segRes = subConcat;
                  }
                }
              }

              if (!segOk) {
                failJob(
                  `Chunk ${chunkNum}/${totalChunks} gagal (checkpoint tersimpan untuk resume)`,
                  segRes.tailErr.trim() || `npx remotion keluar dengan kode ${segRes.code}`,
                  clipId,
                );
                return;
              }
              writeAtomicText(doneMarker, expectedTag);
              cleanTempRemotionDirs();
              const freeMbLoop = getDiskFreeMb(rootDir);
              if (freeMbLoop > 0 && freeMbLoop < 1024) {
                job.stage = `${chunkLabel} selesai (disk tersisa ${freeMbLoop} MB)`;
                job.updatedAt = Date.now();
              }
            }
            concatLines.push(`file '${segFile.replace(/'/g, "'\\''")}'`);
            segFiles.push(segFile);
          }

          const concatPath = path.join(ckptDir, 'concat.txt');
          fs.writeFileSync(concatPath, `${concatLines.join('\n')}\n`, 'utf8');

          const allHaveAudio =
            !isMuted && segFiles.length > 0 && segFiles.every(fileHasAudioStream);

          let audioReady = false;
          const audioFile = path.join(ckptDir, 'audio.m4a');
          const audioDone = path.join(ckptDir, 'audio.done');
          if (!isMuted && !allHaveAudio) {
            if (isNonEmptyFile(audioFile) && readTextTrimmed(audioDone) === 'ok') {
              audioReady = true;
            } else {
              job.progress = 89;
              job.stage = 'Merender trek audio…';
              job.updatedAt = Date.now();
              const audioRes = await runCli('npx', [
                'remotion',
                'render',
                entrySrc,
                compId,
                audioFile,
                '--codec=aac',
                '--image-format=none',
                `--frames=0-${totalFrames - 1}`,
                `--props=${propsPath}`,
                '--overwrite',
              ]);
              if (cancelRequested) {
                resetCancelledJob();
                return;
              }
              if (audioRes.code === 0 && isNonEmptyFile(audioFile)) {
                writeAtomicText(audioDone, 'ok');
                audioReady = true;
              }
            }
          }

          job.progress = 94;
          job.stage = allHaveAudio
            ? 'Menggabungkan chunk video & audio (cepat)…'
            : 'Menggabungkan chunk video & audio…';
          job.updatedAt = Date.now();
          const muxArgs = allHaveAudio
            ? [
                '-y',
                '-f',
                'concat',
                '-safe',
                '0',
                '-i',
                concatPath,
                '-c:v',
                'copy',
                '-c:a',
                'aac',
                '-b:a',
                '192k',
                '-movflags',
                '+faststart',
                outFile,
              ]
            : audioReady
              ? [
                  '-y',
                  '-f',
                  'concat',
                  '-safe',
                  '0',
                  '-i',
                  concatPath,
                  '-i',
                  audioFile,
                  '-map',
                  '0:v:0',
                  '-map',
                  '1:a:0',
                  '-c:v',
                  'copy',
                  '-c:a',
                  'copy',
                  '-shortest',
                  '-movflags',
                  '+faststart',
                  outFile,
                ]
              : [
                  '-y',
                  '-f',
                  'concat',
                  '-safe',
                  '0',
                  '-i',
                  concatPath,
                  '-c:v',
                  'copy',
                  ...(isMuted ? ['-an'] : []),
                  '-movflags',
                  '+faststart',
                  outFile,
                ];
          const muxRes = await runCli('ffmpeg', muxArgs);
          if (cancelRequested) {
            resetCancelledJob();
            return;
          }
          if (muxRes.code !== 0 || !isNonEmptyFile(outFile)) {
            failJob('Gagal menggabungkan chunk video', muxRes.tailErr.trim() || `ffmpeg keluar kode ${muxRes.code}`, clipId);
            return;
          }

          finalizeRenderedOutput(
            outFile,
            pubFile,
            outName,
            compId,
            clipId,
            codec,
            mime,
            inputProps,
            pubRendersDir,
            distDir,
            distRendersDir,
          );
          try {
            fs.rmSync(ckptDir, { recursive: true, force: true });
          } catch {
            // Ignore cleanup failure after successful output
          }
          cleanTempRemotionDirs();
          return;
        }

        // Single-pass fallback for short clips (<= 300 frames), vp8, or missing ffmpeg
        const buildSingleArgs = (extraConc: string[]) => {
          const args = [
            'remotion',
            'render',
            entrySrc,
            compId,
            outFile,
            `--codec=${codec}`,
            `--props=${propsPath}`,
            ...extraConc,
            ...commonEncodeArgs,
          ];
          if (isMuted) args.push('--muted');
          return args;
        };

        const singleLog = makeProgressHandler(10, 82, 'Merender');
        let res = await runCli('npx', buildSingleArgs(concArgs), singleLog);
        if (cancelRequested) {
          resetCancelledJob();
          return;
        }
        if (res.code !== 0 || !isNonEmptyFile(outFile)) {
          job.stage = 'Retry render dengan concurrency=1…';
          job.updatedAt = Date.now();
          cleanTempRemotionDirs();
          res = await runCli('npx', buildSingleArgs(retryConcArgs), singleLog);
          if (cancelRequested) {
            resetCancelledJob();
            return;
          }
        }
        if (res.code !== 0 || !isNonEmptyFile(outFile)) {
          failJob('Render gagal', res.tailErr.trim() || `npx remotion keluar dengan kode ${res.code}`, clipId);
          return;
        }
        finalizeRenderedOutput(
          outFile,
          pubFile,
          outName,
          compId,
          clipId,
          codec,
          mime,
          inputProps,
          pubRendersDir,
          distDir,
          distRendersDir,
        );
        cleanTempRemotionDirs();
      } catch (err) {
        if (cancelRequested) {
          resetCancelledJob();
          return;
        }
        failJob(
          'Render gagal',
          err instanceof Error ? err.message : 'Unexpected render error',
          clipId,
        );
      } finally {
        cleanupProps();
      }
    };

    void runPipeline();
    return { started: true, alreadyRunning: false, job };
  };

  const cancelRender = () => {
    if (job.status === 'rendering' && activeChild) {
      cancelRequested = true;
      const pid = activeChild.pid;
      try {
        if (pid && process.platform !== 'win32') {
          process.kill(-pid, 'SIGTERM');
        } else {
          activeChild.kill('SIGTERM');
        }
      } catch {
        try {
          activeChild.kill('SIGTERM');
        } catch {
          // Ignore if child already exited
        }
      }
      return { ok: true, cancelled: true, job };
    }
    return { ok: true, cancelled: false, job };
  };

  const attachApi = (middlewares: { use: (fn: (req: IncomingMessage, res: ServerResponse, next: () => void) => void) => void }, servePublicMedia: boolean) => {
    middlewares.use(async (req, res, next) => {
      const urlPath = (req.url || '/').split('?')[0];
      if (urlPath === '/api/remotion-render' && req.method === 'POST') {
        try {
          const payload = await readJson(req);
          const outcome = startRender(payload);
          sendJson(res, 202, outcome);
        } catch (err) {
          sendJson(res, 400, { error: err instanceof Error ? err.message : 'Invalid JSON' });
        }
        return;
      }
      if (urlPath === '/api/remotion-render/cancel' && req.method === 'POST') {
        sendJson(res, 200, cancelRender());
        return;
      }
      if (urlPath === '/api/remotion-render/status' && req.method === 'GET') {
        sendJson(res, 200, job);
        return;
      }
      if (
        servePublicMedia &&
        (urlPath.startsWith('/renders/') || urlPath.startsWith('/clips/') || urlPath.startsWith('/audio/'))
      ) {
        let decodedPath = urlPath;
        try {
          decodedPath = decodeURIComponent(urlPath);
        } catch {
          sendJson(res, 400, { error: 'Bad Request' });
          return;
        }
        const cleanRel = decodedPath.replace(/^\/+/, '');
        const pubBase = path.resolve(rootDir, 'public');
        const target = path.resolve(pubBase, cleanRel);
        if (target.startsWith(pubBase + path.sep) && fs.existsSync(target) && fs.statSync(target).isFile()) {
          const ext = path.extname(target).toLowerCase();
          const ctype = ext === '.json'
            ? 'application/json; charset=utf-8'
            : ext === '.webm'
              ? 'video/webm'
              : ext === '.mp4'
                ? 'video/mp4'
                : ext === '.mov'
                  ? 'video/quicktime'
                  : ext === '.wav'
                    ? 'audio/wav'
                    : ext === '.mp3'
                      ? 'audio/mpeg'
                      : ext === '.m4a'
                        ? 'audio/mp4'
                        : 'application/octet-stream';
          const st = fs.statSync(target);
          const total = st.size;
          const etag = `W/"${total}-${Math.trunc(st.mtimeMs)}"`;
          const lastModified = st.mtime.toUTCString();
          const isJson = ext === '.json';
          const cacheControl = isJson
            ? 'no-store'
            : urlPath.startsWith('/renders/')
              ? 'private, max-age=3600, must-revalidate'
              : 'public, max-age=300, must-revalidate';
          const headers: Record<string, string> = {
            'Content-Type': ctype,
            'Cache-Control': cacheControl,
            'Accept-Ranges': 'bytes',
            'ETag': etag,
            'Last-Modified': lastModified,
          };
          if (!isJson && req.headers['if-none-match'] === etag && !req.headers.range) {
            res.writeHead(304, headers);
            res.end();
            return;
          }
          const pipeStream = (opts?: { start: number; end: number }) => {
            if (req.method === 'HEAD') {
              res.end();
              return;
            }
            const rs = opts ? fs.createReadStream(target, opts) : fs.createReadStream(target);
            rs.on('error', () => {
              if (!res.destroyed) res.destroy();
            });
            res.on('close', () => {
              if (!rs.destroyed) rs.destroy();
            });
            rs.pipe(res);
          };
          const rangeHeader = req.headers.range;
          if (rangeHeader && rangeHeader.startsWith('bytes=')) {
            const m = /^bytes=(\d*)-(\d*)$/.exec(rangeHeader.trim());
            if (!m) {
              res.writeHead(416, { ...headers, 'Content-Range': `bytes */${total}` });
              res.end();
              return;
            }
            let start = m[1] ? parseInt(m[1], 10) : 0;
            let end = m[2] ? parseInt(m[2], 10) : total - 1;
            if (!m[1] && m[2]) {
              start = Math.max(0, total - parseInt(m[2], 10));
              end = total - 1;
            }
            end = Math.min(end, total - 1);
            if (Number.isNaN(start) || Number.isNaN(end) || start > end || start >= total) {
              res.writeHead(416, { ...headers, 'Content-Range': `bytes */${total}` });
              res.end();
              return;
            }
            res.writeHead(206, {
              ...headers,
              'Content-Range': `bytes ${start}-${end}/${total}`,
              'Content-Length': String(end - start + 1),
            });
            pipeStream({ start, end });
            return;
          }
          res.writeHead(200, { ...headers, 'Content-Length': String(total) });
          pipeStream();
          return;
        }
      }
      next();
    });
  };

  return {
    name: 'adam-remotion-render-bridge',
    configureServer(server) {
      attachApi(server.middlewares, true);
    },
    configurePreviewServer(server) {
      attachApi(server.middlewares, true);
    },
  };
}

export default defineConfig({
  plugins: [react(), tailwindcss(), remotionRenderBridgePlugin()],
  resolve: {
    alias: {
      '@': path.resolve(__dirname, './src'),
    },
    dedupe: ['remotion', 'react', 'react-dom'],
  },
  server: {
    host: '0.0.0.0',
    port: {{SAFE_PORT}},
    allowedHosts: true,
  },
  preview: {
    host: '0.0.0.0',
    port: {{SAFE_PORT}},
    allowedHosts: true,
  },
});
