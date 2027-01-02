# AGENTS.md — Adam Studio Workspace Architecture & One-Shot Verification Rules

Repository instructions for AI coding agents working on **Adam Studio Workspace** (Kotlin + Jetpack Compose M3 Android app).

> **Legacy Scope Rule:** Architecture and placement rules below govern **all new and modified code**. Do not rewrite unrelated legacy files just to match these rules unless explicitly requested or required by the fix.

> **Mandatory Team Persona & Audit Instruction:** Before performing any audit, review, evaluation, performance/security/UX check, root-cause investigation, new feature build design, or bug-fix decision in this repository, you **MUST** read and follow `SYSTEM_INSTRUCTION_AUDIT_TEAM.md` at the repository root (defines the 6 core + 1 conditional professional roles, anti-force-comment & anti-nitpick honesty rules, Simplicity Check, strict Category A / B / C separation, objective scoring rubric, 3 operating modes, and stopping rule).

## 1. Core Modularity Principle
- **Organize by true single responsibility:** Avoid arbitrary tiny-file fragmentation, but never create catch-all `*Helpers.kt` dumping grounds. Keep `StudioViewModel.kt` as a thin reactive `StateFlow` owner + coordinator facade; delegate orchestration to focused coordinators.
- **Keep layers separated:** Split code whenever a file mixes unrelated concerns (UI + network + business logic + static web/script templates) or when logic should be independently testable.
- **No duplicate `-v2` / `-old` files:** Refactor in place and remove obsolete files cleanly once their symbols are migrated.

## 2. Layer Placement Map (Strictly Enforced)
Place new or refactored code strictly in the layer that owns it:

- **`MainActivity.kt`**
  - Keep strictly limited to Android lifecycle, `enableEdgeToEdge()`, SAF `ActivityResultLauncher`s, `StudioViewModel.provideFactory(...)`, and mounting `AdamStudioRootScreen` (defined in `ui/screen/StudioRootScreen.kt`).
  - **NEVER** add Composables, modal routing, or business logic directly inside `MainActivity.kt`.
- **UI Layer (`app/src/main/java/com/adamstudio/workspace/ui/`)**
  - Root screens & scaffolds -> `ui/screen/` (e.g. `StudioRootScreen.kt`)
  - Modals & popovers -> `ui/dialogs/` and register the dialog branch in `ui/dialogs/StudioDialogHost.kt`
  - Fullscreen/bottom sheets -> `ui/sheets/`
  - Reusable cards, controls, markdown/editor widgets -> `ui/components/`
  - Theme/typography -> `ui/theme/`
  - Keep user-facing UI strings, toasts, and error messages consistent with existing app copy (Indonesian unless English is explicitly used/requested for that surface).
- **DI & ViewModel Layer (`di/` & `ui/viewmodel/`)**
  - Register new shared singletons (OkHttp clients, stores, repositories, API clients, audio/platform factories) in `di/AppContainer.kt` — never instantiate ad-hoc singletons or `OkHttpClient` instances inside Composables or coordinators.
  - **NEVER** create global `StudioViewModel*.kt` extension files.
  - Implement feature orchestration in `ui/viewmodel/coordinators/` using `StudioCoordinatorHost`, and expose concise delegating methods in `StudioViewModel.kt`.
  - Put pure testable ViewModel helpers in `ui/viewmodel/StudioViewModelHelpers.kt`.
- **Data Layer (`data/local/`, `data/model/`, `data/remote/`)**
  - `data/local/`: Room entities/DAOs (`RoomDatabase.kt`), `SettingsStore.kt`, `McpConnectorStore.kt`. Preserve backward compatibility for persisted user settings/history.
  - `data/model/`: `@Serializable` models (`ChatModels.kt`, etc.) — always provide sensible default values for newly added fields so legacy persisted JSON deserializes cleanly.
  - `data/remote/`: API clients (`GeminiEngine.kt`, `GitHubClient.kt`, `DaytonaClient.kt`, `Daytona*Ops.kt`, `McpStreamableHttpClient.kt`, `KeyPoolCooldownManager.kt`). Keep tool-orchestration rules in `harness/`, not in remote transport ops.
- **Domain & Templates (`domain/` & `app/src/main/resources/templates/`)**
  - **NEVER** embed new HTML, CSS, TypeScript, TSX, or Remotion code payloads as multi-line string literals inside `.kt` files.
  - Store static starter templates/scripts as `.tpl` files under `app/src/main/resources/templates/` and load them via `TemplateResourceLoader.load(...)` with `{{PLACEHOLDER}}` tokens.
  - Keep theme/archetype presets in `domain/WorkspaceDesignPresets.kt` and stack configs in `domain/WorkspaceStackConfigTemplates.kt`.
