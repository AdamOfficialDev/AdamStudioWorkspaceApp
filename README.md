# Adam Studio Workspace (Android Native)

Native Android rewrite of **Adam Studio Workspace** built with **Kotlin**, **Jetpack Compose**, **Material 3**, **Room**, **DataStore**, and **OkHttp**.

## Core Capabilities
- **Direct Kotlin Gemini SSE Engine**: Real-time streaming with Multi-Key Pool Rotation, per-model cooldown tracking, auto-fallback on overload, auto-continue on transient interruptions, Google Search grounding, and URL context inspection (plus optional backend server URL override).
- **Emergent E1 Autonomous Builder**: Interactive clarification cards, 4-phase plan tracker (`Plan → Build → Verify → Ready`), multi-file code workspace, Android WebView Sandbox (`React + Babel + Tailwind`), Daytona Cloud VM terminal/live preview, `.zip` export, and Smart GitHub Push.
- **Artifact Studio Canvas**: Live WebView rendering for HTML/CSS/JS, SVG, Mermaid, and Markdown with viewport presets, dark/light toggle, tap-to-inspect Visual Element Targeter, editable code tab, Myers line-by-line diff, and runtime console/Auto-Fix AI.
- **GitHub Connector & Smart Push**: Connect repositories, pin files into AI context, clone repos into Emergent IDE, inspect SHA-1 workspace diffs, generate AI Conventional Commits, and push commits/branches.
- **Context & Memory Manager**: Full History, Smart Rolling AI compaction, Sliding Window, Smart Recall archive injection, and local Room backup/restore + universal chat importer.
- **Audio & Voice**: AI WAV audio recording + Gemini transcription, Android `SpeechRecognizer` fallback, and Android Text-to-Speech.
- **4 Studio Theme Skins**: `Obsidian Pro` (default), `Claude Dusk`, `Cyber Aurora`, `Paper Editorial`, with `Comfortable` and `Compact` layout densities.

## Zero-Setup Release APK via GitHub Actions
The workflow at `.github/workflows/build-android-apk.yml` automatically builds and signs a minified **Release APK** (`assembleRelease`) with zero manual setup:
1. Push to `main` / `master` or trigger **Build Adam Studio Release APK** manually from the **Actions** tab.
2. If repository signing secrets (`RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`) are not set, the workflow decodes the project's `debug.keystore.base64` so every APK build keeps the same signing certificate and updates cleanly without package conflict errors.
3. Download `adam-studio-android-release.apk` directly from **Workflow Artifacts** or the **GitHub Releases** page (`android-release-latest`).
