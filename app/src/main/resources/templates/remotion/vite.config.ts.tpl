import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import path from 'path';
import fs from 'fs';
import { spawn } from 'child_process';
import type { IncomingMessage, ServerResponse } from 'http';

interface RenderJobState {
  status: 'idle' | 'rendering' | 'done' | 'error';
  progress: number;
  stage: string;
  error: string | null;
  latest: Record<string, unknown> | null;
  updatedAt: number;
}

function remotionRenderBridgePlugin(): Plugin {
  const rootDir = __dirname;
  let job: RenderJobState = {
    status: 'idle',
    progress: 0,
    stage: '',
    error: null,
    latest: null,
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
    const inputProps =
      payload?.props && typeof payload.props === 'object'
        ? (payload.props as Record<string, unknown>)
        : {};
    const outName = `mainvideo-custom.${ext}`;
    const outDir = path.join(rootDir, 'out');
    const pubRendersDir = path.join(rootDir, 'public', 'renders');
    const distDir = path.join(rootDir, 'dist');
    const distRendersDir = path.join(distDir, 'renders');
    fs.mkdirSync(outDir, { recursive: true });
    fs.mkdirSync(pubRendersDir, { recursive: true });

    const propsPath = '/tmp/adam_web_preview_props.json';
    fs.writeFileSync(propsPath, JSON.stringify(inputProps), 'utf8');

    const bundleDir = path.join(rootDir, '.remotion', 'bundle');
    const entrySrc = fs.existsSync(path.join(bundleDir, 'index.html')) ? bundleDir : 'src/remotion/index.ts';
    const outFile = path.join(outDir, outName);
    const pubFile = path.join(pubRendersDir, outName);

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
    if (codec === 'h264') {
      cliArgs.push('--x264-preset=veryfast', '--crf=18');
    }
    if (Boolean(inputProps.muted)) {
      cliArgs.push('--muted');
    }

    job = {
      status: 'rendering',
      progress: 5,
      stage: 'Menyiapkan render sesuai setting Preview…',
      error: null,
      latest: job.latest,
      updatedAt: Date.now(),
    };

    const child = spawn('npx', cliArgs, {
      cwd: rootDir,
      env: { ...process.env, CI: 'true' },
      stdio: ['ignore', 'pipe', 'pipe'],
    });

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
      job = {
        status: 'error',
        progress: 0,
        stage: 'Render gagal dijalankan',
        error: err.message || 'Spawn error',
        latest: job.latest,
        updatedAt: Date.now(),
      };
    });

    child.on('close', (code) => {
      if (code !== 0 || !fs.existsSync(outFile)) {
        job = {
          status: 'error',
          progress: 0,
          stage: 'Render gagal',
          error: tailErr.trim() || `npx remotion keluar dengan kode ${code}`,
          latest: job.latest,
          updatedAt: Date.now(),
        };
        return;
      }
      try {
        fs.copyFileSync(outFile, pubFile);
        const st = fs.statSync(pubFile);
        const kb = st.size / 1024;
        const sizeLabel = kb >= 1024 ? `${(kb / 1024).toFixed(2)} MB` : `${Math.max(1, Math.round(kb))} KB`;
        const latest = {
          fileName: outName,
          publicUrl: `/renders/${outName}?v=${Date.now()}`,
          sizeBytes: st.size,
          sizeLabel,
          compositionId: compId,
          codec,
          renderType: 'video',
          mimeType: mime,
          renderedAt: Date.now(),
          renderedProps: inputProps,
        };
        const latestJson = JSON.stringify(latest, null, 2);
        fs.writeFileSync(path.join(pubRendersDir, 'latest.json'), latestJson, 'utf8');
        if (fs.existsSync(distDir)) {
          fs.mkdirSync(distRendersDir, { recursive: true });
          fs.copyFileSync(pubFile, path.join(distRendersDir, outName));
          fs.writeFileSync(path.join(distRendersDir, 'latest.json'), latestJson, 'utf8');
        }
        job = {
          status: 'done',
          progress: 100,
          stage: 'Selesai',
          error: null,
          latest,
          updatedAt: Date.now(),
        };
      } catch (err) {
        job = {
          status: 'error',
          progress: 0,
          stage: 'Gagal menyimpan output render',
          error: err instanceof Error ? err.message : 'Write error',
          latest: job.latest,
          updatedAt: Date.now(),
        };
      }
    });

    return { started: true, alreadyRunning: false, job };
  };

  const attachApi = (middlewares: { use: (fn: (req: IncomingMessage, res: ServerResponse, next: () => void) => void) => void }, servePublicRenders: boolean) => {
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
      if (urlPath === '/api/remotion-render/status' && req.method === 'GET') {
        sendJson(res, 200, job);
        return;
      }
      if (servePublicRenders && urlPath.startsWith('/renders/')) {
        const cleanRel = urlPath.replace(/^\/+/, '');
        const pubBase = path.resolve(rootDir, 'public');
        const target = path.resolve(pubBase, cleanRel);
        if (target.startsWith(pubBase + path.sep) && fs.existsSync(target) && fs.statSync(target).isFile()) {
          const ext = path.extname(target).toLowerCase();
          const ctype = ext === '.json'
            ? 'application/json; charset=utf-8'
            : (ext === '.webm' ? 'video/webm' : (ext === '.mp4' ? 'video/mp4' : 'application/octet-stream'));
          const st = fs.statSync(target);
          const total = st.size;
          const headers = {
            'Content-Type': ctype,
            'Cache-Control': 'no-cache, no-store, must-revalidate',
            'Accept-Ranges': 'bytes',
          };
          const rangeHeader = req.headers.range;
          if (rangeHeader && rangeHeader.startsWith('bytes=')) {
            const m = /^bytes=(\d*)-(\d*)$/.exec(rangeHeader.trim());
            if (m) {
              const start = m[1] ? parseInt(m[1], 10) : 0;
              const end = Math.min(m[2] ? parseInt(m[2], 10) : total - 1, total - 1);
              if (start <= end && start < total) {
                res.writeHead(206, {
                  ...headers,
                  'Content-Range': `bytes ${start}-${end}/${total}`,
                  'Content-Length': String(end - start + 1),
                });
                fs.createReadStream(target, { start, end }).pipe(res);
                return;
              }
            }
          }
          res.writeHead(200, { ...headers, 'Content-Length': String(total) });
          fs.createReadStream(target).pipe(res);
          return;
        }
      }
      next();
    });
  };

  return {
    name: 'adam-remotion-render-bridge',
    configureServer(server) {
      attachApi(server.middlewares, false);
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
