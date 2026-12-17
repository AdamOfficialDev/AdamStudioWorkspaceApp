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
        if (designArchetype.isBlank() || designArchetype == "neutral") "fintech-dark" else designArchetype,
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
    out["vite.config.ts"] = """import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import path from 'path';

export default defineConfig({
  plugins: [react(), tailwindcss()],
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
    )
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
  accentHex: '#8b5cf6',
  secondaryHex: '#10b981',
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

  const badgeScale = spring({
    frame,
    fps,
    config: { damping: 14, stiffness: 170, mass: 0.85 },
  });
  const titleSpring = spring({
    frame: Math.max(0, frame - 6),
    fps,
    config: { damping: 15, stiffness: 150, mass: 0.9 },
  });
  const subOpacity = interpolate(frame, [14, 28], [0, 1], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });
  const subY = interpolate(frame, [14, 28], [26, 0], {
    extrapolateLeft: 'clamp',
    extrapolateRight: 'clamp',
  });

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
            fontSize: Math.round(baseUnit * (isPortrait ? 0.086 : 0.078)),
            lineHeight: 1.04,
            fontWeight: 800,
            letterSpacing: '-0.035em',
            color: '#ffffff',
            transform: `translateY(${'$'}{(1 - titleSpring) * 48}px) scale(${'$'}{0.92 + titleSpring * 0.08})`,
            opacity: titleSpring,
          }}
        >
          {title}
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

        <div
          style={{
            marginTop: baseUnit * 0.016,
            width: interpolate(frame, [10, 40], [0, baseUnit * 0.22], {
              extrapolateLeft: 'clamp',
              extrapolateRight: 'clamp',
            }),
            height: 4,
            borderRadius: 999,
            background: `linear-gradient(90deg, ${'$'}{accentHex}, ${'$'}{secondaryHex})`,
          }}
        />
      </div>
    </AbsoluteFill>
  );
};
"""

    out["src/remotion/scenes/ShowcaseScene.tsx"] = """import React from 'react';
import { AbsoluteFill, interpolate, spring, useCurrentFrame, useVideoConfig } from 'remotion';
import type { MainVideoProps } from '../types';

const HIGHLIGHTS = [
  { tag: '01', label: 'Spring Physics', detail: '60fps responsive motion curves', tone: '#8b5cf6' },
  { tag: '02', label: 'Multi-Scene Graph', detail: 'Modular TSX sequences & transitions', tone: '#10b981' },
  { tag: '03', label: 'MP4 CLI Render', detail: 'Export HD langsung dari Daytona VM', tone: '#38bdf8' },
];

export const ShowcaseScene: React.FC<MainVideoProps> = ({ accentHex }) => {
  const frame = useCurrentFrame();
  const { fps, width, height } = useVideoConfig();
  const isPortrait = height >= width;
  const baseUnit = Math.min(width, height);

  const headingIn = spring({
    frame,
    fps,
    config: { damping: 16, stiffness: 165 },
  });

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
          gap: baseUnit * 0.026,
        }}
      >
        <div
          style={{
            opacity: headingIn,
            transform: `translateY(${'$'}{(1 - headingIn) * 24}px)`,
            fontSize: Math.round(baseUnit * 0.056),
            fontWeight: 800,
            letterSpacing: '-0.03em',
            color: '#f8fafc',
            marginBottom: baseUnit * 0.01,
          }}
        >
          Engineered Frame by Frame
        </div>

        <div
          style={{
            display: 'flex',
            flexDirection: isPortrait ? 'column' : 'row',
            gap: baseUnit * 0.022,
          }}
        >
          {HIGHLIGHTS.map((item, idx) => {
            const delay = idx * 8;
            const enter = spring({
              frame: Math.max(0, frame - delay),
              fps,
              config: { damping: 14, stiffness: 155, mass: 0.9 },
            });
            const barWidth = interpolate(frame - delay, [6, 36], [12, 100], {
              extrapolateLeft: 'clamp',
              extrapolateRight: 'clamp',
            });
            return (
              <div
                key={item.tag}
                style={{
                  flex: 1,
                  opacity: enter,
                  transform: `translateY(${'$'}{(1 - enter) * 36}px) scale(${'$'}{0.95 + enter * 0.05})`,
                  background: 'rgba(17, 19, 30, 0.86)',
                  border: `1.5px solid ${'$'}{item.tone}55`,
                  borderRadius: baseUnit * 0.024,
                  padding: baseUnit * 0.03,
                  display: 'flex',
                  flexDirection: 'column',
                  gap: baseUnit * 0.012,
                  boxShadow: `0 18px 40px rgba(0,0,0,0.35)`,
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', gap: baseUnit * 0.014 }}>
                  <span
                    style={{
                      fontFamily: 'monospace',
                      fontSize: Math.round(baseUnit * 0.024),
                      fontWeight: 700,
                      color: item.tone,
                      background: `${'$'}{item.tone}22`,
                      padding: `${'$'}{baseUnit * 0.006}px ${'$'}{baseUnit * 0.012}px`,
                      borderRadius: 8,
                    }}
                  >
                    {item.tag}
                  </span>
                  <span
                    style={{
                      fontSize: Math.round(baseUnit * 0.034),
                      fontWeight: 700,
                      color: '#ffffff',
                    }}
                  >
                    {item.label}
                  </span>
                </div>
                <div
                  style={{
                    fontSize: Math.round(baseUnit * 0.025),
                    color: '#94a3b8',
                    lineHeight: 1.35,
                  }}
                >
                  {item.detail}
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
                      background: idx === 0 ? accentHex : item.tone,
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
import type { MainVideoProps } from '../types';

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
    interpolate(frame, [0, 32], [0, 60], {
      extrapolateLeft: 'clamp',
      extrapolateRight: 'clamp',
    }),
  );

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
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          textAlign: 'center',
          gap: baseUnit * 0.024,
          opacity: pop,
          transform: `scale(${'$'}{0.88 + pop * 0.12})`,
        }}
      >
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
            boxShadow: `0 16px 36px ${'$'}{accentHex}44`,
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
import { linearTiming, TransitionSeries } from '@remotion/transitions';
import { fade } from '@remotion/transitions/fade';
import { slide } from '@remotion/transitions/slide';
import type { MainVideoProps } from './types';
import { CTA_SCENE_DURATION } from './types';
import { VOICEOVER_AUDIO_PATH, VOICEOVER_CAPTIONS } from './captions';
import { HookScene } from './scenes/HookScene';
import { ShowcaseScene } from './scenes/ShowcaseScene';
import { CtaScene } from './scenes/CtaScene';

export const MainVideo: React.FC<MainVideoProps> = (props) => {
  const frame = useCurrentFrame();
  const { durationInFrames, fps, width, height } = useVideoConfig();
  const progress = Math.min(1, Math.max(0, frame / Math.max(1, durationInFrames - 1)));
  const glowShift = interpolate(frame, [0, durationInFrames], [0, 35]);
  const voPath = (props.voiceoverPath ?? VOICEOVER_AUDIO_PATH).trim();
  const hasVoiceover = voPath.length > 0;
  const rawBgmVol = props.muted ? 0 : Math.max(0, Math.min(1, props.bgmVolume ?? 0.42));
  const bgmVol = hasVoiceover ? rawBgmVol * 0.42 : rawBgmVol;
  const voVol = props.muted ? 0 : Math.max(0, Math.min(1, props.voiceoverVolume ?? 0.96));
  const sfxVol = props.muted ? 0 : Math.max(0, Math.min(1, props.sfxVolume ?? 0.55));
  const beatPhase = ((frame / Math.max(1, fps)) * 2.0) % 1;
  const baseUnit = Math.min(width, height);
  const activeCueIdx = VOICEOVER_CAPTIONS.findIndex(
    (c) => frame >= c.startFrame && frame <= c.endFrame,
  );
  const captionGroupStart = activeCueIdx >= 0 ? Math.floor(activeCueIdx / 3) * 3 : -1;
  const captionWindow = captionGroupStart >= 0
    ? VOICEOVER_CAPTIONS.slice(captionGroupStart, captionGroupStart + 3)
    : [];

  return (
    <AbsoluteFill
      style={{
        backgroundColor: '#07080f',
        fontFamily: 'Inter, -apple-system, BlinkMacSystemFont, sans-serif',
        overflow: 'hidden',
      }}
    >
      {props.bgmPath ? (
        <Audio src={staticFile(props.bgmPath)} volume={bgmVol} loop />
      ) : null}
      {hasVoiceover ? (
        <Sequence from={0}>
          <Audio src={staticFile(voPath)} volume={voVol} />
        </Sequence>
      ) : null}
      <Sequence from={6} durationInFrames={16}>
        <Audio src={staticFile('audio/sfx-pop.wav')} volume={sfxVol * 0.8} />
      </Sequence>
      <Sequence from={55} durationInFrames={20}>
        <Audio src={staticFile('audio/sfx-whoosh.wav')} volume={sfxVol} />
      </Sequence>
      <Sequence from={120} durationInFrames={20}>
        <Audio src={staticFile('audio/sfx-whoosh.wav')} volume={sfxVol} />
      </Sequence>

      <AbsoluteFill
        style={{
          background: `radial-gradient(circle at 50% ${'$'}{22 + glowShift * 0.25}%, ${'$'}{props.accentHex}33 0%, rgba(10,12,24,0.92) 55%, #06070d 100%)`,
        }}
      />
      <AbsoluteFill
        style={{
          backgroundImage:
            'linear-gradient(rgba(148,163,184,0.06) 1px, transparent 1px), linear-gradient(90deg, rgba(148,163,184,0.06) 1px, transparent 1px)',
          backgroundSize: `${'$'}{Math.round(baseUnit / 12)}px ${'$'}{Math.round(baseUnit / 12)}px`,
        }}
      />

      <TransitionSeries>
        <TransitionSeries.Sequence durationInFrames={65}>
          <HookScene {...props} />
        </TransitionSeries.Sequence>
        <TransitionSeries.Transition
          presentation={slide({ direction: 'from-bottom' })}
          timing={linearTiming({ durationInFrames: 10 })}
        />
        <TransitionSeries.Sequence durationInFrames={75}>
          <ShowcaseScene {...props} />
        </TransitionSeries.Sequence>
        <TransitionSeries.Transition
          presentation={fade()}
          timing={linearTiming({ durationInFrames: 10 })}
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
              backgroundColor: 'rgba(7, 8, 15, 0.78)',
              border: `1.5px solid ${'$'}{props.accentHex}66`,
              boxShadow: '0 12px 30px rgba(0,0,0,0.45)',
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
                    textShadow: isActive ? `0 0 18px ${'$'}{props.accentHex}` : 'none',
                    transform: isActive ? 'scale(1.06)' : 'scale(1)',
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
            height: 22,
            opacity: props.muted ? 0.25 : 0.85,
          }}
        >
          {Array.from({ length: 12 }).map((_, idx) => {
            const wave = Math.abs(Math.sin(beatPhase * Math.PI * 2 + idx * 0.65));
            const hPx = Math.round(5 + wave * 16);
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

    out["src/App.tsx"] = """import React, { useEffect, useMemo, useRef, useState } from 'react';
