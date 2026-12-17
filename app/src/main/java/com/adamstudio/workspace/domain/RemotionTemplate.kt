package com.adamstudio.workspace.domain

import org.json.JSONObject

private const val REMOTION_VERSION = "4.0.245"

internal fun remotionTemplateFilesMap(
    projectTitle: String?,
    port: Int = 5173,
    designArchetype: String = "fintech-dark",
    htmlLang: String = "id",
    extraDependencies: List<String> = emptyList(),
): Map<String, String> {
    val safePort = port.coerceIn(1024, 65535)
    val safeLang = resolveHtmlLang(htmlLang)
    val title = projectTitle?.trim()?.takeIf { it.isNotBlank() } ?: "Remotion Studio Reel"
    val slug = title.lowercase().replace(Regex("[^a-z0-9-]+"), "-").trim('-').ifBlank { "adam-remotion-video" }
    val preset = resolveDesignArchetypePreset(
        if (designArchetype.isBlank() || designArchetype == "neutral" || designArchetype == "fintech-dark") "precision-saas" else designArchetype,
    )

    val deps = JSONObject()
        .put("react", "^18.3.1")
        .put("react-dom", "^18.3.1")
        .put("remotion", REMOTION_VERSION)
        .put("@remotion/cli", REMOTION_VERSION)
        .put("@remotion/player", REMOTION_VERSION)
        .put("@remotion/transitions", REMOTION_VERSION)
        .put("@remotion/shapes", REMOTION_VERSION)
        .put("@remotion/google-fonts", REMOTION_VERSION)
        .put("@remotion/media-utils", REMOTION_VERSION)
        .put("@remotion/preload", REMOTION_VERSION)
        .put("@remotion/paths", REMOTION_VERSION)
        .put("@remotion/noise", REMOTION_VERSION)
        .put("@remotion/light-leaks", REMOTION_VERSION)
        .put("lucide-react", "^0.475.0")
        .put("clsx", "^2.1.1")
        .put("tailwind-merge", "^3.0.1")

    extraDependencies.forEach { raw ->
        val (name, ver) = WorkspaceEngine.parseNpmPackageSpec(raw)
        if (name.isNotBlank()) deps.put(name, ver)
    }

    val devDeps = JSONObject()
        .put("@tailwindcss/vite", "^4.1.0")
        .put("@types/node", "^22.10.0")
        .put("@types/react", "^18.3.12")
        .put("@types/react-dom", "^18.3.1")
        .put("@vitejs/plugin-react", "^4.3.4")
        .put("tailwindcss", "^4.1.0")
        .put("typescript", "^5.6.3")
        .put("vite", "^6.2.0")

    val scripts = JSONObject()
        .put("dev", "vite --host 0.0.0.0 --port $safePort")
        .put("build", "tsc -p tsconfig.app.json --noEmit && vite build")
        .put("preview", "vite preview --host 0.0.0.0 --port $safePort")
        .put("studio", "npx remotion studio src/remotion/index.ts")
        .put("render", "npx remotion render src/remotion/index.ts MainVideo out/video.mp4 --overwrite")

    val pkgJson = JSONObject()
        .put("name", slug)
        .put("private", true)
        .put("version", "0.1.0")
        .put("type", "module")
        .put("scripts", scripts)
        .put("dependencies", deps)
        .put("devDependencies", devDeps)
        .toString(2) + "\n"

    val escapedTitle = JSONObject.quote(title)
    val bgmPulse = RemotionAudioGenerator.generateBgmTrack(
        style = "tech-pulse",
        durationSec = 6.0,
        targetPath = "public/audio/bgm-pulse.wav",
    )
    val sfxWhoosh = RemotionAudioGenerator.generateSfxTrack(
        style = "whoosh",
        targetPath = "public/audio/sfx-whoosh.wav",
    )
    val sfxPop = RemotionAudioGenerator.generateSfxTrack(
        style = "pop",
        targetPath = "public/audio/sfx-pop.wav",
    )

    val out = linkedMapOf<String, String>()
    out["package.json"] = pkgJson
    out[".gitignore"] = "node_modules/\ndist/\nout/\n.remotion/\n.env\n.env.local\n.DS_Store\n"
    out[bgmPulse.path] = bgmPulse.dataUri
    out[sfxWhoosh.path] = sfxWhoosh.dataUri
    out[sfxPop.path] = sfxPop.dataUri
    out["remotion.config.ts"] = """import { Config } from '@remotion/cli/config';

Config.setVideoImageFormat('jpeg');
Config.setOverwriteOutput(true);
"""
    out["tsconfig.json"] = """{
  "files": [],
  "references": [{ "path": "./tsconfig.app.json" }]
}
"""
    out["tsconfig.app.json"] = """{
  "compilerOptions": {
    "target": "ES2022",
    "useDefineForClassFields": true,
    "lib": ["ES2022", "DOM", "DOM.Iterable"],
    "module": "ESNext",
    "skipLibCheck": true,
    "moduleResolution": "bundler",
    "allowImportingTsExtensions": true,
    "isolatedModules": true,
    "moduleDetection": "force",
    "noEmit": true,
    "jsx": "react-jsx",
    "strict": true,
    "baseUrl": ".",
    "paths": {
      "@/*": ["./src/*"]
    }
  },
  "include": ["src", "remotion.config.ts"]
}
"""
    out["vite.config.ts"] = """import { defineConfig, type Plugin } from 'vite';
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
    const outName = `mainvideo-custom.${'$'}{ext}`;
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
      `--codec=${'$'}{codec}`,
      `--props=${'$'}{propsPath}`,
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
        job.stage = `Merender frame ${'$'}{done}/${'$'}{tot}…`;
        job.updatedAt = Date.now();
      } else if (eMatch) {
        const done = Number(eMatch[1]) || 0;
        const tot = Math.max(1, Number(eMatch[2]) || 1);
        job.progress = Math.min(96, 82 + Math.round((done / tot) * 14));
        job.stage = `Encoding audio & video ${'$'}{done}/${'$'}{tot}…`;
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
          error: tailErr.trim() || `npx remotion keluar dengan kode ${'$'}{code}`,
          latest: job.latest,
          updatedAt: Date.now(),
        };
        return;
      }
      try {
        fs.copyFileSync(outFile, pubFile);
        const st = fs.statSync(pubFile);
        const kb = st.size / 1024;
        const sizeLabel = kb >= 1024 ? `${'$'}{(kb / 1024).toFixed(2)} MB` : `${'$'}{Math.max(1, Math.round(kb))} KB`;
        const latest = {
          fileName: outName,
          publicUrl: `/renders/${'$'}{outName}?v=${'$'}{Date.now()}`,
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
                  'Content-Range': `bytes ${'$'}{start}-${'$'}{end}/${'$'}{total}`,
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
    port: $safePort,
    allowedHosts: true,
  },
  preview: {
    host: '0.0.0.0',
    port: $safePort,
    allowedHosts: true,
  },
});
"""
    out["index.html"] = modernIndexHtml(
        title = "$title — Remotion Studio",
        description = "$title — Video motion graphics Remotion interaktif dengan audio siap render MP4.",
        mountId = "root",
        entryScriptTag = """<script type="module" src="/src/main.tsx"></script>""",
        designArchetype = preset.id,
        htmlLang = safeLang,
    )
    out["public/favicon.svg"] = defaultFaviconSvg(title, preset.id)
    out["src/index.css"] = modernBaseStylesCss(
        includeTailwindDirectives = true,
        useTailwindV4 = true,
        designArchetype = preset.id,
    ) + """

/* Remotion Studio 60fps zero-lag utilities */
.studio-stage {
  contain: layout style;
}
.studio-panel {
  contain: content;
}
.studio-no-scrollbar {
  scrollbar-width: none;
}
.studio-no-scrollbar::-webkit-scrollbar {
  display: none;
}
input[type='range'].studio-range {
  -webkit-appearance: none;
  appearance: none;
  width: 100%;
  height: 6px;
  border-radius: 9999px;
  background: var(--surface-subtle);
  cursor: pointer;
}
input[type='range'].studio-range::-webkit-slider-thumb {
  -webkit-appearance: none;
  appearance: none;
  width: 18px;
  height: 18px;
  border-radius: 9999px;
  background: var(--studio-c1, var(--accent));
  border: 2px solid var(--surface);
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.25);
  transition: transform 120ms cubic-bezier(0.22, 1, 0.36, 1);
}
input[type='range'].studio-range::-webkit-slider-thumb:active {
  transform: scale(1.12);
}
input[type='range'].studio-range::-moz-range-thumb {
  width: 18px;
  height: 18px;
  border-radius: 9999px;
  background: var(--studio-c1, var(--accent));
  border: 2px solid var(--surface);
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.25);
}
"""
    out["src/lib/cn.ts"] = modernCnHelperTs()

    out["src/remotion/captions.ts"] = RemotionAudioGenerator.buildCaptionsTsFile(
        cues = emptyList(),
        fps = 30,
        audioPath = "",
        durationFrames = 0,
    )

    out["src/remotion/types.ts"] = """import { VOICEOVER_AUDIO_PATH, VOICEOVER_DURATION_FRAMES } from './captions';

export type AspectPreset = '9:16' | '16:9' | '1:1' | '4:5';

export interface SceneMarker {
  name: string;
  from: number;
  durationInFrames: number;
}

export interface MainVideoProps {
  title: string;
  subtitle: string;
  badgeText: string;
  ctaLabel: string;
  accentHex: string;
  secondaryHex: string;
  aspect: AspectPreset;
  bgmPath: string;
  bgmVolume: number;
  sfxVolume: number;
  voiceoverPath: string;
  voiceoverVolume: number;
  showCaptions: boolean;
  muted: boolean;
  showWaveform: boolean;
}

export const ASPECT_DIMENSIONS: Record<AspectPreset, { width: number; height: number; label: string }> = {
  '9:16': { width: 1080, height: 1920, label: 'Reels / TikTok 9:16' },
  '16:9': { width: 1920, height: 1080, label: 'YouTube 16:9' },
  '1:1': { width: 1080, height: 1080, label: 'Square 1:1' },
  '4:5': { width: 1080, height: 1350, label: 'Feed 4:5' },
};

export const DEFAULT_VIDEO_PROPS: MainVideoProps = {
  title: $escapedTitle,
  subtitle: 'Frame-accurate kinetic motion & synchronized audio built with Remotion',
  badgeText: 'REMOTION STUDIO',
  ctaLabel: 'Render MP4 Ready',
  accentHex: '#6366f1',
  secondaryHex: '#06b6d4',
  aspect: '9:16',
  bgmPath: 'audio/bgm-pulse.wav',
  bgmVolume: 0.42,
  sfxVolume: 0.55,
  voiceoverPath: VOICEOVER_AUDIO_PATH,
  voiceoverVolume: 0.96,
  showCaptions: true,
  muted: false,
  showWaveform: true,
};

export const CTA_SCENE_DURATION = Math.max(
  60,
  VOICEOVER_DURATION_FRAMES > 0 ? VOICEOVER_DURATION_FRAMES + 20 - 120 : 60,
);

export const VIDEO_SCENES: SceneMarker[] = [
  { name: 'Hook', from: 0, durationInFrames: 65 },
  { name: 'Showcase', from: 55, durationInFrames: 75 },
  { name: 'CTA', from: 120, durationInFrames: CTA_SCENE_DURATION },
];

export const TOTAL_VIDEO_FRAMES = VIDEO_SCENES.reduce(
  (maxEnd, sc) => Math.max(maxEnd, sc.from + sc.durationInFrames),
  180,
);
"""

    out["src/remotion/scenes/HookScene.tsx"] = """import React from 'react';
import { AbsoluteFill, interpolate, spring, useCurrentFrame, useVideoConfig } from 'remotion';
import { evolvePath } from '@remotion/paths';
import { noise2D } from '@remotion/noise';
import type { MainVideoProps } from '../types';

export const HookScene: React.FC<MainVideoProps> = ({
  title,
  subtitle,
  badgeText,
  accentHex,
  secondaryHex,
}) => {
  const frame = useCurrentFrame();
  const { fps, width, height } = useVideoConfig();
  const isPortrait = height >= width;
  const baseUnit = Math.min(width, height);

  const cameraScale = interpolate(frame, [0, 65], [1.045, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const floatX = noise2D('hook-float-x', frame / 45, 0) * baseUnit * 0.008;
  const floatY = noise2D('hook-float-y', 0, frame / 45) * baseUnit * 0.008;

  const badgeScale = spring({
    frame,
    fps,
    config: { damping: 14, stiffness: 170, mass: 0.85 },
  });
  const subOpacity = interpolate(frame, [14, 28], [0, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const subY = interpolate(frame, [14, 28], [24, 0], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });

  const underlineProgress = interpolate(frame, [10, 42], [0, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const accentCurve = 'M 6 10 Q 110 2 214 10';
  const evolvedCurve = evolvePath(underlineProgress, accentCurve);

  const words = (title || 'Remotion Studio').trim().split(/\s+/).slice(0, 10);

  return (
    <AbsoluteFill
      style={{
        justifyContent: 'center',
        alignItems: 'center',
        paddingLeft: baseUnit * 0.08,
        paddingRight: isPortrait ? baseUnit * 0.12 : baseUnit * 0.08,
        paddingBottom: isPortrait ? baseUnit * 0.14 : 0,
        transform: `scale(${'$'}{cameraScale}) translate3d(${'$'}{floatX}px, ${'$'}{floatY}px, 0)`,
      }}
    >
      <div
        style={{
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          textAlign: 'center',
          gap: baseUnit * 0.026,
          maxWidth: width * 0.86,
        }}
      >
        <div
          style={{
            transform: `scale(${'$'}{0.75 + badgeScale * 0.25})`,
            opacity: badgeScale,
            padding: `${'$'}{baseUnit * 0.014}px ${'$'}{baseUnit * 0.032}px`,
            borderRadius: 999,
            border: `1.5px solid ${'$'}{accentHex}88`,
            background: `${'$'}{accentHex}24`,
            color: '#e9d5ff',
            fontSize: Math.round(baseUnit * 0.028),
            fontWeight: 700,
            letterSpacing: '0.14em',
            textTransform: 'uppercase',
          }}
        >
          {badgeText}
        </div>

        <h1
          style={{
            margin: 0,
            display: 'flex',
            flexWrap: 'wrap',
            justifyContent: 'center',
            gap: `${'$'}{Math.round(baseUnit * 0.014)}px ${'$'}{Math.round(baseUnit * 0.022)}px`,
            fontSize: Math.round(baseUnit * (isPortrait ? 0.084 : 0.076)),
            lineHeight: 1.05,
            fontWeight: 800,
            letterSpacing: '-0.035em',
            color: '#ffffff',
          }}
        >
          {words.map((word, idx) => {
            const wordSpring = spring({
              frame: Math.max(0, frame - 4 - idx * 3),
              fps,
              config: { damping: 13, stiffness: 165, mass: 0.82 },
            });
            const isHighlightWord = idx === words.length - 1 && words.length > 1;
            return (
              <span
                key={`${'$'}{word}-${'$'}{idx}`}
                style={{
                  display: 'inline-block',
                  opacity: wordSpring,
                  color: isHighlightWord ? secondaryHex : '#ffffff',
                  transform: `translateY(${'$'}{(1 - wordSpring) * 34}px) scale(${'$'}{0.9 + wordSpring * 0.1})`,
                }}
              >
                {word}
              </span>
            );
          })}
        </h1>

        <p
          style={{
            margin: 0,
            fontSize: Math.round(baseUnit * 0.034),
            lineHeight: 1.4,
            fontWeight: 500,
            color: '#cbd5e1',
            maxWidth: width * 0.74,
            opacity: subOpacity,
            transform: `translateY(${'$'}{subY}px)`,
          }}
        >
          {subtitle}
        </p>

        <svg
          width={Math.round(baseUnit * 0.28)}
          height={16}
          viewBox="0 0 220 14"
          style={{ overflow: 'visible', marginTop: baseUnit * 0.008 }}
        >
          <defs>
            <linearGradient id="hookUnderlineGrad" x1="0%" y1="0%" x2="100%" y2="0%">
              <stop offset="0%" stopColor={accentHex} />
              <stop offset="100%" stopColor={secondaryHex} />
            </linearGradient>
          </defs>
          <path
            d={accentCurve}
            fill="none"
            stroke="url(#hookUnderlineGrad)"
            strokeWidth={5}
            strokeLinecap="round"
            strokeDasharray={evolvedCurve.strokeDasharray}
            strokeDashoffset={evolvedCurve.strokeDashoffset}
          />
        </svg>
      </div>
    </AbsoluteFill>
  );
};
"""

    out["src/remotion/scenes/ShowcaseScene.tsx"] = """import React from 'react';
import { AbsoluteFill, interpolate, spring, useCurrentFrame, useVideoConfig } from 'remotion';
import { evolvePath } from '@remotion/paths';
import { noise2D } from '@remotion/noise';
import type { MainVideoProps } from '../types';

const HIGHLIGHTS = [
  { tag: '01', label: 'Spring Physics', detail: 'Kurva gerak kinetik & 3D tilt presisi', useSecondary: false },
  { tag: '02', label: 'Audio Reactive', detail: 'Waveform spektrum nyata per frame', useSecondary: true },
  { tag: '03', label: 'WYSIWYG MP4', detail: 'Export HD sesuai setelan preview live', useSecondary: false },
];

export const ShowcaseScene: React.FC<MainVideoProps> = ({ accentHex, secondaryHex }) => {
  const frame = useCurrentFrame();
  const { fps, width, height } = useVideoConfig();
  const isPortrait = height >= width;
  const baseUnit = Math.min(width, height);

  const headingIn = spring({
    frame,
    fps,
    config: { damping: 16, stiffness: 165 },
  });
  const traceProgress = interpolate(frame, [2, 34], [0, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const traceLine = evolvePath(traceProgress, 'M 0 3 L 260 3');

  return (
    <AbsoluteFill
      style={{
        justifyContent: 'center',
        alignItems: 'center',
        paddingLeft: baseUnit * 0.08,
        paddingRight: isPortrait ? baseUnit * 0.12 : baseUnit * 0.08,
        paddingBottom: isPortrait ? baseUnit * 0.14 : 0,
      }}
    >
      <div
        style={{
          width: isPortrait ? width * 0.84 : width * 0.78,
          display: 'flex',
          flexDirection: 'column',
          gap: baseUnit * 0.024,
        }}
      >
        <div style={{ display: 'flex', flexDirection: 'column', gap: baseUnit * 0.01 }}>
          <div
            style={{
              opacity: headingIn,
              transform: `translateY(${'$'}{(1 - headingIn) * 24}px)`,
              fontSize: Math.round(baseUnit * 0.056),
              fontWeight: 800,
              letterSpacing: '-0.03em',
              color: '#f8fafc',
            }}
          >
            Engineered Frame by Frame
          </div>
          <svg width={Math.round(baseUnit * 0.34)} height={6} viewBox="0 0 260 6">
            <path
              d="M 0 3 L 260 3"
              fill="none"
              stroke={secondaryHex}
              strokeWidth={4}
              strokeLinecap="round"
              strokeDasharray={traceLine.strokeDasharray}
              strokeDashoffset={traceLine.strokeDashoffset}
            />
          </svg>
        </div>

        <div
          style={{
            display: 'flex',
            flexDirection: isPortrait ? 'column' : 'row',
            gap: baseUnit * 0.022,
          }}
        >
          {HIGHLIGHTS.map((card, idx) => {
            const delay = idx * 7;
            const enter = spring({
              frame: Math.max(0, frame - delay),
              fps,
              config: { damping: 14, stiffness: 155, mass: 0.9 },
            });
            const barWidth = interpolate(frame - delay, [6, 36], [12, 100], {
              extrapolateLeft: 'clamp',
              extrapolateRight: 'clamp',
            });
            const cardAccent = card.useSecondary ? secondaryHex : accentHex;
            const bobY = noise2D('showcase-bob', idx * 2.7, frame / 48) * baseUnit * 0.004;
            const tiltX = (1 - enter) * 10;
            const tiltY = (1 - enter) * (idx === 0 ? -8 : idx === 2 ? 8 : 0);

            return (
              <div
                key={card.tag}
                style={{
                  flex: 1,
                  opacity: enter,
                  transform: `perspective(1100px) translateY(${'$'}{(1 - enter) * 34 + bobY}px) rotateX(${'$'}{tiltX}deg) rotateY(${'$'}{tiltY}deg) scale(${'$'}{0.94 + enter * 0.06})`,
                  background: 'rgba(17, 19, 30, 0.92)',
                  border: `1.5px solid ${'$'}{cardAccent}55`,
                  borderRadius: baseUnit * 0.024,
                  padding: baseUnit * 0.03,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: baseUnit * 0.012,
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', gap: baseUnit * 0.014 }}>
                  <span
                    style={{
                      fontFamily: 'monospace',
                      fontSize: Math.round(baseUnit * 0.024),
                      fontWeight: 700,
                      color: cardAccent,
                      background: `${'$'}{cardAccent}22`,
                      padding: `${'$'}{baseUnit * 0.006}px ${'$'}{baseUnit * 0.012}px`,
                      borderRadius: 8,
                    }}
                  >
                    {card.tag}
                  </span>
                  <span
                    style={{
                      fontSize: Math.round(baseUnit * 0.034),
                      fontWeight: 700,
                      color: '#ffffff',
                    }}
                  >
                    {card.label}
                  </span>
                </div>
                <div
                  style={{
                    fontSize: Math.round(baseUnit * 0.025),
                    color: '#94a3b8',
                    lineHeight: 1.35,
                  }}
                >
                  {card.detail}
                </div>
                <div
                  style={{
                    height: 4,
                    borderRadius: 999,
                    background: 'rgba(255,255,255,0.08)',
                    overflow: 'hidden',
                    marginTop: baseUnit * 0.006,
                  }}
                >
                  <div
                    style={{
                      width: `${'$'}{barWidth}%`,
                      height: '100%',
                      background: cardAccent,
                      borderRadius: 999,
                    }}
                  />
                </div>
              </div>
            );
          })}
        </div>
      </div>
    </AbsoluteFill>
  );
};
"""

    out["src/remotion/scenes/CtaScene.tsx"] = """import React from 'react';
import { AbsoluteFill, interpolate, spring, useCurrentFrame, useVideoConfig } from 'remotion';
import { evolvePath } from '@remotion/paths';
import { makeCircle, makeStar } from '@remotion/shapes';
import type { MainVideoProps } from '../types';

const ORBIT_CIRCLE = makeCircle({ radius: 132 });
const ACCENT_STAR = makeStar({ points: 4, innerRadius: 4, outerRadius: 11 });

export const CtaScene: React.FC<MainVideoProps> = ({ ctaLabel, accentHex, secondaryHex }) => {
  const frame = useCurrentFrame();
  const { fps, width, height } = useVideoConfig();
  const isPortrait = height >= width;
  const baseUnit = Math.min(width, height);

  const pop = spring({
    frame,
    fps,
    config: { damping: 12, stiffness: 165 },
  });
  const counterVal = Math.round(
    interpolate(frame, [0, 28], [0, 60], {
      extrapolateLeft: 'clamp',
      extrapolateRight: 'clamp',
    }),
  );
  const ringProgress = interpolate(frame, [0, 36], [0, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const evolvedOrbit = evolvePath(ringProgress, ORBIT_CIRCLE.path);
  const orbitRotate = interpolate(frame, [0, 60], [0, 28]);
  const pillPulse = 1 + Math.sin(frame * 0.16) * 0.02;

  return (
    <AbsoluteFill
      style={{
        justifyContent: 'center',
        alignItems: 'center',
        paddingLeft: baseUnit * 0.08,
        paddingRight: isPortrait ? baseUnit * 0.12 : baseUnit * 0.08,
        paddingBottom: isPortrait ? baseUnit * 0.16 : 0,
      }}
    >
      <div
        style={{
          position: 'relative',
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          textAlign: 'center',
          gap: baseUnit * 0.024,
          opacity: pop,
          transform: `scale(${'$'}{0.88 + pop * 0.12})`,
        }}
      >
        <svg
          width={Math.round(baseUnit * 0.42)}
          height={Math.round(baseUnit * 0.42)}
          viewBox="0 0 280 280"
          style={{
            position: 'absolute',
            top: '50%',
            left: '50%',
            transform: `translate(-50%, -56%) rotate(${'$'}{orbitRotate}deg)`,
            opacity: 0.35,
            pointerEvents: 'none',
          }}
        >
          <g transform="translate(8, 8)">
            <path
              d={ORBIT_CIRCLE.path}
              fill="none"
              stroke={accentHex}
              strokeWidth={2}
              strokeDasharray={evolvedOrbit.strokeDasharray}
              strokeDashoffset={evolvedOrbit.strokeDashoffset}
            />
          </g>
          <g transform="translate(242, 46)">
            <path d={ACCENT_STAR.path} fill={secondaryHex} />
          </g>
        </svg>

        <div
          style={{
            fontSize: Math.round(baseUnit * 0.16),
            fontWeight: 900,
            letterSpacing: '-0.05em',
            lineHeight: 1,
            color: secondaryHex,
          }}
        >
          {counterVal} FPS
        </div>
        <div
          style={{
            fontSize: Math.round(baseUnit * 0.044),
            fontWeight: 700,
            color: '#f8fafc',
          }}
        >
          Ready for TikTok, Reels & YouTube
        </div>
        <div
          style={{
            marginTop: baseUnit * 0.01,
            padding: `${'$'}{baseUnit * 0.02}px ${'$'}{baseUnit * 0.048}px`,
            borderRadius: 999,
            background: `linear-gradient(135deg, ${'$'}{accentHex}, ${'$'}{secondaryHex})`,
            color: '#ffffff',
            fontSize: Math.round(baseUnit * 0.032),
            fontWeight: 800,
            transform: `scale(${'$'}{pillPulse})`,
          }}
        >
          {ctaLabel}
        </div>
      </div>
    </AbsoluteFill>
  );
};
"""

    out["src/remotion/MainVideo.tsx"] = """import React from 'react';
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
          background: `radial-gradient(circle at 50% ${'$'}{22 + glowShift * 0.25}%, ${'$'}{props.accentHex}33 0%, #06070d 72%)`,
        }}
      />
      <AbsoluteFill
        style={{
          backgroundImage:
            'linear-gradient(rgba(148,163,184,0.06) 1px, transparent 1px), linear-gradient(90deg, rgba(148,163,184,0.06) 1px, transparent 1px)',
          backgroundSize: `${'$'}{Math.round(baseUnit / 12)}px ${'$'}{Math.round(baseUnit / 12)}px`,
        }}
      />

      <div
        style={{
          position: 'absolute',
          top: -height * 0.15,
          bottom: -height * 0.15,
          width: width * 0.28,
          transform: `translate3d(${'$'}{sheenX}px, 0, 0) rotate(18deg)`,
          background: `linear-gradient(90deg, transparent, ${'$'}{props.secondaryHex}18)`,
          pointerEvents: 'none',
        }}
      />

      <AbsoluteFill style={{ pointerEvents: 'none' }}>
        {AMBIENT_PARTICLES.map((pt, idx) => {
          const dx = noise2D(`${'$'}{pt.id}-x`, frame / pt.speed, idx) * baseUnit * 0.035;
          const dy = noise2D(`${'$'}{pt.id}-y`, idx, frame / pt.speed) * baseUnit * 0.035;
          const dotOpacity = 0.22 + (Math.sin(frame * 0.08 + idx) + 1) * 0.16;
          return (
            <div
              key={pt.id}
              style={{
                position: 'absolute',
                left: `${'$'}{pt.x * 100}%`,
                top: `${'$'}{pt.y * 100}%`,
                width: pt.size,
                height: pt.size,
                borderRadius: 999,
                backgroundColor: pt.sec ? props.secondaryHex : props.accentHex,
                opacity: dotOpacity,
                transform: `translate3d(${'$'}{dx}px, ${'$'}{dy}px, 0)`,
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
              padding: `${'$'}{Math.round(baseUnit * 0.014)}px ${'$'}{Math.round(baseUnit * 0.028)}px`,
              borderRadius: Math.round(baseUnit * 0.022),
              backgroundColor: 'rgba(7, 8, 15, 0.84)',
              border: `1.5px solid ${'$'}{props.accentHex}77`,
            }}
          >
            {captionWindow.map((cue, idx) => {
              const globalIdx = captionGroupStart + idx;
              const isActive = globalIdx === activeCueIdx;
              return (
                <span
                  key={`${'$'}{cue.startFrame}-${'$'}{idx}`}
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
            width: `${'$'}{progress * 100}%`,
            height: '100%',
            backgroundColor: props.accentHex,
          }}
        />
      </div>
    </AbsoluteFill>
  );
};
"""

    out["src/remotion/Root.tsx"] = """import React from 'react';
import { Composition, type CalculateMetadataFunction } from 'remotion';
import { MainVideo } from './MainVideo';
import {
  ASPECT_DIMENSIONS,
  DEFAULT_VIDEO_PROPS,
  TOTAL_VIDEO_FRAMES,
  type MainVideoProps,
} from './types';

const calculateMetadata: CalculateMetadataFunction<MainVideoProps> = ({ props }) => {
  const dims = ASPECT_DIMENSIONS[props.aspect] ?? ASPECT_DIMENSIONS['9:16'];
  return {
    durationInFrames: TOTAL_VIDEO_FRAMES,
    fps: 30,
    width: dims.width,
    height: dims.height,
  };
};

export const RemotionRoot: React.FC = () => {
  return (
    <Composition
      id="MainVideo"
      component={MainVideo}
      durationInFrames={TOTAL_VIDEO_FRAMES}
      fps={30}
      width={1080}
      height={1920}
      defaultProps={DEFAULT_VIDEO_PROPS}
      calculateMetadata={calculateMetadata}
    />
  );
};
"""

    out["src/remotion/index.ts"] = """import { registerRoot } from 'remotion';
import { RemotionRoot } from './Root';

registerRoot(RemotionRoot);
"""

    out["src/App.tsx"] = """import React, { memo, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { staticFile } from 'remotion';
import { preloadAudio } from '@remotion/preload';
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
  Sun,
  Type,
  Volume2,
  VolumeX,
} from 'lucide-react';
import { MainVideo } from './remotion/MainVideo';
import {
  ASPECT_DIMENSIONS,
  DEFAULT_VIDEO_PROPS,
  TOTAL_VIDEO_FRAMES,
  VIDEO_SCENES,
  type AspectPreset,
  type MainVideoProps,
} from './remotion/types';

interface LatestRenderMeta {
  fileName: string;
  publicUrl: string;
  sizeLabel?: string;
  compositionId?: string;
  renderedProps?: Partial<MainVideoProps> | null;
}

interface RenderJobState {
  status: 'idle' | 'rendering' | 'done' | 'error';
  progress?: number;
  stage?: string;
  message?: string;
  error?: string | null;
  output?: LatestRenderMeta | null;
}

type InspectorTab = 'style' | 'controls' | 'scenes';

const FPS = 30;

const STUDIO_PALETTES = [
  { id: 'indigo-cyan', name: 'Indigo × Cyan', accent: '#6366f1', secondary: '#06b6d4' },
  { id: 'cobalt-violet', name: 'Cobalt × Violet', accent: '#3b82f6', secondary: '#8b5cf6' },
  { id: 'emerald-teal', name: 'Emerald × Teal', accent: '#10b981', secondary: '#14b8a6' },
  { id: 'amber-coral', name: 'Amber × Coral', accent: '#f59e0b', secondary: '#f43f5e' },
] as const;

function formatClock(frames: number): string {
  const totalSec = Math.max(0, Math.floor(frames / FPS));
  const mins = Math.floor(totalSec / 60);
  const secs = totalSec % 60;
  return `${'$'}{String(mins).padStart(2, '0')}:${'$'}{String(secs).padStart(2, '0')}`;
}

function getSceneIndexForFrame(frame: number): number {
  let idx = 0;
  for (let i = 0; i < VIDEO_SCENES.length; i += 1) {
    if (frame >= (VIDEO_SCENES[i]?.from ?? 0)) {
      idx = i;
    }
  }
  return idx;
}

function serializeComparableProps(p: Partial<MainVideoProps> | null | undefined): string {
  const merged = { ...DEFAULT_VIDEO_PROPS, ...(p ?? {}) };
  return JSON.stringify({
    title: merged.title,
    subtitle: merged.subtitle,
    badgeText: merged.badgeText,
    ctaLabel: merged.ctaLabel,
    accentHex: (merged.accentHex || '').toLowerCase(),
    secondaryHex: (merged.secondaryHex || '').toLowerCase(),
    aspect: merged.aspect,
    bgmPath: merged.bgmPath,
    bgmVolume: Number(merged.bgmVolume ?? 0.42).toFixed(2),
    sfxVolume: Number(merged.sfxVolume ?? 0.55).toFixed(2),
    voiceoverPath: merged.voiceoverPath,
    voiceoverVolume: Number(merged.voiceoverVolume ?? 0.96).toFixed(2),
    showCaptions: merged.showCaptions !== false,
    muted: Boolean(merged.muted),
    showWaveform: merged.showWaveform !== false,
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
  width,
  height,
}: {
  playerRef: React.RefObject<PlayerRef>;
  inputProps: MainVideoProps;
  width: number;
  height: number;
}) {
  return (
    <Player
      ref={playerRef}
      component={MainVideo}
      inputProps={inputProps}
      durationInFrames={TOTAL_VIDEO_FRAMES}
      compositionWidth={width}
      compositionHeight={height}
      fps={FPS}
      controls
      loop
      numberOfSharedAudioTags={6}
      style={{ width: '100%', height: '100%' }}
    />
  );
});

const PlaybackControlsAndScenes = memo(function PlaybackControlsAndScenes({
  playerRef,
  accentHex,
  secondaryHex,
}: {
  playerRef: React.RefObject<PlayerRef>;
  accentHex: string;
  secondaryHex: string;
}) {
  const [isPlaying, setIsPlaying] = useState(false);
  const [activeSceneIdx, setActiveSceneIdx] = useState(0);
  const activeSceneIdxRef = useRef(0);
  const timeReadoutRef = useRef<HTMLDivElement>(null);
  const frameReadoutRef = useRef<HTMLDivElement>(null);
  const progressBarRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    let cleanup: (() => void) | null = null;
    let rafHandle = 0;

    const bindPlayer = () => {
      const player = playerRef.current;
      if (!player) {
        rafHandle = window.requestAnimationFrame(bindPlayer);
        return;
      }

      const syncTelemetry = (frameValue: number) => {
        const clamped = Math.max(0, Math.min(TOTAL_VIDEO_FRAMES, Math.round(frameValue)));
        if (timeReadoutRef.current) {
          timeReadoutRef.current.textContent = `${'$'}{formatClock(clamped)} / ${'$'}{formatClock(TOTAL_VIDEO_FRAMES)}`;
        }
        if (frameReadoutRef.current) {
          frameReadoutRef.current.textContent = `F ${'$'}{String(clamped).padStart(3, '0')}/${'$'}{TOTAL_VIDEO_FRAMES}`;
        }
        if (progressBarRef.current) {
          const ratio = Math.min(1, Math.max(0, clamped / Math.max(1, TOTAL_VIDEO_FRAMES)));
          progressBarRef.current.style.transform = `scaleX(${'$'}{ratio})`;
        }
        const nextScene = getSceneIndexForFrame(clamped);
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
  }, [playerRef]);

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
      player.seekTo(Math.round(ratio * Math.max(1, TOTAL_VIDEO_FRAMES - 1)));
    },
    [playerRef],
  );

  const gradientBg = useMemo(
    () => `linear-gradient(135deg, ${'$'}{accentHex}, ${'$'}{secondaryHex})`,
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
            00:00 / {formatClock(TOTAL_VIDEO_FRAMES)}
          </div>
          <div ref={frameReadoutRef} className="text-[10px] text-[var(--ink-muted)]">
            F 000/{TOTAL_VIDEO_FRAMES}
          </div>
        </div>
      </div>

      <div className="studio-no-scrollbar flex items-center gap-1.5 overflow-x-auto pb-0.5 snap-x">
        {VIDEO_SCENES.map((sc, idx) => {
          const isCurrent = idx === activeSceneIdx;
          return (
            <button
              key={`${'$'}{sc.name}-${'$'}{sc.from}`}
              type="button"
              onClick={() => playerRef.current?.seekTo(sc.from ?? 0)}
              style={isCurrent ? { borderColor: accentHex } : undefined}
              className={`snap-start shrink-0 min-h-[44px] sm:min-h-[38px] px-3 rounded-xl border text-xs font-medium flex items-center gap-1.5 active:scale-[0.98] ${'$'}{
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
  const [aspect, setAspect] = useState<AspectPreset>(DEFAULT_VIDEO_PROPS.aspect ?? '9:16');
  const [safeZone, setSafeZone] = useState(false);
  const [muted, setMuted] = useState(Boolean(DEFAULT_VIDEO_PROPS.muted));
  const [activeTab, setActiveTab] = useState<InspectorTab>('style');
  const [editableProps, setEditableProps] = useState<MainVideoProps>(DEFAULT_VIDEO_PROPS);
  const [latestRender, setLatestRender] = useState<LatestRenderMeta | null>(null);
  const [audioReady, setAudioReady] = useState(false);
  const [renderJob, setRenderJob] = useState<RenderJobState>({ status: 'idle' });

  const dims = ASPECT_DIMENSIONS[aspect] ?? ASPECT_DIMENSIONS['9:16'];
  const isPortrait = dims.height >= dims.width;

  const accentHex = editableProps.accentHex || '#6366f1';
  const secondaryHex = editableProps.secondaryHex || '#06b6d4';
  const twoColorGradient = useMemo(
    () => `linear-gradient(135deg, ${'$'}{accentHex}, ${'$'}{secondaryHex})`,
    [accentHex, secondaryHex],
  );

  const inputProps = useMemo<MainVideoProps>(
    () => ({
      ...editableProps,
      aspect,
      muted,
    }),
    [editableProps, aspect, muted],
  );

  const isPreviewDirty = useMemo(() => {
    const baseline = latestRender?.renderedProps ?? DEFAULT_VIDEO_PROPS;
    return serializeComparableProps(inputProps) !== serializeComparableProps(baseline);
  }, [inputProps, latestRender]);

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
    const rawPaths = [
      editableProps.bgmPath,
      editableProps.voiceoverPath,
      'audio/sfx-pop.wav',
      'audio/sfx-whoosh.wav',
    ]
      .map((p) => (p || '').trim())
      .filter(Boolean);
    const uniquePaths = Array.from(new Set(rawPaths));
    const resolvedUrls = uniquePaths.map((p) => staticFile(p));
    const cleanups = resolvedUrls.map((url) => preloadAudio(url));

    setAudioReady(false);
    Promise.all(
      resolvedUrls.map((url) =>
        fetch(url, { headers: { Range: 'bytes=0-1' } }).catch(() => null),
      ),
    ).then(() => {
      if (active) setAudioReady(true);
    });

    return () => {
      active = false;
      cleanups.forEach((fn) => fn());
    };
  }, [editableProps.bgmPath, editableProps.voiceoverPath]);

  useEffect(() => {
    let active = true;
    fetch('/renders/latest.json')
      .then((res) => (res.ok ? res.json() : null))
      .then((data: LatestRenderMeta | null) => {
        if (active && data && data.publicUrl) setLatestRender(data);
      })
      .catch(() => {});
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    return () => {
      if (pollTimeoutRef.current !== null) {
        window.clearTimeout(pollTimeoutRef.current);
      }
    };
  }, []);

  const scheduleStatusPoll = useCallback((autoDownloadOnFinish: boolean) => {
    if (pollTimeoutRef.current !== null) {
      window.clearTimeout(pollTimeoutRef.current);
    }
    const tick = async () => {
      try {
        const res = await fetch('/api/remotion-render/status');
        if (!res.ok) throw new Error(`HTTP ${'$'}{res.status}`);
        const data = (await res.json()) as RenderJobState;
        setRenderJob(data);
        if (data.status === 'rendering') {
          pollTimeoutRef.current = window.setTimeout(tick, 900);
          return;
        }
        if (data.status === 'done' && data.output?.publicUrl) {
          setLatestRender(data.output);
          if (autoDownloadOnFinish) {
            triggerFileDownload(data.output);
          }
        }
      } catch (err) {
        setRenderJob({
          status: 'error',
          error: err instanceof Error ? err.message : 'Gagal memantau status render',
        });
      }
    };
    pollTimeoutRef.current = window.setTimeout(tick, 700);
  }, []);

  const handleRenderAndDownload = useCallback(async () => {
    if (!isPreviewDirty && latestRender?.publicUrl) {
      triggerFileDownload(latestRender);
      return;
    }
    setRenderJob({
      status: 'rendering',
      progress: 5,
      stage: 'Mengirim setelan preview…',
      message: 'Merender MP4 sesuai setelan preview…',
    });
    try {
      const res = await fetch('/api/remotion-render', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          compositionId: 'MainVideo',
          codec: 'h264',
          props: inputProps,
        }),
      });
      const data = (await res.json().catch(() => ({}))) as RenderJobState & { ok?: boolean };
      if (!res.ok) {
        setRenderJob({
          status: 'error',
          error: data.error || `Gagal memulai render (HTTP ${'$'}{res.status})`,
        });
        return;
      }
      setRenderJob({
        status: data.status || 'rendering',
        progress: data.progress ?? 8,
        stage: data.stage || 'Rendering H.264 + Audio…',
        message: data.message,
      });
      scheduleStatusPoll(true);
    } catch (err) {
      setRenderJob({
        status: 'error',
        error: err instanceof Error ? err.message : 'Koneksi ke endpoint render gagal',
      });
    }
  }, [inputProps, isPreviewDirty, latestRender, scheduleStatusPoll]);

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
    setEditableProps(DEFAULT_VIDEO_PROPS);
    setAspect(DEFAULT_VIDEO_PROPS.aspect ?? '9:16');
    setMuted(Boolean(DEFAULT_VIDEO_PROPS.muted));
  }, []);

  const rootStyle = useMemo(
    () =>
      ({
        '--studio-c1': accentHex,
        '--studio-c2': secondaryHex,
      }) as React.CSSProperties,
    [accentHex, secondaryHex],
  );

  const isRendering = renderJob.status === 'rendering';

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
                <CheckCircle2 className={`w-3 h-3 ${'$'}{audioReady ? 'text-emerald-400' : 'text-amber-400'}`} />
                <span>{audioReady ? 'Audio Siap' : 'Memuat Audio…'}</span>
              </span>
            </div>
            <div className="text-[11px] text-[var(--ink-muted)] font-mono tabular-nums truncate">
              {dims.width}×{dims.height} • {FPS}fps • {(TOTAL_VIDEO_FRAMES / FPS).toFixed(1)}s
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
                : isPreviewDirty || !latestRender
                  ? 'Render & Download MP4 sesuai preview'
                  : `Download ${'$'}{latestRender.fileName}`
            }
          >
            {isRendering ? (
              <Loader2 className="w-4 h-4 shrink-0 animate-spin" />
            ) : isPreviewDirty || !latestRender ? (
              <RefreshCw className="w-4 h-4 shrink-0" />
            ) : (
              <Download className="w-4 h-4 shrink-0" />
            )}
            <span className="hidden sm:inline">
              {isRendering
                ? `Render ${'$'}{renderJob.progress ?? 0}%`
                : isPreviewDirty || !latestRender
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
                    className={`min-h-[44px] sm:min-h-[36px] px-3 rounded-xl text-xs font-semibold border active:scale-[0.98] ${'$'}{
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
                className={`min-h-[44px] sm:min-h-[36px] px-3 rounded-xl text-xs font-semibold border flex items-center gap-1.5 active:scale-[0.98] ${'$'}{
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
                style={safeZone ? { borderColor: accentHex } : undefined}
                className={`min-h-[44px] sm:min-h-[36px] px-3 rounded-xl text-xs font-semibold border flex items-center gap-1.5 active:scale-[0.98] ${'$'}{
                  safeZone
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
                aspectRatio: `${'$'}{dims.width} / ${'$'}{dims.height}`,
                width: isPortrait ? 'auto' : '100%',
                height: isPortrait ? 'min(56svh, 540px)' : 'auto',
                maxWidth: isPortrait ? '100%' : '780px',
                maxHeight: '64svh',
              }}
            >
              <StudioPlayerCanvas
                playerRef={playerRef}
                inputProps={inputProps}
                width={dims.width}
                height={dims.height}
              />

              {safeZone && (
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
              accentHex={accentHex}
              secondaryHex={secondaryHex}
            />
          </div>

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
                      ? `Merender MP4 Sesuai Preview (${'$'}{renderJob.progress ?? 0}%)`
                      : isPreviewDirty || !latestRender
                        ? 'Setelan Preview Berubah — Render MP4 Baru'
                        : `Video MP4 Sinkron (${'$'}{latestRender.fileName})`}
                  </div>
                  <div className="text-[11px] text-[var(--ink-muted)] truncate">
                    {isRendering
                      ? (renderJob.stage || 'Menjalankan Remotion CLI…')
                      : renderJob.status === 'error'
                        ? (renderJob.error || 'Render gagal, coba lagi.')
                        : isPreviewDirty || !latestRender
                          ? `Warna ${'$'}{accentHex}, rasio ${'$'}{aspect}, waveform ${'$'}{inputProps.showWaveform ? 'on' : 'off'}, caption ${'$'}{inputProps.showCaptions ? 'on' : 'off'}`
                          : `${'$'}{latestRender.sizeLabel ? `${'$'}{latestRender.sizeLabel} • ` : ''}Komposisi ${'$'}{latestRender.compositionId || 'MainVideo'} • H.264 + Audio`}
                  </div>
                </div>
              </div>
              <button
                type="button"
                onClick={handleRenderAndDownload}
                disabled={isRendering}
                style={{ background: twoColorGradient }}
                className="shrink-0 min-h-[44px] sm:min-h-[38px] px-3.5 rounded-xl text-white text-xs font-semibold flex items-center gap-1.5 active:scale-[0.98] disabled:opacity-75"
              >
                {isRendering ? (
                  <Loader2 className="w-3.5 h-3.5 animate-spin" />
                ) : isPreviewDirty || !latestRender ? (
                  <RefreshCw className="w-3.5 h-3.5" />
                ) : (
                  <Download className="w-3.5 h-3.5" />
                )}
                <span>
                  {isRendering
                    ? 'Merender…'
                    : isPreviewDirty || !latestRender
                      ? 'Render & Unduh'
                      : 'Simpan MP4'}
                </span>
              </button>
            </div>
            {isRendering && (
              <div className="w-full h-1.5 rounded-full bg-[var(--surface-subtle)] overflow-hidden">
                <div
                  style={{
                    width: `${'$'}{Math.max(4, Math.min(100, renderJob.progress ?? 5))}%`,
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
              className={`min-h-[44px] rounded-xl text-xs font-semibold flex items-center justify-center gap-1.5 ${'$'}{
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
              className={`min-h-[44px] rounded-xl text-xs font-semibold flex items-center justify-center gap-1.5 ${'$'}{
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
              className={`min-h-[44px] rounded-xl text-xs font-semibold flex items-center justify-center gap-1.5 ${'$'}{
                activeTab === 'scenes'
                  ? 'bg-[var(--surface)] text-[var(--ink)] shadow-sm border border-[var(--border)]'
                  : 'text-[var(--ink-muted)]'
              }`}
            >
              <Layers className="w-3.5 h-3.5" />
              <span>Scene</span>
            </button>
          </div>

          <section
            className={`studio-panel rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-4 shadow-soft ${'$'}{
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
                    className={`min-h-[48px] px-3 py-2 rounded-xl border flex items-center justify-between gap-3 text-left active:scale-[0.99] ${'$'}{
                      selected
                        ? 'bg-[var(--surface-elevated)] text-[var(--ink)]'
                        : 'bg-[var(--surface)] border-[var(--border)] text-[var(--ink-muted)] hover:text-[var(--ink)]'
                    }`}
                  >
                    <div className="flex items-center gap-2.5 min-w-0">
                      <span
                        className="w-7 h-7 rounded-lg shrink-0 border border-black/10"
                        style={{
                          background: `linear-gradient(135deg, ${'$'}{palette.accent}, ${'$'}{palette.secondary})`,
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
            className={`studio-panel rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-4 shadow-soft space-y-3.5 ${'$'}{
              activeTab === 'controls' ? 'block' : 'hidden lg:block'
            }`}
          >
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-2 text-xs font-bold text-[var(--ink)]">
                <SlidersHorizontal className="w-4 h-4 text-[var(--ink-muted)]" />
                <span>Kontrol Audio, Caption & Teks</span>
              </div>
            </div>

            <div className="grid grid-cols-2 gap-2">
              <button
                type="button"
                onClick={() => setEditableProps((p) => ({ ...p, showCaptions: !(p.showCaptions ?? true) }))}
                style={editableProps.showCaptions !== false ? { borderColor: accentHex } : undefined}
                className={`min-h-[44px] px-3 rounded-xl border text-xs font-semibold flex items-center justify-center gap-1.5 active:scale-[0.98] ${'$'}{
                  editableProps.showCaptions !== false
                    ? 'bg-[var(--surface-elevated)] text-[var(--ink)]'
                    : 'bg-[var(--surface)] border-[var(--border)] text-[var(--ink-muted)]'
                }`}
              >
                <Type className="w-3.5 h-3.5" />
                <span>{editableProps.showCaptions !== false ? 'Subtitle Aktif' : 'Subtitle Mati'}</span>
              </button>

              <button
                type="button"
                onClick={() => setEditableProps((p) => ({ ...p, showWaveform: !(p.showWaveform ?? true) }))}
                style={editableProps.showWaveform !== false ? { borderColor: secondaryHex } : undefined}
                className={`min-h-[44px] px-3 rounded-xl border text-xs font-semibold flex items-center justify-center gap-1.5 active:scale-[0.98] ${'$'}{
                  editableProps.showWaveform !== false
                    ? 'bg-[var(--surface-elevated)] text-[var(--ink)]'
                    : 'bg-[var(--surface)] border-[var(--border)] text-[var(--ink-muted)]'
                }`}
              >
                <Activity className="w-3.5 h-3.5" />
                <span>{editableProps.showWaveform !== false ? 'Waveform On' : 'Waveform Off'}</span>
              </button>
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
          </section>

          <section
            className={`studio-panel rounded-2xl border border-[var(--border)] bg-[var(--surface)] p-4 shadow-soft ${'$'}{
              activeTab === 'scenes' ? 'block' : 'hidden lg:block'
            }`}
          >
            <div className="flex items-center justify-between gap-2 mb-3">
              <div className="flex items-center gap-2 text-xs font-bold text-[var(--ink)]">
                <Layers className="w-4 h-4 text-[var(--ink-muted)]" />
                <span>Struktur {VIDEO_SCENES.length} Adegan</span>
              </div>
              <span className="text-[11px] font-mono tabular-nums text-[var(--ink-muted)]">
                {TOTAL_VIDEO_FRAMES}f • {(TOTAL_VIDEO_FRAMES / FPS).toFixed(1)}s
              </span>
            </div>

            <div className="space-y-1.5">
              {VIDEO_SCENES.map((sc, idx) => {
                const start = sc.from ?? 0;
                const dur = sc.durationInFrames ?? 60;
                return (
                  <button
                    key={`${'$'}{sc.name}-${'$'}{idx}`}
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
                      {start}f • {(dur / FPS).toFixed(1)}s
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
"""
    out["src/main.tsx"] = """import React from 'react';
import ReactDOM from 'react-dom/client';
import App from './App';
import './index.css';

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <App />
  </React.StrictMode>,
);
"""
    out["README.md"] = """# $title

Video motion graphics **Remotion 4** dibangun di Adam Studio (Reanimate × Emergent Agent Harness).

```bash
npm install
npm run dev      # Preview interaktif @remotion/player
npm run studio   # Buka Remotion Studio CLI
npm run render   # Render MP4 nyata (out/video.mp4)
```
"""
    return out
}
