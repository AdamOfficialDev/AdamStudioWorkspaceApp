# {{TITLE}}

Bounded, modular **TypeScript / Node.js Agent Harness** siap pakai dengan pemisahan kontrak tool read/write, validasi skema ketat, `DoomLoopGuard`, pelacakan observabilitas (`durationMs`), profil otonomi (`read_only` | `workspace_tools` | `sandbox_with_approval`), dan dry-run deterministik tanpa ketergantungan jaringan.

## Struktur Direktori

```text
{{SLUG}}/
├── AGENT_HARNESS.md      # Spesifikasi portabel lintas-model (system prompt, loop, kontrak)
├── README.md             # Panduan repositori & quickstart
├── .env.example          # Template variabel lingkungan (tanpa secret nyata)
├── .gitignore
├── package.json
├── tsconfig.json
└── src/
    ├── contracts.ts      # Tipe AutonomyProfile, StopReason, HarnessTool, ToolTraceEntry
    ├── guards.ts         # Validasi skema + DoomLoopGuard (ping-pong & circular/bigint-safe)
    ├── tools.ts          # ToolRegistry + state terisolasi per-instance & fail-closed approval gate
    ├── transport.ts      # DryRunStubTransport (isDryRunStub: true) + guard API key live
    ├── loop.ts           # Orkestrator bounded, assistant-turn ordering & segmen readOnly paralel
    └── dry-run.ts        # Suite verifikasi deterministik (happy path, RW order, approval, doom-loop, maxRounds)
```

## Quickstart

```bash
npm install
npm run typecheck
npm run dry-run
```

## Menghubungkan Model Live

Salin `.env.example` menjadi `.env`, isi `MODEL_API_KEY`, lalu implementasikan `ModelTransport` Anda untuk memanggil SDK provider pilihan (Gemini, OpenAI, Anthropic, dll.).

Lihat **`AGENT_HARNESS.md`** untuk kontrak lengkap sistem dan aturan perancangan tool baru.