import { Player, type PlayerRef } from '@remotion/player';
import {
  Film,
  Shield,
  Download,
  Play,
  Pause,
  Sparkles,
  Volume2,
  VolumeX,
  SlidersHorizontal,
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
}

export default function App() {
  const playerRef = useRef<PlayerRef>(null);
  const [aspect, setAspect] = useState<AspectPreset>('9:16');
  const [safeZone, setSafeZone] = useState(false);
  const [isPlaying, setIsPlaying] = useState(true);
  const [muted, setMuted] = useState(false);
  const [showPropsPanel, setShowPropsPanel] = useState(false);
  const [editableProps, setEditableProps] = useState<MainVideoProps>(DEFAULT_VIDEO_PROPS);
  const [currentFrame, setCurrentFrame] = useState(0);
  const [latestRender, setLatestRender] = useState<LatestRenderMeta | null>(null);

  const dims = ASPECT_DIMENSIONS[aspect];
  const inputProps = useMemo(
    () => ({
      ...editableProps,
      aspect,
      muted,
    }),
    [editableProps, aspect, muted],
  );

  useEffect(() => {
    const id = window.setInterval(() => {
      const f = playerRef.current?.getCurrentFrame();
      if (typeof f === 'number') setCurrentFrame(f);
    }, 80);
    return () => window.clearInterval(id);
  }, []);

  useEffect(() => {
    fetch('/renders/latest.json')
      .then((res) => (res.ok ? res.json() : null))
      .then((data: LatestRenderMeta | null) => {
        if (data && data.publicUrl) setLatestRender(data);
      })
      .catch(() => {});
  }, []);

  const togglePlay = () => {
    if (!playerRef.current) return;
    if (isPlaying) {
      playerRef.current.pause();
      setIsPlaying(false);
    } else {
      playerRef.current.play();
      setIsPlaying(true);
    }
  };

  return (
    <div className="min-h-screen bg-[#07080f] text-slate-100 flex flex-col">
      <header className="border-b border-white/10 bg-[#0d0f1a]/90 backdrop-blur px-4 py-2.5 flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <div className="w-7 h-7 rounded-lg bg-violet-500/20 border border-violet-400/40 flex items-center justify-center text-violet-300">
            <Film className="w-4 h-4" />
          </div>
          <div>
            <div className="text-xs font-bold tracking-tight flex items-center gap-1.5">
              <span>{editableProps.title}</span>
              <span className="px-1.5 py-0.5 rounded bg-violet-500/20 text-violet-300 font-mono text-[10px]">
                REMOTION 4
              </span>
            </div>
            <div className="text-[11px] text-slate-400 font-mono">
              {dims.width}x{dims.height} • 30fps • F {String(currentFrame).padStart(3, '0')}/{TOTAL_VIDEO_FRAMES}
            </div>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-1.5">
          {(['9:16', '16:9', '1:1', '4:5'] as AspectPreset[]).map((ratio) => (
            <button
              key={ratio}
              type="button"
              onClick={() => setAspect(ratio)}
              className={`px-2.5 py-1.5 rounded-lg text-xs font-semibold transition border ${'$'}{
                aspect === ratio
                  ? 'bg-violet-500/25 border-violet-400/70 text-violet-200'
                  : 'bg-white/5 border-white/10 text-slate-400 hover:text-slate-200'
              }`}
            >
              {ratio}
            </button>
          ))}
          <button
            type="button"
            onClick={() => setMuted((v) => !v)}
            className={`px-2.5 py-1.5 rounded-lg text-xs font-semibold transition border flex items-center gap-1 ${'$'}{
              !muted
                ? 'bg-emerald-500/15 border-emerald-400/50 text-emerald-200'
                : 'bg-white/5 border-white/10 text-slate-400'
            }`}
          >
            {muted ? <VolumeX className="w-3.5 h-3.5" /> : <Volume2 className="w-3.5 h-3.5" />}
            <span>{muted ? 'Muted' : 'Audio'}</span>
          </button>
          <button
            type="button"
            onClick={() => setShowPropsPanel((v) => !v)}
            className={`px-2.5 py-1.5 rounded-lg text-xs font-semibold transition border flex items-center gap-1 ${'$'}{
              showPropsPanel
                ? 'bg-violet-500/25 border-violet-400/70 text-violet-200'
                : 'bg-white/5 border-white/10 text-slate-300 hover:bg-white/10'
            }`}
          >
            <SlidersHorizontal className="w-3.5 h-3.5" />
            <span>Props</span>
          </button>
          <button
            type="button"
            onClick={() => setSafeZone((v) => !v)}
            className={`px-2.5 py-1.5 rounded-lg text-xs font-semibold transition border flex items-center gap-1 ${'$'}{
              safeZone
                ? 'bg-rose-500/20 border-rose-400/60 text-rose-200'
                : 'bg-white/5 border-white/10 text-slate-300 hover:bg-white/10'
            }`}
          >
            <Shield className="w-3.5 h-3.5" />
            <span>Safe Zone</span>
          </button>
        </div>
      </header>

      {showPropsPanel && (
        <section className="border-b border-white/10 bg-[#0b0d17] px-4 py-3 grid grid-cols-1 sm:grid-cols-2 md:grid-cols-4 gap-2.5">
          <label className="flex flex-col gap-1 text-[11px] text-slate-300">
            <span>Judul</span>
            <input
              type="text"
              value={editableProps.title}
              onChange={(e) => setEditableProps((p) => ({ ...p, title: e.target.value }))}
              className="px-2.5 py-1.5 rounded-lg bg-white/5 border border-white/15 text-xs text-white focus:outline-none focus:border-violet-400"
            />
          </label>
          <label className="flex flex-col gap-1 text-[11px] text-slate-300">
            <span>Subjudul</span>
            <input
              type="text"
              value={editableProps.subtitle}
              onChange={(e) => setEditableProps((p) => ({ ...p, subtitle: e.target.value }))}
              className="px-2.5 py-1.5 rounded-lg bg-white/5 border border-white/15 text-xs text-white focus:outline-none focus:border-violet-400"
            />
          </label>
          <label className="flex flex-col gap-1 text-[11px] text-slate-300">
            <span>CTA Label</span>
            <input
              type="text"
              value={editableProps.ctaLabel}
              onChange={(e) => setEditableProps((p) => ({ ...p, ctaLabel: e.target.value }))}
              className="px-2.5 py-1.5 rounded-lg bg-white/5 border border-white/15 text-xs text-white focus:outline-none focus:border-violet-400"
            />
          </label>
          <label className="flex flex-col gap-1 text-[11px] text-slate-300">
            <span>Volume BGM ({Math.round(editableProps.bgmVolume * 100)}%)</span>
            <input
              type="range"
              min={0}
              max={1}
              step={0.05}
              value={editableProps.bgmVolume}
              onChange={(e) => setEditableProps((p) => ({ ...p, bgmVolume: Number(e.target.value) }))}
              className="accent-violet-500 mt-1.5"
            />
          </label>
        </section>
      )}

      <main className="flex-1 flex flex-col items-center justify-center p-4 gap-3">
        <div
          className="relative rounded-2xl overflow-hidden border border-white/15 shadow-2xl bg-black"
          style={{
            aspectRatio: `${'$'}{dims.width} / ${'$'}{dims.height}`,
            maxHeight: '66vh',
            maxWidth: '94vw',
            width: aspect === '9:16' || aspect === '4:5' ? 'auto' : 'min(820px, 94vw)',
            height: aspect === '9:16' || aspect === '4:5' ? '62vh' : 'auto',
          }}
        >
          <Player
            ref={playerRef}
            component={MainVideo}
            inputProps={inputProps}
            durationInFrames={TOTAL_VIDEO_FRAMES}
            compositionWidth={dims.width}
            compositionHeight={dims.height}
            fps={30}
            controls
            loop
            autoPlay
            style={{ width: '100%', height: '100%' }}
          />
          {safeZone && (
            <div className="pointer-events-none absolute inset-0 border-2 border-dashed border-rose-400/60 rounded-2xl">
              <div className="absolute right-2.5 bottom-20 flex flex-col gap-2 text-[11px] text-white/80">
                <div className="w-7 h-7 rounded-full bg-black/50 border border-white/30 grid place-items-center">♥</div>
                <div className="w-7 h-7 rounded-full bg-black/50 border border-white/30 grid place-items-center">💬</div>
                <div className="w-7 h-7 rounded-full bg-black/50 border border-white/30 grid place-items-center">↗</div>
              </div>
              <div className="absolute left-3 right-14 bottom-4 px-2.5 py-1.5 rounded-lg border border-dashed border-rose-400/60 bg-black/45 text-[10px] text-rose-100">
                TikTok / Reels Safe Zone Overlay
              </div>
            </div>
          )}
        </div>

        <div className="flex flex-wrap items-center justify-center gap-2">
          <button
            type="button"
            onClick={togglePlay}
            className="px-3 py-1.5 rounded-lg bg-violet-600 hover:bg-violet-500 text-white text-xs font-semibold flex items-center gap-1.5"
          >
            {isPlaying ? <Pause className="w-3.5 h-3.5" /> : <Play className="w-3.5 h-3.5" />}
            <span>{isPlaying ? 'Pause' : 'Play'}</span>
          </button>
          {VIDEO_SCENES.map((sc) => (
            <button
              key={sc.name}
              type="button"
              onClick={() => playerRef.current?.seekTo(sc.from)}
              className="px-2.5 py-1.5 rounded-lg bg-white/5 hover:bg-white/10 border border-white/10 text-xs font-medium text-slate-200"
            >
              {sc.name} ({sc.from}f)
            </button>
          ))}
        </div>

        {latestRender && (
          <a
            href={latestRender.publicUrl}
            download={latestRender.fileName}
            className="inline-flex items-center gap-2 px-3.5 py-2 rounded-xl bg-emerald-500/15 border border-emerald-400/45 text-emerald-200 text-xs font-semibold hover:bg-emerald-500/25 transition"
          >
            <Sparkles className="w-3.5 h-3.5" />
            <span>Download Rendered MP4 ({latestRender.fileName})</span>
            <Download className="w-3.5 h-3.5" />
          </a>
        )}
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