- **Agent Harness (`harness/`)**
  - Add new agent tools in `harness/tools/` grouped by domain, implement `HarnessTool`, and register them in `harness/core/ToolRegistry.kt`.
  - Add execution/verification invariants in `harness/guards/` (keep blocking blockers vs non-blocking `advisoryVisualNotesInRun` clearly separated).
  - Keep prompt instructions in `harness/prompt/SystemPromptCatalog.kt` and `SkillRouter.kt` without duplicating the same rules across multiple prompt builders. Sync `REANIMATE_AGENT_HARNESS.md` if Reanimate contracts, tool schemas, or workflows change.
  - Respect Mode Reanimate (`BuilderMode.REANIMATE`) invariants: locked player shell files (`LOCKED_REANIMATE_SHELL_PATHS`) remain blocked unless explicitly overridden by the user (`allowReanimateShellOverride`), and web QA tools stay gated unless web UI outside `src/remotion/*` was touched.
- **Audio & Background Services (`audio/` & `service/`)**
  - Declare any required permissions in `AndroidManifest.xml` and respect foreground service/WorkManager lifecycle constraints.

## 3. Protected Files & Build Constraints
Do **NOT** modify, weaken, or overwrite unless explicitly requested by the user:
- `app/src/main/java/com/adamstudio/workspace/data/local/SecretVault.kt`
- `app/src/main/java/com/adamstudio/workspace/ui/viewmodel/StudioSessionRegistry.kt`
- `debug.keystore*` and `signingConfigs` / `buildTypes` signing assignments in `app/build.gradle.kts`
- Existing `compileSdk`, `targetSdk`, `minSdk`, AGP, or Kotlin plugin versions
- If adding new reflection/serialization-dependent types used in release builds (`isMinifyEnabled = true`), verify `app/proguard-rules.pro` keeps what is needed.

## 4. One-Shot Final Verification Protocol (Mandatory — Zero Round-2 Edits)
**Core Rule:** Treat your **first response** as if the user already asked *"write and run the final tests"*. Never hand off an implementation after a shallow smoke check and wait for a follow-up prompt to discover missing cases, broken callers, or untested UI/logic paths.

### 4.0 Mandatory Full-File Read Before Any Audit, Answer, Bug Hunt, or Comprehensive Test (HARD GATE)
- **WAJIB BACA SELURUH FILE TERKAIT SEBELUM MENJAWAB ATAU MENULIS KODE/TEST:** Whenever the user asks to inspect, audit, evaluate, review, find logic bugs in, modify, or write comprehensive E2E unit tests for any feature or mode (e.g., Mode Reanimate, Emergent, Audio, Sync, Remote Ops, UI flows), you **MUST** first enumerate **every** file belonging to that feature/mode (Kotlin sources, `.tpl` templates, prompts/guards, tools, docs, and existing tests) and **read the actual full contents** of every relevant file — **NOT** just filenames, partial snippets, summaries, or assumptions from memory.
- **DILARANG memberi jawaban ngawang-ngawang / asumsi:** If a file has not been read directly in full during the task, you **MUST** explicitly state `"belum diperiksa"` and read it before making any claim about its behavior, correctness, completeness, or test coverage.
- **DILARANG menulis unit test "komprehensif" sebelum membaca seluruh isi kode yang diuji:** Every assertion and edge case in an E2E/regression test must be grounded in the real lines, branches, and failure modes observed across the full files of that feature/mode so real bugs are never missed.
- **Completion checklist before answering/reviewing:** Verify you have read all files under the feature's owning layers (`domain/`, `harness/`, `data/`, `ui/`, `resources/templates/`, and owning docs like `REANIMATE_AGENT_HARNESS.md`) and traced cross-file callers/consumers before delivering conclusions or edits.

### 4.1 Mandatory Web / Google / Official-Docs Search First (Zero Guessing on External Data, APIs & Docs)
- **WAJIB CARI DULU SEBELUM MENJAWAB ATAU MENULIS KODE:** Whenever a user request involves **any** external data, factual lookup, API, SDK, endpoint, model ID, REST/GraphQL/MCP payload schema, CLI flag, enum/parameter limit, library version, platform specification, pricing/quota, or official documentation — you **MUST** search the web (Google Search / official websites / official docs) **first** before answering or implementing.
- **DILARANG sok tahu atau mengarang dari memori:** Never assume API contracts, parameters, versions, data formats, or factual details from memory, and never assume two model families or library versions share the same contract. Always ground answers, tool schemas, and implementations strictly in verified search/documentation results, and report honestly if official data cannot be verified or found.

### 4.2 Mandatory End-to-End Behavioral Tests (Real Vertical Slice — No Shallow Mocks)
Write or update real behavioral tests under `app/src/test/java/com/adamstudio/workspace/` for **every** bug fix, UI/UX update, logic change, or new feature. Never mock away the layer where the bug can hide:
- **For Bug Fixes (Repro-First Discipline):** Ensure a test directly exercises the exact failure scenario reported by the user (reproducing the broken condition/edge case) and verifies the fix passes cleanly.
- **For UI / UX Changes (`ui/`):** Write Robolectric Compose E2E tests (`createComposeRule()` wrapped in `AdamStudioTheme`) that:
  1. Render the actual screen, dialog, sheet, or component (not just a pure helper).
  2. Drive real user interactions (`performClick`, `performTextReplacement`, `performScrollTo`, dismiss/`BackHandler`) via `testTag` / semantic nodes.
  3. Verify visible UI state transitions, callbacks/`StateFlow` updates, and empty/loading/error/disabled states.
