import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import path from 'path';
import fs from 'fs';
import crypto from 'crypto';
import os from 'os';
import { spawn, type ChildProcess } from 'child_process';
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
        h.update(`${rel}:${st.size}:${Math.trunc(st.mtimeMs)}\n`);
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
    if (memMb > 0 && memMb < 5120) return 1;
    if (memMb > 0 && memMb < 9216) return Math.min(2, cpus);
    return Math.min(3, cpus);
  } catch {
    return 1;
  }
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

    const propsPath = `/tmp/adam_web_preview_props_${process.pid}_${Date.now()}.json`;
    fs.writeFileSync(propsPath, JSON.stringify(inputProps), 'utf8');
    const cleanupProps = () => {
      try {
        if (fs.existsSync(propsPath)) fs.unlinkSync(propsPath);
      } catch {
        // Ignore temp cleanup error
      }
    };

    const bundleDir = path.join(rootDir, '.remotion', 'bundle');
    const hashFile = path.join(bundleDir, '.adam-hash');
    const srcHash = computeRemotionSourceHash(rootDir);
    const cachedHash = fs.existsSync(hashFile) ? fs.readFileSync(hashFile, 'utf8').trim() : '';
    const bundleIsFresh =
      Boolean(srcHash) &&
      fs.existsSync(path.join(bundleDir, 'index.html')) &&
      cachedHash === srcHash;
    const entrySrc = bundleIsFresh ? bundleDir : 'src/remotion/index.ts';
    const outFile = path.join(outDir, outName);
    const pubFile = path.join(pubRendersDir, outName);

    const safeConc = computeSafeConcurrency(rootDir);
    const cliArgs = [
      'remotion',
      'render',
      entrySrc,
      compId,
      outFile,
      `--codec=${codec}`,
      `--props=${propsPath}`,
      '--gl=swangle',
      '--enable-multi-process-on-linux',
      '--image-format=jpeg',
      '--jpeg-quality=95',
      '--overwrite',
    ];
    if (safeConc !== null) {
      cliArgs.push(`--concurrency=${safeConc}`);
    }
    if (codec === 'h264') {
      cliArgs.push('--x264-preset=veryfast', '--crf=18', '--pixel-format=yuv420p');
    }
    if (Boolean(inputProps.muted)) {
      cliArgs.push('--muted');
    }

    cancelRequested = false;
    job = {
      status: 'rendering',
      progress: 5,
      stage: clipId ? `Menyiapkan render klip ${clipId}…` : 'Menyiapkan render sesuai setting Preview…',
      error: null,
      clipId,
      latest: job.latest,
      output: job.output,
      rendersByClip: job.rendersByClip,
      updatedAt: Date.now(),
    };

    const child = spawn('npx', cliArgs, {
      cwd: rootDir,
      env: { ...process.env, CI: 'true' },
      detached: process.platform !== 'win32',
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    activeChild = child;

    const handleLog = (buf: Buffer) => {
      const txt = buf.toString('utf8');
      const rMatch = /Rendered\s+(\d+)\s*\/\s*(\d+)/i.exec(txt);
      const eMatch = /Encoded\s+(\d+)\s*\/\s*(\d+)/i.exec(txt);
      if (rMatch) {
        const done = Number(rMatch[1]) || 0;
        const tot = Math.max(1, Number(rMatch[2]) || 1);
        job.progress = Math.min(82, 10 + Math.round((done / tot) * 72));
        job.stage = `Merender frame ${done}/${tot}…`;
        job.updatedAt = Date.now();
      } else if (eMatch) {
        const done = Number(eMatch[1]) || 0;
        const tot = Math.max(1, Number(eMatch[2]) || 1);
        job.progress = Math.min(96, 82 + Math.round((done / tot) * 14));
        job.stage = `Encoding audio & video ${done}/${tot}…`;
        job.updatedAt = Date.now();
      } else if (/Bundling/i.test(txt)) {
        job.stage = 'Bundling komposisi Remotion…';
        job.updatedAt = Date.now();
      }
    };

    let tailErr = '';
    child.stdout?.on('data', handleLog);
    child.stderr?.on('data', (buf: Buffer) => {
      tailErr = (tailErr + buf.toString('utf8')).slice(-1500);
      handleLog(buf);
    });

    child.on('error', (err) => {
      cleanupProps();
      if (activeChild === child) activeChild = null;
      if (cancelRequested) {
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
        return;
      }
      job = {
        status: 'error',
        progress: 0,
        stage: 'Render gagal dijalankan',
        error: err.message || 'Spawn error',
        clipId,
        latest: job.latest,
        output: job.output,
        rendersByClip: job.rendersByClip,
        updatedAt: Date.now(),
      };
    });

    child.on('close', (code) => {
      cleanupProps();
      if (activeChild === child) activeChild = null;
      if (cancelRequested) {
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
        return;
      }
      if (code !== 0 || !fs.existsSync(outFile)) {
        job = {
          status: 'error',
          progress: 0,
          stage: 'Render gagal',
          error: tailErr.trim() || `npx remotion keluar dengan kode ${code}`,
          clipId,
          latest: job.latest,
          output: job.output,
          rendersByClip: job.rendersByClip,
          updatedAt: Date.now(),
        };
        return;
      }
      try {
        try {
          if (fs.existsSync(pubFile)) fs.unlinkSync(pubFile);
          fs.renameSync(outFile, pubFile);
        } catch {
          fs.copyFileSync(outFile, pubFile);
          try { fs.unlinkSync(outFile); } catch { /* ignore */ }
        }
        const st = fs.statSync(pubFile);
        const kb = st.size / 1024;
        const sizeLabel = kb >= 1024 ? `${(kb / 1024).toFixed(2)} MB` : `${Math.max(1, Math.round(kb))} KB`;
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
          try { if (fs.existsSync(distOut)) fs.unlinkSync(distOut); } catch { /* ignore */ }
          try { fs.linkSync(pubFile, distOut); } catch { fs.copyFileSync(pubFile, distOut); }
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
      } catch (err) {
        job = {
          status: 'error',
          progress: 0,
          stage: 'Gagal menyimpan output render',
          error: err instanceof Error ? err.message : 'Write error',
          clipId,
          latest: job.latest,
          output: job.output,
          rendersByClip: job.rendersByClip,
          updatedAt: Date.now(),
        };
      }
    });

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
