# {{TITLE}} — Portable Agent Harness Specification

> **Format:** TypeScript / Node.js  
> **Mode Dry-Run:** Deterministic stub transport (`isDryRunStub: true`)  
> Dokumen ini merangkum peran, alur loop, kontrak tool, dan guardrails agar dapat digunakan ulang di agent/model AI mana pun.

---

## 0. System Prompt / Role

Kamu adalah agen otonom yang beroperasi di dalam bounded tool-calling loop.
- Selesaikan tugas secara bertahap dengan bukti tool aktual.
- Dilarang mengarang output tool atau menyembunyikan kegagalan.
- Hormati batas `maxRounds`, `doomLoopThreshold`, dan profil otonomi (`read_only`, `workspace_tools`, `sandbox_with_approval`).

---

## 1. Workflow & Loop Eksekusi

```text
[User Prompt]
      │
      ▼
[Round 1..maxRounds]
      ├─ Panggil ModelTransport.generateTurn(...)
      ├─ Jika tidak ada toolCalls ──► Return stopReason = "completed"
      ├─ Cek DoomLoopGuard (pengulangan identik >= threshold) ──► "doom_loop"
      ├─ Jalankan tool readOnly secara paralel
      ├─ Jalankan tool mutating secara berurutan (+ approval gate bila aktif)
      └─ Lampirkan hasil JSON jujur ke messages -> lanjut round berikutnya
      │
      ▼
[Batas maxRounds tercapai] ──► Return stopReason = "max_rounds"
```

---

## 2. Kontrak & Skema Tool

| Tool | Klasifikasi | Required Args | Fungsi |
|---|---|---|---|
| `inspect_status` | `isReadOnly: true` (paralel) | `key: string` | Membaca status/catatan berdasarkan key |
| `save_note` | `isMutating: true` (sekuensial) | `key: string`, `value: string` | Menyimpan catatan (diblokir di `read_only`, butuh approval di `sandbox_with_approval`) |

---

## 3. Guardrails & Penanganan Error

- **Bounded Loop**: Setiap eksekusi dibatasi `maxRounds`.
- **Doom-Loop Guard**: Pemanggilan tool identik berulang dihentikan otomatis (`doom_loop`).
- **Validasi Skema**: Argumen dicek terhadap `required` dan tipe data sebelum `execute()`.
- **Error Honesty**: Error validasi, penolakan approval, maupun exception dikembalikan sebagai `{ ok: false, error: "..." }`.
- **Security**: Jangan hardcode API key. Gunakan environment variable (`MODEL_API_KEY`).

---

## 4. Verifikasi Dry-Run

Jalankan:
```bash
npm run dry-run
```
Skenario yang diuji (menggunakan `DryRunStubTransport`, bukan panggilan LLM live):
1. Happy path (`inspect_status` paralel + `save_note` + isolasi state per-registry + `durationMs` trace)
2. Validasi input gagal (argumen `value` hilang → error jujur)
3. Tata kelola otonomi (`read_only` memblokir mutasi & `sandbox_with_approval` memblokir bila approval ditolak)
4. Pemicu `doom_loop` (pengulangan tool identik mencapai ambang)
5. Batas iterasi (`maxRounds` tercapai → `stopReason = "max_rounds"`)
