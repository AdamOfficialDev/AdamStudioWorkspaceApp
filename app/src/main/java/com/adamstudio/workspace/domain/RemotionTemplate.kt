package com.adamstudio.workspace.domain

import org.json.JSONObject

private const val REMOTION_VERSION = "4.0.450"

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
        .put("@remotion/captions", REMOTION_VERSION)
        .put("@remotion/layout-utils", REMOTION_VERSION)
        .put("@remotion/animation-utils", REMOTION_VERSION)
        .put("@remotion/sfx", REMOTION_VERSION)
        .put("@remotion/lottie", REMOTION_VERSION)
        .put("lottie-web", "^5.12.2")
        .put("roughjs", "^4.6.6")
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

    val remotionOverridePackages = listOf(
        "remotion",
        "@remotion/cli",
        "@remotion/player",
        "@remotion/bundler",
        "@remotion/renderer",
        "@remotion/studio",
        "@remotion/studio-shared",
        "@remotion/studio-server",
        "@remotion/transitions",
        "@remotion/shapes",
        "@remotion/google-fonts",
        "@remotion/media-utils",
        "@remotion/preload",
        "@remotion/paths",
        "@remotion/noise",
        "@remotion/light-leaks",
        "@remotion/captions",
        "@remotion/layout-utils",
        "@remotion/animation-utils",
        "@remotion/sfx",
        "@remotion/lottie",
    )
    val overrides = JSONObject()
    remotionOverridePackages.forEach { pkg -> overrides.put(pkg, REMOTION_VERSION) }

    val pkgJson = JSONObject()
        .put("name", slug)
        .put("private", true)
        .put("version", "0.1.0")
        .put("type", "module")
        .put("scripts", scripts)
        .put("dependencies", deps)
        .put("devDependencies", devDeps)
        .put("overrides", overrides)
        .toString(2) + "\n"

    val escapedTitle = JSONObject.quote(title)
    val starterAudioBundle = RemotionAudioGenerator.getStarterAudioBundle()

    val out = linkedMapOf<String, String>()
    out["package.json"] = pkgJson
    out[".gitignore"] = "node_modules/\ndist/\nout/\n.remotion/\n.env\n.env.local\n.DS_Store\n"
    starterAudioBundle.forEach { (path, dataUri) -> out[path] = dataUri }
    out["remotion.config.ts"] = """import fs from 'fs';
import { Config } from '@remotion/cli/config';

Config.setVideoImageFormat('jpeg');
Config.setOverwriteOutput(true);
Config.setChromeMode('chrome-for-testing');
Config.setChromiumOpenGlRenderer('swangle');
Config.setOffthreadVideoCacheSizeInBytes(512 * 1024 * 1024);

const systemChromium = ['/usr/bin/chromium', '/usr/bin/chromium-browser'].find((bin) =>
  fs.existsSync(bin),
);
if (systemChromium) {
  Config.setBrowserExecutable(systemChromium);
}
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
    out["vite.config.ts"] = TemplateResourceLoader.load(
        "remotion/vite.config.ts.tpl",
        mapOf("SAFE_PORT" to safePort.toString()),
    )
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
    out["src/remotion/types.ts"] = TemplateResourceLoader.load(
        "remotion/src/remotion/types.ts.tpl",
        mapOf("ESCAPED_TITLE" to escapedTitle),
    )
    out["src/remotion/layout.ts"] = TemplateResourceLoader.load("remotion/src/remotion/layout.ts.tpl")
    out["src/remotion/audioCatalog.ts"] = TemplateResourceLoader.load("remotion/src/remotion/audioCatalog.ts.tpl")
    out["src/remotion/lutCatalog.ts"] = TemplateResourceLoader.load("remotion/src/remotion/lutCatalog.ts.tpl")
    out["src/remotion/fonts.ts"] = TemplateResourceLoader.load("remotion/src/remotion/fonts.ts.tpl")
    out["src/remotion/director/directorPalette.ts"] = TemplateResourceLoader.load("remotion/src/remotion/director/directorPalette.ts.tpl")
    out["src/remotion/director/directorArc.ts"] = TemplateResourceLoader.load("remotion/src/remotion/director/directorArc.ts.tpl")
    out["src/remotion/director.ts"] = TemplateResourceLoader.load("remotion/src/remotion/director.ts.tpl")
    out["src/remotion/edl/edlAudio.ts"] = TemplateResourceLoader.load("remotion/src/remotion/edl/edlAudio.ts.tpl")
    out["src/remotion/edl/edlKeyframes.ts"] = TemplateResourceLoader.load("remotion/src/remotion/edl/edlKeyframes.ts.tpl")
    out["src/remotion/edl.ts"] = TemplateResourceLoader.load("remotion/src/remotion/edl.ts.tpl")
    out["src/remotion/GenreOverlays.tsx"] = TemplateResourceLoader.load("remotion/src/remotion/GenreOverlays.tsx.tpl")
    out["src/remotion/cutaways/cutawayShared.ts"] = TemplateResourceLoader.load("remotion/src/remotion/cutaways/cutawayShared.ts.tpl")
    out["src/remotion/MotionCutaways.tsx"] = TemplateResourceLoader.load("remotion/src/remotion/MotionCutaways.tsx.tpl")
    out["src/remotion/compositor/OpticalFxOverlay.tsx"] = TemplateResourceLoader.load("remotion/src/remotion/compositor/OpticalFxOverlay.tsx.tpl")
    out["src/remotion/ClipCompositor.tsx"] = TemplateResourceLoader.load("remotion/src/remotion/ClipCompositor.tsx.tpl")
    out["src/remotion/explainer/EngineeringPrimitives.tsx"] = TemplateResourceLoader.load("remotion/src/remotion/explainer/EngineeringPrimitives.tsx.tpl")
    out["src/remotion/scenes/HookScene.tsx"] = TemplateResourceLoader.load("remotion/src/remotion/scenes/HookScene.tsx.tpl")
    out["src/remotion/scenes/ShowcaseScene.tsx"] = TemplateResourceLoader.load("remotion/src/remotion/scenes/ShowcaseScene.tsx.tpl")
    out["src/remotion/scenes/CtaScene.tsx"] = TemplateResourceLoader.load("remotion/src/remotion/scenes/CtaScene.tsx.tpl")
    out["src/remotion/scenes/StoryboardEngine.tsx"] = TemplateResourceLoader.load("remotion/src/remotion/scenes/StoryboardEngine.tsx.tpl")
    out["src/remotion/MainVideo.tsx"] = TemplateResourceLoader.load("remotion/src/remotion/MainVideo.tsx.tpl")
    out["src/remotion/Root.tsx"] = """import React from 'react';
