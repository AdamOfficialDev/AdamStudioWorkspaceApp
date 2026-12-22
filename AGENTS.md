# AGENTS.md — Adam Studio Workspace Architecture & Modularity Rules

Repository instructions for AI coding agents working on **Adam Studio Workspace** (Kotlin + Jetpack Compose M3 Android app).

## 1. Core Modularity Principle
- **Organize by responsibility, not line counts:** There is no fixed line limit per file or per feature. A cohesive file (e.g., an orchestrator, coordinator, state machine, or UI tab) may be as long as its single responsibility naturally requires, and must never be artificially chopped into tiny fragments.
- **Keep layers separated:** Split code into a dedicated module/file whenever it mixes unrelated concerns (e.g., UI + network + business logic + embedded scripts/templates), or when sub-parts are reusable or independently testable.
- **No duplicate `-v2` / `-old` files:** Refactor in place and remove obsolete files cleanly once their symbols are migrated.

## 2. Layer Placement Map (Strictly Enforced)
Place new code strictly in the layer that owns it:

- **`MainActivity.kt`**
  - Keep strictly limited to Android lifecycle, `enableEdgeToEdge()`, SAF `ActivityResultLauncher`s, `StudioViewModel.provideFactory(...)`, and mounting `AdamStudioRootScreen`.
  - **NEVER** add Composables, modal routing, or business logic directly inside `MainActivity.kt`.
- **UI Layer (`app/src/main/java/com/adamstudio/workspace/ui/`)**
  - Root screens & scaffolds -> `ui/screen/` (e.g. `StudioRootScreen.kt`)
  - Modals & popovers -> `ui/dialogs/` and register the dialog branch in `ui/dialogs/StudioDialogHost.kt`
  - Fullscreen/bottom sheets -> `ui/sheets/`
  - Reusable cards, controls, markdown/editor widgets -> `ui/components/`
- **DI & ViewModel Layer (`di/` & `ui/viewmodel/`)**
  - Register new clients, stores, repositories, or audio/platform factories in `di/AppContainer.kt` — do not instantiate singletons or OkHttp clients inside Composables or coordinators.
  - **NEVER** create global `StudioViewModel*.kt` extension files.
  - Keep `StudioViewModel.kt` as the thin reactive `StateFlow` owner and action facade. Implement new feature orchestration as a focused Coordinator class in `ui/viewmodel/coordinators/` using `StudioCoordinatorHost`, then expose concise delegating methods in `StudioViewModel.kt`.
  - Put pure testable ViewModel helpers in `ui/viewmodel/StudioViewModelHelpers.kt`.
- **Domain & Templates (`domain/` & `app/src/main/resources/templates/`)**
  - **NEVER** embed large HTML, CSS, TypeScript, TSX, or Remotion code payloads as multi-line string literals inside `.kt` files.
  - Store static starter templates/scripts as `.tpl` files under `app/src/main/resources/templates/` and load them via `TemplateResourceLoader.load(...)` with `{{PLACEHOLDER}}` tokens.
  - Keep theme/archetype presets in `domain/WorkspaceDesignPresets.kt` and stack configs in `domain/WorkspaceStackConfigTemplates.kt`.
- **Agent Harness (`harness/`)**
  - Add new agent tools in `harness/tools/` grouped by domain, implement `HarnessTool`, and register them in `harness/core/ToolRegistry.kt`.
  - Add execution/verification invariants in `harness/guards/` (keep blocking blockers vs non-blocking `advisoryVisualNotesInRun` clearly separated).
  - Keep prompt instructions in `harness/prompt/SystemPromptCatalog.kt` and `SkillRouter.kt` without duplicating the same rules across multiple prompt builders.
  - Respect Mode Reanimate (`BuilderMode.REANIMATE`) invariants: locked player shell files (`LOCKED_REANIMATE_SHELL_PATHS`) remain blocked unless explicitly overridden by the user (`allowReanimateShellOverride`), and web QA tools stay gated unless web UI outside `src/remotion/*` was touched.

## 3. Protected Files & Build Constraints
Do **NOT** modify, weaken, or overwrite unless explicitly requested by the user:
- `app/src/main/java/com/adamstudio/workspace/data/local/SecretVault.kt`
- `app/src/main/java/com/adamstudio/workspace/ui/viewmodel/StudioSessionRegistry.kt`
- `debug.keystore*` and `signingConfigs` / `buildTypes` signing assignments in `app/build.gradle.kts`
- Existing `compileSdk`, `targetSdk`, `minSdk`, AGP, or Kotlin plugin versions

