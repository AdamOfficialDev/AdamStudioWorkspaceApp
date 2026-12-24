# {{TITLE}} — Portable Agent Harness Specification

> **Format:** Python 3.10+  
> **Mode Dry-Run:** Deterministic stub transport (`is_dry_run_stub = True`)  
> Dokumen ini merangkum peran, alur loop, kontrak tool, dan guardrails agar mudah diporting ke model AI atau framework lain.

---

## 0. System Prompt / Role

Kamu adalah agen otonom yang berjalan di dalam bounded Python tool loop.
- Kerjakan tugas berdasarkan bukti eksekusi tool nyata.
- Laporkan error secara jujur tanpa fallback palsu.
- Hormati `max_rounds`, `doom_loop_threshold`, dan `autonomy_profile`.

---

## 1. Workflow & Loop Eksekusi

```text
[User Prompt]
      │
      ▼
[Round 1..max_rounds]
      ├─ Panggil ModelTransport.generate_turn(...)
      ├─ Jika tool_calls kosong ──► stop_reason = "completed"
      ├─ Cek DoomLoopGuard (duplikat berurutan & sliding-window ping-pong) ──► "doom_loop"
      ├─ Catat pesan assistant (tool_calls) sebelum hasil role="tool"
      ├─ Segmentasi berurutan: read_only paralel (ThreadPoolExecutor), mutating sekuensial
      ├─ Jika approval ditolak & on_approval_denied="stop" ──► "approval_denied"
      └─ Lampirkan hasil JSON jujur ke messages -> lanjut round berikutnya
      │
      ▼
[Batas max_rounds tercapai] ──► stop_reason = "max_rounds"
```

---

## 2. Kontrak & Skema Tool

| Tool | Klasifikasi | Required Args | Fungsi |
|---|---|---|---|
| `inspect_status` | `is_read_only = True` (paralel) | `key: string` | Membaca catatan berdasarkan key |
| `save_note` | `is_mutating = True` (sekuensial) | `key: string`, `value: string` | Menyimpan catatan dengan kontrol otonomi |

---

## 3. Guardrails & Penanganan Error

- **Bounded Loop**: Eksekusi dibatasi `max_rounds`.
- **Doom-Loop Guard**: Deteksi duplikat berurutan & ping-pong (`A→B→A→B`) memakai `canonical_json` yang aman terhadap circular ref & objek non-JSON.
- **Validasi Skema**: Argumen divalidasi (`required`, tipe, `finite number`, `enum`) sebelum eksekusi tool.
- **Error Honesty**: Exception tool maupun exception/penolakan approval dikembalikan sebagai `ToolResult(ok=False, error=...)`.
- **Security**: Jangan hardcode API key. Gunakan `MODEL_API_KEY` dari environment variable.

---

## 4. Verifikasi Dry-Run

Jalankan:
```bash
python3 -m unittest discover -s tests -v
```
Skenario yang diuji (menggunakan `DryRunStubTransport`, bukan LLM live):
1. Happy path (`assistant`→`tool` ordering, write-before-read `save_note`→`inspect_status`, isolasi state per-registry, `duration_ms` trace)
2. Eksekusi paralel segmen `read_only` (`ThreadPoolExecutor` + `Barrier`)
3. Validasi input gagal (argumen `value` hilang → error jujur)
4. Tata kelola otonomi (`read_only`, exception callback approval, dan `on_approval_denied="stop"` → `stop_reason = "approval_denied"`)
5. Pemicu `doom_loop` (pengulangan identik, ping-pong `A→B→A→B`, serta circular dict) & batas iterasi (`max_rounds`)