import { Composition, type CalculateMetadataFunction } from 'remotion';
import { MainVideo } from './MainVideo';
import { DEFAULT_EDL, getActiveEdlClip, getEdlFps, getEdlTotalFrames, resolveEdlClipAspect } from './edl';
import {
  ASPECT_DIMENSIONS,
  DEFAULT_VIDEO_PROPS,
  TOTAL_VIDEO_FRAMES,
  type MainVideoProps,
} from './types';

const calculateMetadata: CalculateMetadataFunction<MainVideoProps> = ({ props }) => {
  const edlFps = getEdlFps(DEFAULT_EDL);
  const activeClip = getActiveEdlClip(DEFAULT_EDL, props.activeClipId);
  const resolvedAspect = props.aspect ?? resolveEdlClipAspect(activeClip, DEFAULT_VIDEO_PROPS.aspect);
  const dims =
    ASPECT_DIMENSIONS[resolvedAspect] ??
    ASPECT_DIMENSIONS[resolveEdlClipAspect(activeClip, DEFAULT_VIDEO_PROPS.aspect)] ??
    ASPECT_DIMENSIONS['9:16'];
  const hasClip = Boolean(activeClip && activeClip.segments.length > 0);
  return {
    durationInFrames: hasClip ? getEdlTotalFrames(activeClip, edlFps, TOTAL_VIDEO_FRAMES) : TOTAL_VIDEO_FRAMES,
    fps: hasClip ? edlFps : 30,
    width: dims.width,
    height: dims.height,
  };
};

export const RemotionRoot: React.FC = () => {
  const defaultClip = getActiveEdlClip(DEFAULT_EDL);
  const defaultAspect = resolveEdlClipAspect(defaultClip, DEFAULT_VIDEO_PROPS.aspect);
  const defaultDims = ASPECT_DIMENSIONS[defaultAspect] ?? ASPECT_DIMENSIONS['9:16'];
  return (
    <Composition
      id="MainVideo"
      component={MainVideo}
      durationInFrames={TOTAL_VIDEO_FRAMES}
      fps={30}
      width={defaultDims.width}
      height={defaultDims.height}
      defaultProps={{ ...DEFAULT_VIDEO_PROPS, aspect: defaultAspect }}
      calculateMetadata={calculateMetadata}
    />
  );
};
"""
    out["src/remotion/index.ts"] = """import { registerRoot } from 'remotion';
import { RemotionRoot } from './Root';

registerRoot(RemotionRoot);
"""
    out["src/components/ClipSelectorPanel.tsx"] = TemplateResourceLoader.load(
        "remotion/src/components/ClipSelectorPanel.tsx.tpl",
    )
    out["src/App.tsx"] = TemplateResourceLoader.load("remotion/src/App.tsx.tpl")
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