## 4. Verification Before Finishing (Mandatory — Zero-Skip, Branch-Level Audit, Full Suite)
- **Check official docs BEFORE coding external APIs/contracts:** Whenever a feature or fix touches an external API, model ID, endpoint (e.g., `:generateContent` vs `:predict`), REST/SDK payload schema, enum/parameter limit, or library version, **always verify against official documentation first** (do NOT guess from memory or assume two model families share the same contract). Match tool schemas strictly to what the target API actually accepts.
- **No template or happy-path-only unit tests:** For every new feature, bug fix, tool, guard invariant, coordinator flow, or template change, write real behavioral unit/Robolectric tests under `app/src/test/java/com/adamstudio/workspace/` that verify:
  1. **Happy path & exact contract:** real URL/endpoint, HTTP headers, request JSON payload (including escaping/normalization), and parsed response/output.
  2. **Failure & error paths:** HTTP errors (400/429/500), empty/invalid input, demo/missing-key states — prove errors are surfaced honestly with zero silent fallback masking.
  3. **State transitions & stale-state cleanup:** test multi-step sequences (e.g., `pass → fail (different reason) → pass`, `blocker → fix → clean`, `exhausted/partial resume`), proving failure/`else`/re-run branches **never** leak stale flags, hints, counts, or error messages from an earlier call.
  4. **All variants, aliases & execution modes:** cover every relevant branch — `READ_PARALLEL` / `WORKER_PARALLEL` / `SEQUENTIAL`, tool aliases, `checkType` / `subdir` / `command` variants, `phase` (`before` / `after` / `check`), and `BuilderMode` (`EMERGENT` / `REANIMATE`) where touched.
  5. **Edge cases & backward compatibility:** missing optional fields, boundary sizes, path normalization, variant/subset asymmetry, and serialization round-trips including **legacy persisted JSON** without newly added fields.
  6. **False-positive / regression guards:** cases that must **not** trigger a warning, block, or side effect (e.g., tiny UI icons vs large inline SVG illustrations, VM-only files vs missing refs, targeted fewer captures with unchanged issues).
  7. **Cross-layer wiring:** prompt/schema exposure, sub-agent tool permissions/scope isolation, staging/merge flow, and static/self-review checks.
- **Mandatory branch-level pre-handoff audit (NEVER wait for a user "final test" prompt):** Before reporting ANY task complete, run a `grep` across `app/src/` for every symbol, field, flag, and contract you added or modified, read every owning caller/consumer (schema → handler → HTTP/storage → scheduler parallel & sequential paths → guards → resume/journal → tests), and fix **every** mismatch, missed parallel path, stale-state leak, silent fallback, or false positive **in the same pass**. If a path is intentionally not updated, state why explicitly in the final report instead of silently skipping it.
- **Full test suite before handoff (non-negotiable):** Targeted tests (`--tests ...`) may only be used while iterating. Before declaring any code/test/template change done, claiming "ready to push", or giving a commit message, you **MUST** run the **full** `./gradlew :app:testDebugUnitTest` (never partial/targeted tests only) and verify Kotlin/Compose compilation succeeds with zero errors.
- **Re-verify after every fix:** If the pre-handoff audit, any test, or any build step reveals a gap or failure and you edit code or tests to fix it, re-audit the affected callers and re-run the **full** `./gradlew :app:testDebugUnitTest` again until a clean green run completes with **0 failures and 0 errors** after the very last edit.
- **Honest evidence-based reporting:** Report the actual totals parsed from `app/build/test-results/testDebugUnitTest/*.xml` (`total / passed / failed / errors / skipped`). Never say "zero bugs" or "100% ready" without having executed the full suite after your final edit; if the full suite could not be run, explicitly state that verification is incomplete and do **NOT** present the work as ready to push.

## 5. Strict Change Isolation & Mandatory Pre-Edit Audit
- **Zero unrelated edits (strictly enforced):** When the user asks to fix a specific feature, workflow, or error, **NEVER** modify, refactor, clean up, or delete files, functions, or logic that are unrelated to that exact request. Do not touch working features "while you're in there."
- **Audit dependencies BEFORE editing:** Before making any code change, always trace and list the exact files, callers, templates, and tests directly connected to the requested feature or bug (e.g., via `grep` and reading the owning files). Only edit the minimal set of files proven necessary by that audit.
- **Stop & confirm on cross-feature impact:** If fixing the requested issue genuinely requires changing an unrelated module, shared contract, or previously working flow, stop and explain the exact dependency and impact to the user before editing that unrelated area.

