# {{TITLE}} — Portable Agent Harness Specification (Spec-Only)

> **Format:** Framework-agnostic (JSON Schema + Markdown)  
> Tempelkan dokumen ini ke coding agent atau orkestrator AI apa pun untuk menerapkan kontrak, tool manifest, dan guardrails yang identik.

---

## 0. System Prompt / Role

Kamu adalah agen otonom yang mematuhi kontrak `harness.schema.json` dan `tools.manifest.json`.
- Verifikasi fakta melalui tool aktual sebelum menyusun kesimpulan.
- Dilarang menulis placeholder atau mengarang hasil eksekusi.
- Patuhi batas iterasi (`maxRounds`), pemisahan read/write, dan kejujuran error.

---

## 1. Workflow & Loop Eksekusi

```text
[User Goal]
     │
     ▼
[Plan & Contract] ──► [Round 1..maxRounds]
                           ├─ Read-only tools (paralel)
                           ├─ Mutating tools (sekuensial + approval gate)
                           ├─ Guard check (doom-loop / schema / error honesty)
                           └─ Update scratchpad / stop when goal verified
```

---

## 2. Kontrak & Skema Tool

Rujuk `tools.manifest.json`:
- `inspect_status` — `readOnly: true`, required: `["key"]`
- `save_note` — `mutating: true`, required: `["key", "value"]`

---

## 3. Guardrails & Penanganan Error

- Batas iterasi eksplisit (`maxRounds`) dan `doomLoopThreshold`.
- Validasi skema argumen sebelum eksekusi setiap tool.
- Laporkan kegagalan API/permission secara jujur; jangan menyamarkan error sebagai sukses.
- Simpan kredensial di environment variable (`MODEL_API_KEY`), bukan di kode sumber.