- **For Logic / ViewModel / Data / API Changes:** Test through the **real public entry point** (`StudioViewModel`, Coordinator, `Repository`, `SettingsStore`, or `HarnessOrchestrator`) down to observable outputs (`StateFlow`, Room/DataStore persistence, or real HTTP request/response using `OkHttpClient` interceptor—following `ModelSelectorEndToEndRobolectricTest.kt`).
- **For Harness Tools, Guards, Transport, Coordinator Flows, or Persisted Schemas:** Verify all relevant dimensions:
  1. **Happy path & exact contract:** real URL/endpoint, HTTP headers, request JSON payload (escaping/normalization), and parsed output.
  2. **Failure & error paths:** HTTP errors (400/429/500), empty/invalid input, demo/missing-key states — errors must surface honestly with zero silent fallback masking.
  3. **State transitions & stale-state cleanup:** multi-step sequences (`pass → fail (different reason) → pass`, `blocker → fix → clean`, partial resume) proving failure/`else`/re-run branches **never** leak stale flags, hints, counts, or error messages.
  4. **All touched variants, aliases & execution modes:** `READ_PARALLEL` / `WORKER_PARALLEL` / `SEQUENTIAL`, tool aliases, `checkType` / `subdir` / `command` variants, `phase` (`before` / `after` / `check`), and `BuilderMode` (`EMERGENT` / `REANIMATE`).
  5. **Edge cases & backward compatibility:** missing optional fields, boundary sizes, path normalization, variant/subset asymmetry, and serialization round-trips including **legacy persisted JSON** without newly added fields.
  6. **False-positive / regression guards:** cases that must **not** trigger a warning, block, or side effect.
  7. **Cross-layer wiring:** prompt/schema exposure, sub-agent tool permissions/scope isolation, staging/merge flow, and static/self-review checks.
- **For Generated Executable Scripts & Templates (Bash / Python / FFmpeg / Node / SQL / `.tpl`):** Never treat `bash -n` or `assertTrue(script.contains(...))` alone as a sufficient final test when the target runtime is available on the test machine:
  1. Probe available runtimes (e.g., `python3`, `ffmpeg`/`ffprobe`, `node`) and **execute the emitted script/logic** against real synthetic inputs (skip via `assumeTrue` only if the runtime is genuinely absent).
  2. Cover relevant flag and input-shape combinations (e.g., `mono` vs `stereo`, slow/fast/default speeds, presets, invalid/minimum inputs, unclamped interior coordinates so border clamping cannot mask drift).
  3. Feed real emitted output from the producer directly into the consumer for cross-language contracts (e.g., `face_track` boxes → `face_crop_expr` / FFmpeg pixel assertions; TS formula checks in `node`).

### 4.3 Mandatory Pre-Handoff Adversarial Audit (Before Final Test Run)
Before running your final verification build, switch into **adversarial QA mode**:
1. Run `grep` across `app/src/` for every symbol, field, flag, UI tag, route, and contract you added or modified.
2. Read every owning caller/consumer (UI binding → ViewModel/Coordinator → scheduler parallel & sequential paths → guards → persistence → tests).
3. Fix **every** mismatch, missed parallel branch, stale-state leak, silent fallback, or false positive **in this same pass**. If a path is intentionally untouched, state why explicitly in your final report.

### 4.4 Clean Full Test Suite & Honest Evidence-Based Reporting
- Targeted tests (`--tests ...`) may only be used while iterating. Before declaring ANY code/test/template change done, you **MUST** run the **full** `./gradlew :app:testDebugUnitTest` (and verify Kotlin/Compose compilation succeeds with zero errors).
- **Zero-stale-edit rule:** If your adversarial audit or test run triggers even a 1-line edit to production code or tests, re-audit affected callers and re-run the **full** `./gradlew :app:testDebugUnitTest` again after the **very last edit** until 0 failures and 0 errors.
- **Avoid stale XML totals:** Verify totals from the current run (only counting active XML reports produced by that run under `app/build/test-results/testDebugUnitTest/*.xml`: `total / passed / failed / errors / skipped`), and state the key E2E scenarios verified. Never claim "ready" or "all passed" if the full suite did not run after your final edit.

## 5. Change Isolation (Without Incomplete Fixes)
- **Do not touch unrelated features:** Never refactor, restyle, or delete working code that has no dependency on the user's request.
- **Audit dependencies BEFORE editing:** Trace and read the exact files, callers, templates, and tests connected to the task before editing.
- **Mandatory in-scope resolution (reconciling Section 4 & 5):** Fixing every caller, parallel path, state reset, and UI binding broken by or coupled to the symbol/feature you changed is **required in the same turn**—never leave those for a second "final test" round. Only stop and ask the user before editing if a fix requires changing an unrelated feature's product behavior or shared public contract outside the requested scope.


