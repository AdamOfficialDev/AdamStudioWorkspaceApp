# {{TITLE}}

Bounded, modular **Python 3.10+ Agent Harness** berbasis pure standard library untuk eksekusi inti, dilengkapi validasi skema ketat, `DoomLoopGuard`, isolasi state per-registry, observabilitas `duration_ms`, profil otonomi (`read_only` | `workspace_tools` | `sandbox_with_approval`), serta suite uji dry-run deterministik.

## Struktur Direktori

```text
{{SLUG}}/
├── AGENT_HARNESS.md      # Spesifikasi portabel lintas-model
├── README.md             # Panduan repositori & quickstart
├── .env.example          # Template environment variable (tanpa secret nyata)
├── .gitignore
├── pyproject.toml
├── requirements.txt
├── harness/
│   ├── __init__.py
│   ├── contracts.py      # Dataclass & Protocol kontrak harness
│   ├── guards.py         # Validasi argumen, canonical_json & DoomLoopGuard (ping-pong)
│   ├── tools.py          # ToolRegistry dengan isolasi state & fail-closed approval gate
│   ├── transport.py      # DryRunStubTransport + guard API key live
│   └── loop.py           # Bounded agent loop, assistant-turn ordering & segmen read_only paralel
└── tests/
    └── test_dry_run.py   # Suite unittest verifikasi deterministik lengkap
```

## Quickstart

```bash
python3 -m unittest discover -s tests -v
```

## Menghubungkan Model Live

Salin `.env.example` menjadi `.env`, isi `MODEL_API_KEY`, lalu implementasikan `ModelTransport` dengan SDK provider pilihan Anda.

Rujuk **`AGENT_HARNESS.md`** untuk kontrak lengkap tool dan guardrails.
