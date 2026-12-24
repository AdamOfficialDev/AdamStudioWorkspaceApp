# {{TITLE}}

Paket **spesifikasi agent harness portabel** (*framework-agnostic*) yang siap didorong ke GitHub dan diterapkan di orkestrator atau runtime bahasa apa pun.

## Berkas Kontrak

- `AGENT_HARNESS.md` — System prompt, diagram alur bounded loop, tabel kontrak tool, dan aturan error honesty.
- `harness.schema.json` — JSON Schema Draft 2020-12 untuk konfigurasi harness (`autonomyProfile`, `maxRounds`, `doomLoopThreshold`, `tools`).
- `tools.manifest.json` — Manifest tool eksplisit dengan pemisahan `readOnly` vs `mutating` dan `inputSchema`.
- `eval-scenarios.json` — Daftar skenario evaluasi minimum yang wajib lulus sebelum rilis.
