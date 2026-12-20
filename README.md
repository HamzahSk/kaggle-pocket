# Rocky 🪨 · `kaggle-pocket`

**Kaggle notebook reader untuk Android — dibangun dengan Kotlin + Jetpack Compose.**

Repo: [HamzahSk/kaggle-pocket](https://github.com/HamzahSk/kaggle-pocket) · Application ID: `dev.kaggle.rocky`

Rocky ada karena membuka notebook Kaggle di Chrome Android itu menyakitkan: halaman berat, scroll horizontal di dalam scroll vertikal, dan sering ke-reload. Rocky mengambil notebook lewat **API resmi Kaggle** lalu merendernya secara native di HP: markdown, kode, gambar, tabel output pandas — semuanya enak dibaca dan bisa disimpan untuk offline.

> Bukan aplikasi resmi Kaggle. Proyek pribadi, open source (MIT).

---

## Fitur

- 🔎 **Jelajah & cari notebook** — trending, top vote, terbaru, baru dijalankan, atau cari berdasarkan kata kunci (`EDA`, `LLM`, `time series`, …).
- ▶️ **Editor interaktif di dalam app** — halaman notebook Kaggle asli (`kaggle.com/code/<owner>/<slug>`) dibuka di WebView layar penuh: login sekali, start session, run cell / run all, buka panel Console dan ketik perintah, Save Version, upload file, dan unduh output — seperti di browser tanpa keluar dari Rocky. Sesi login web disimpan sebagai cookie dan dibersihkan saat logout.
- 📖 **Pembaca notebook native** — sel markdown dirender (heading, bold/italic, link, list, blockquote, tabel, gambar), sel kode dengan highlight sintaks ringan, nomor eksekusi `In [n]`, dan tombol salin.
- 🖼️ **Output ikut terbaca** — teks/stdout/stderr, gambar matplotlib/base64 dengan pinch-zoom, dan tabel HTML pandas dirender jadi tabel Compose asli.
- 📥 **Output files** — daftar file output notebook (`kernels/files`) dan unduh ke `Downloads/Rocky` lewat link sementara dari `kernels/output`.
- 📚 **Pustaka offline** — simpan notebook ke penyimpanan aplikasi, baca tanpa internet; riwayat kunjungan 40 terakhir.
- 🔗 **Deep link** — buka link `https://www.kaggle.com/code/<owner>/<slug>` langsung di Rocky (atau pilih Rocky dari menu "Buka dengan").
- 🌗 **Tema** — ikuti sistem, terang, atau gelap.
- 🔐 **Kredensial aman** — token/API key dienkripsi dengan Android Keystore (AES-GCM) dan hanya dikirim ke `www.kaggle.com`.

## Yang belum ada (sengaja, untuk versi 1)

- Editor native tanpa WebView — menjalankan/mengedit notebook memakai halaman Kaggle asli di WebView (butuh login web Kaggle; API token tidak dipakai untuk editor web).
- Render plot interaktif / widget HTML di pembaca native (Plotly, ipywidgets) — butuh JavaScript; Rocky menampilkan tombol untuk membukanya di editor interaktif.
- Render LaTeX penuh — blok `$$…$$` ditampilkan sebagai teks monospace.

---

## Cara pakai

1. Unduh APK dari tab **Releases** (atau artifact GitHub Actions / build sendiri).
2. Buat kredensial Kaggle:
   - **API Token (disarankan)** — buka [kaggle.com/settings/api](https://www.kaggle.com/settings/api) → **Create New Token** → salin token `KGAT_…` → tempel di Rocky.
   - **Username + API Key (legacy)** — buat **Legacy API Key**, unduh `kaggle.json`, lalu isi username dan `key` di Rocky.
3. Pilih mode login di layar awal, tekan **Hubungkan ke Kaggle**. Rocky memvalidasi kredensial dengan satu panggilan `kernels/list`.
4. Mulai dari tab **Jelajah**. Ketuk notebook untuk membaca. Ikon bookmark = simpan offline; ikon bagikan = kirim link; ikon browser = buka di browser.
5. Untuk menjalankan atau mengedit, ketuk tombol **Jalankan & edit di editor interaktif** (atau ikon ▶ di top bar). Di layar editor, login dengan akun Kaggle (email/password; sesi disimpan), lalu start session, run code, buka Console, Save Version, dsb. seperti di situs Kaggle.

Kredensial disimpan terenkripsi di perangkat. Kalau token dicabut dari Kaggle, Rocky akan meminta login ulang.

---

## Referensi API (hasil riset dari Kaggle CLI & SDK resmi)

Rocky memakai endpoint yang sama dengan [Kaggle CLI resmi](https://github.com/Kaggle/kaggle-cli) dan [`kagglesdk` Python](https://github.com/Kaggle/kaggle-sdk-python) (file `kagglesdk/kernels/types/kernels_api_service.py`). Semua di bawah `https://www.kaggle.com`:

| Fungsi | Endpoint | Query utama | Dipakai untuk |
| --- | --- | --- | --- |
| Daftar/cari notebook | `GET /api/v1/kernels/list` | `search`, `sortBy`, `page`, `pageSize`, `user`, `language`, `group` | Layar Jelajah |
| Ambil isi notebook | `GET /api/v1/kernels/pull` | `userName`, `kernelSlug`, `versionLabel` | `blob.source` (JSON `.ipynb` atau skrip) + `metadata` |
| Daftar file output | `GET /api/v1/kernels/files` | `userName`, `kernelSlug`, `pageSize` | Tab Output |
| Link unduhan output | `GET /api/v1/kernels/output` | `userName`, `kernelSlug`, `pageSize` | URL sementara per file + log |
| Status run terakhir | `GET /api/v1/kernels/status` | `userName`, `kernelSlug` | Tersedia di `KaggleApi` |

**Autentikasi** (dari `kaggle_http_client.py` dan `kaggle-cli`):

- Token pribadi → header `Authorization: Bearer <token>`
- Username + API key legacy → `Authorization: Basic base64(username:key)`
- Tanpa kredensial, endpoint mengembalikan `401 {"code":401,"message":"Unauthenticated"}`

**Bentuk respons** yang dipakai (camelCase):

```jsonc
// GET /api/v1/kernels/list
{ "kernels": [ { "id": 123, "ref": "owner/slug", "title": "...", "author": "owner",
                 "slug": "slug", "lastRunTime": "2026-01-01T00:00:00.000Z", "language": "python",
                 "kernelType": "notebook", "totalVotes": 42, "currentVersionNumber": 3,
                 "enableGpu": true, "machineShape": "GpuTeslaT4", "dockerImage": "..." } ],
  "nextPageToken": "..." }

// GET /api/v1/kernels/pull
{ "metadata": { ...sama seperti di atas... },
  "blob": { "source": "<isi .ipynb>", "language": "python", "kernelType": "notebook", "slug": "slug" } }
```

Catatan: `versionLabel` berformat `V<n>` (lihat `_kernel_version_label` di `kaggle_api_extended.py`). Rocky versi ini selalu mengambil versi terbaru.

---

## Arsitektur

Satu modul `:app`, tanpa framework DI dan tanpa Room — sengaja, supaya build cepat dan mudah dibaca.

```
app/src/main/java/dev/kaggle/rocky/
├── RockyApp.kt / AppContainer.kt     # Application + service locator sederhana (Graph)
├── MainActivity.kt                   # edge-to-edge, tema, parsing deep link /code/<owner>/<slug>
├── data/
│   ├── KaggleApi.kt                  # OkHttp + kotlinx.serialization, Bearer & Basic auth, retry ringan
│   ├── Dto.kt                        # model JSON API Kaggle
│   ├── Credentials.kt                # DataStore + enkripsi AES-GCM via Android Keystore
│   ├── LibraryStore.kt               # notebook offline (.ipynb) + index & riwayat (JSON di filesDir)
│   ├── NotebookRepository.kt         # pull + fallback ke salinan offline
│   └── SettingsStore.kt              # preferensi tema
├── model/
│   ├── Notebook.kt                   # domain: Notebook, NotebookCell, CellOutput
│   └── NotebookParser.kt             # .ipynb JSON → domain (stream, execute_result, display_data, error)
├── ui/
│   ├── theme/                        # Material 3 (biru Kaggle + navy), tipografi
│   ├── nav/RockyNavHost.kt           # bottom nav: Jelajah / Pustaka / Setelan + route notebook
│   ├── auth/AuthScreen.kt            # login token / username+key
│   ├── home/                         # HomeScreen + HomeViewModel (search debounce, sort, paging)
│   ├── notebook/                     # NotebookScreen + ViewModel + CellOutputs
│   ├── editor/                       # NotebookEditorScreen.kt — WebView editor interaktif Kaggle
│   ├── library/                      # notebook tersimpan & riwayat
│   ├── settings/                     # akun, tema, penyimpanan, tentang
│   ├── markdown/                     # parser + renderer Markdown ringan
│   ├── code/                         # CodeBlock + Syntax highlighter
│   ├── html/HtmlTableParser.kt       # tabel HTML pandas → DataTable Compose
│   └── components/                   # NotebookCard, DataTable, Badge, EmptyState, ErrorState
└── util/                             # format waktu/ukuran, share, pesan error
```

Alur baca notebook: `kernels/list` → pilih kartu → `kernels/pull` → `NotebookParser` → `LazyColumn` sel (markdown / kode + output). Kalau jaringan gagal dan notebook pernah disimpan, Rocky otomatis menampilkan salinan offline.

### Keputusan teknis singkat

- **Tanpa library Markdown pihak ketiga** — parser sendiri (±250 baris) supaya tidak bergantung pada API eksperimental dan bisa menyesuaikan gaya sel notebook.
- **Tanpa WebView untuk output** — gambar base64 didekode ke `Bitmap`, tabel HTML diubah jadi baris/kolom Compose. Output non-tabel menampilkan kartu untuk membukanya di editor interaktif.
- **Editor interaktif lewat WebView** — daripada meniru protokol session/Jupyter Kaggle yang tidak terdokumentasi, Rocky memuat halaman notebook Kaggle asli di WebView (JavaScript, DOM storage, cookie pihak ketiga, upload file, unduhan, popup, dan riwayat back). Sesi login web terpisah dari API token dan dihapus saat logout.
- **Tanpa Room/Hilt** — penyimpanan offline cukup file JSON + `.ipynb` di `filesDir`; dependensi via service locator `Graph`.
- **Tidak ada cleartext traffic** — `usesCleartextTraffic=false`, hanya HTTPS ke `www.kaggle.com`.

---

## Build sendiri

Prasyarat: JDK 17+ dan Android SDK (platform 35, build-tools 35.0.0).

```bash
git clone https://github.com/HamzahSk/kaggle-pocket.git
cd kaggle-pocket
./gradlew assembleDebug        # APK debug → app/build/outputs/apk/debug/
./gradlew testDebugUnitTest    # unit test parser
./gradlew assembleRelease      # APK release (ditandatangani debug key, siap di-sideload)
```

Atau biarkan GitHub Actions membangunnya: setiap push ke `main` menghasilkan artifact `rocky-debug-apk` dan `rocky-release-apk`; push tag `v*` membuat GitHub Release dengan APK terlampir.

> APK release di proyek ini ditandatangani dengan debug keystore agar mudah di-sideload. Ganti `signingConfig` di `app/build.gradle.kts` sebelum mempublikasikan ke toko aplikasi.

---

## Lisensi

[MIT](LICENSE) © 2026 HamzahSk
